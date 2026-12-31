//! JNI for com.deepassist.speech.TinyAsrNative. Every entry point catches panics and turns them into a failed call.

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::{Arc, OnceLock, RwLock};

use jni::JNIEnv;
use jni::objects::{JClass, JShortArray, JString};
use jni::sys::{jboolean, jint, jlong, jstring};
use tinyasr::{Bias, Ear, FRAME, Files, Models, Workers};

const LANG: &str = "tr";

struct Engine {
    models: Models,
    bias: RwLock<Option<Arc<Bias>>>,
    /// Threads per lane, made by the first decode of the lane's own thread.
    lanes: [OnceLock<Workers>; 2],
}

/// One listen. It keeps the models alive, so freeing the engine meanwhile is safe.
struct Listen {
    engine: Arc<Engine>,
    ear: Ear,
}

fn guard<T>(failed: T, body: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(body)).unwrap_or(failed)
}

fn text(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(|s| s.into()).unwrap_or_default()
}

/// Part of a file, mapped: an uncompressed asset is read straight from the APK, without a copy on disk or in memory.
fn map(path: &str, offset: jlong, len: jlong) -> Option<memmap2::Mmap> {
    let f = std::fs::File::open(path).ok()?;
    // SAFETY: the APK is never written in place; an update installs a new file.
    unsafe { memmap2::MmapOptions::new().offset(offset as u64).len(len as usize).map(&f) }.ok()
}

/// # Safety: `p` came from `nativeLoad` and was not freed.
unsafe fn engine<'a>(p: jlong) -> &'a Arc<Engine> {
    unsafe { &*(p as *const Arc<Engine>) }
}

/// # Safety: `p` came from `nativeEar` and was not freed.
unsafe fn listen<'a>(p: jlong) -> &'a Listen {
    unsafe { &*(p as *const Listen) }
}

/// 0 when the files can't be read or don't fit this version.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_load(
    mut env: JNIEnv, _: JClass, asr: JString, asr_offset: jlong, asr_len: jlong, vad: JString, vad_offset: jlong, vad_len: jlong,
) -> jlong {
    guard(0, || {
        let (asr, vad) = (text(&mut env, &asr), text(&mut env, &vad));
        let (Some(asr), Some(vad)) = (map(&asr, asr_offset, asr_len), map(&vad, vad_offset, vad_len)) else { return 0 };
        match Models::load(Files { asr: &asr, vad: &vad }) {
            Ok(models) => Box::into_raw(Box::new(Arc::new(Engine { models, bias: RwLock::new(None), lanes: [OnceLock::new(), OnceLock::new()] }))) as jlong,
            Err(_) => 0,
        }
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_free(_: JNIEnv, _: JClass, engine: jlong) {
    if engine != 0 {
        // SAFETY: from `load`; the caller forgets it. Listens hold their own reference.
        guard((), || drop(unsafe { Box::from_raw(engine as *mut Arc<Engine>) }));
    }
}

/// Names and apps to lean towards, one per line.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_bias(mut env: JNIEnv, _: JClass, engine_ptr: jlong, phrases: JString) {
    guard((), || {
        let phrases = text(&mut env, &phrases);
        let e = unsafe { engine(engine_ptr) };
        let list: Vec<&str> = phrases.lines().filter(|l| !l.trim().is_empty()).collect();
        let bias = if list.is_empty() { None } else { e.models.bias(LANG, &list).map(Arc::new) };
        *e.bias.write().unwrap_or_else(|e| e.into_inner()) = bias;
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_ear(_: JNIEnv, _: JClass, engine_ptr: jlong) -> jlong {
    guard(0, || {
        let engine = unsafe { engine(engine_ptr) }.clone();
        match Ear::new(&engine.models, LANG) {
            Ok(ear) => Box::into_raw(Box::new(Listen { engine, ear })) as jlong,
            Err(_) => 0,
        }
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_earFree(_: JNIEnv, _: JClass, ear: jlong) {
    if ear != 0 {
        // SAFETY: from `ear`; the caller forgets it after its last call has returned.
        guard((), || drop(unsafe { Box::from_raw(ear as *mut Listen) }));
    }
}

/// One frame of 16 kHz PCM; 1 while somebody speaks, 0 in silence, -1 on failure.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_push(env: JNIEnv, _: JClass, ear: jlong, pcm: JShortArray, count: jint) -> jint {
    guard(-1, || {
        let mut frame = [0i16; FRAME];
        let n = (count.max(0) as usize).min(FRAME);
        if env.get_short_array_region(&pcm, 0, &mut frame[..n]).is_err() {
            let _ = env.exception_clear();
            return -1;
        }
        let l = unsafe { listen(ear) };
        l.ear.push(&l.engine.models, &frame[..n]) as jint
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_dropBefore(_: JNIEnv, _: JClass, ear: jlong, frame: jlong) {
    guard((), || unsafe { listen(ear) }.ear.drop_before(frame))
}

/// The words in frames [from, to): "first last word" lines, frames counted from the first push. Null on failure.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_decode(
    env: JNIEnv, _: JClass, ear: jlong, from: jlong, to: jlong, beam: jint, tail: jboolean, lane: jint,
) -> jstring {
    let out = guard(None, || {
        let l = unsafe { listen(ear) };
        let lane = l.engine.lanes[(lane != 0) as usize].get_or_init(|| Workers::new(cpus(lane != 0).len().clamp(1, 4)));
        let bias = l.engine.bias.read().unwrap_or_else(|e| e.into_inner()).clone();
        let words = l.ear.decode(&l.engine.models, from, to, beam.max(1) as usize, tail != 0, bias.as_deref(), lane);
        Some(words.iter().map(|(w, a, b)| format!("{a} {b} {w}\n")).collect::<String>())
    });
    out.and_then(|s| env.new_string(s).ok()).map_or(std::ptr::null_mut(), |s| s.into_raw())
}

/// Moves the calling thread to the phone's fast cores, or to the others (`little`), where it leaves the fast ones to
/// the voice. The decoding threads it starts later follow it.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_pinThread(_: JNIEnv, _: JClass, little: jboolean) {
    guard((), || pin(&cpus(little != 0)))
}

/// The cores of a lane: those near the highest capacity, or the rest (all of them when there is no rest).
fn cpus(little: bool) -> Vec<usize> {
    let read = |c: usize, f: &str| std::fs::read_to_string(format!("/sys/devices/system/cpu/cpu{c}/{f}")).ok().and_then(|s| s.trim().parse::<u64>().ok());
    // Counted from the files: available_parallelism() is only the pinned cores once a thread is pinned
    let n = match (0..256).take_while(|&c| std::path::Path::new(&format!("/sys/devices/system/cpu/cpu{c}")).exists()).count() {
        0 => std::thread::available_parallelism().map_or(1, |n| n.get()),
        n => n,
    };
    let speed: Vec<u64> = (0..n).map(|c| read(c, "cpu_capacity").or_else(|| read(c, "cpufreq/cpuinfo_max_freq")).unwrap_or(0)).collect();
    let max = speed.iter().copied().max().unwrap_or(0);
    let (big, rest): (Vec<usize>, Vec<usize>) = (0..n).partition(|&c| speed[c] * 10 >= max * 9);
    if little && !rest.is_empty() { rest } else { big }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
fn pin(cpus: &[usize]) {
    // SAFETY: plain system calls on a local set; a refusal (cores the app may not use now) leaves the thread as it was.
    unsafe {
        let mut set: libc::cpu_set_t = std::mem::zeroed();
        libc::CPU_ZERO(&mut set);
        for &c in cpus {
            libc::CPU_SET(c, &mut set);
        }
        libc::sched_setaffinity(0, size_of::<libc::cpu_set_t>(), &set);
    }
}

#[cfg(not(any(target_os = "android", target_os = "linux")))]
fn pin(_: &[usize]) {}

/// Hands freed memory back to the system: Android's allocator keeps it for a while otherwise
/// (46 MB after both speech models were released).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_deepassist_speech_TinyAsrNative_purge(_: JNIEnv, _: JClass) {
    #[cfg(target_os = "android")]
    unsafe {
        unsafe extern "C" {
            fn mallopt(option: libc::c_int, value: libc::c_int) -> libc::c_int;
        }
        const M_PURGE: libc::c_int = -101; // Android 9
        const M_PURGE_ALL: libc::c_int = -104; // Android 14, every thread's cache too
        if mallopt(M_PURGE_ALL, 0) == 0 {
            mallopt(M_PURGE, 0);
        }
    }
}
