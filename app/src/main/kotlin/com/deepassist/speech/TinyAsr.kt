package com.deepassist.speech

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.os.Process
import android.os.SystemClock
import com.deepassist.util.DiagLog
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred

/** The native library, tools/tinyasr. Handles are pointers; 0 is a failed call. */
internal object TinyAsrNative {
    external fun load(asr: String, asrOffset: Long, asrLen: Long, vad: String, vadOffset: Long, vadLen: Long): Long
    external fun free(engine: Long)
    external fun bias(engine: Long, phrases: String)
    external fun ear(engine: Long): Long
    external fun earFree(ear: Long)
    external fun push(ear: Long, pcm: ShortArray, count: Int): Int
    external fun dropBefore(ear: Long, frame: Long)
    external fun decode(ear: Long, from: Long, to: Long, beam: Int, tail: Boolean, lane: Int): String?
    external fun pinThread(little: Boolean)

    /** Returns freed native memory, ONNX Runtime's too, to the system. */
    external fun purge()
}

/** A recognized word and the frames (40 ms each, from the start of the listen) it was said in. */
data class HeardWord(val text: String, val from: Long, val to: Long)

/** What [LocalStt] needs of a recognizer; [TinyAsr] is the real one. */
interface Recognizer {

    /** Loads the model if needed and opens a listen; null when it can't be loaded. */
    suspend fun open(): Ear?

    /** One listen. [push] and [decode] may overlap; [close] after the last [push]. */
    interface Ear {
        /** One 40 ms frame of 16 kHz audio; true while somebody speaks. */
        fun push(frame: ShortArray): Boolean

        /**
         * The words between two frames. [draft]: quick, for text that will be replaced. [tail]: the
         * audio stops inside speech. [beside]: the voice is playing, leave it the fast cores.
         */
        suspend fun decode(from: Long, to: Long, draft: Boolean, tail: Boolean, beside: Boolean): List<HeardWord>

        fun dropBefore(frame: Long)
        fun close()
    }
}

/**
 * Speech recognition on the phone: TinyASR's Turkish model (Telegram, Apache-2.0,
 * https://github.com/dkaraush/tinyasr), int4, run by its own small Rust library. No network, no cost,
 * and nothing that is said leaves the phone.
 *
 * Memory: the model is read straight from the APK (it is stored uncompressed), so there is no second
 * copy on disk, and only its packed form stays in memory. [release] gives that back when nobody has
 * talked for a while; loading again takes about as long as the start chime, and what is said meanwhile
 * is kept by the microphone.
 */
class TinyAsr(context: Context) : Recognizer {

    private val assets = context.applicationContext.assets

    /** Names to expect; read again for every load. Nothing of it leaves the phone. */
    @Volatile var phrases: () -> List<String> = { emptyList() }

    private val loader = Executors.newSingleThreadExecutor { Thread(it, "stt-load") }

    // One thread per lane: the lane's cores and priority belong to the thread
    private val lanes = listOf(lane("stt", false), lane("stt-beside", true))

    private val lock = Any()
    private var engine = 0L
    private var loading: CompletableDeferred<Boolean>? = null
    private var openEars = 0
    private var releaseWhenIdle = false

    /** False when there is no library for this phone's processor. */
    @Volatile var usable = true
        private set

    /** Loads the model in the background; later calls do nothing. */
    fun warmUp() {
        startLoading()
    }

    private fun startLoading(): CompletableDeferred<Boolean> = synchronized(lock) {
        releaseWhenIdle = false
        loading?.let { return it }
        val done = CompletableDeferred<Boolean>()
        loading = done
        loader.execute {
            val start = SystemClock.elapsedRealtime()
            val loaded = try {
                load()
            } catch (e: Throwable) {
                if (e is UnsatisfiedLinkError) usable = false
                DiagLog.event("Speech", "TinyASR load failed ${DiagLog.describe(e)}")
                0L
            }
            synchronized(lock) {
                engine = loaded
                if (loaded == 0L) loading = null // the next listen tries again
            }
            DiagLog.event("Speech", if (loaded != 0L) "TinyASR loaded in ${SystemClock.elapsedRealtime() - start} ms" else "TinyASR not loaded")
            done.complete(loaded != 0L)
            // After the first listen may start: reading the contacts can take a moment
            if (loaded != 0L) runCatching { setPhrases() }
        }
        done
    }

    private fun load(): Long {
        library // loads it once
        return assets.openFd(MODEL).use { asr ->
            assets.openFd(VAD).use { vad ->
                TinyAsrNative.load(asr.path(), asr.startOffset, asr.length, vad.path(), vad.startOffset, vad.length)
            }
        }
    }

    private fun AssetFileDescriptor.path() = "/proc/self/fd/${parcelFileDescriptor.fd}"

    private fun setPhrases() {
        val list = phrases()
        synchronized(lock) { if (engine != 0L) TinyAsrNative.bias(engine, list.joinToString("\n")) }
    }

    /** Frees the model, or once the running listen has ended. The next [open] or [warmUp] loads it again. */
    fun release() {
        synchronized(lock) {
            if (engine == 0L) return
            if (openEars > 0) {
                releaseWhenIdle = true
                return
            }
            TinyAsrNative.free(engine)
            engine = 0L
            loading = null
        }
        DiagLog.event("Speech", "TinyASR released")
    }

    /** After the models were released: the allocator would keep their memory for itself. */
    fun purgeMemory() {
        runCatching { TinyAsrNative.purge() }
    }

    override suspend fun open(): Recognizer.Ear? {
        if (!startLoading().await()) return null
        synchronized(lock) {
            if (engine == 0L) return null // released in between; the caller falls back
            val ear = TinyAsrNative.ear(engine)
            if (ear == 0L) return null
            openEars++
            return NativeEar(ear)
        }
    }

    private inner class NativeEar(private val ear: Long) : Recognizer.Ear {
        private var decoding = 0
        private var closed = false

        override fun push(frame: ShortArray): Boolean = TinyAsrNative.push(ear, frame, frame.size) == 1

        override suspend fun decode(from: Long, to: Long, draft: Boolean, tail: Boolean, beside: Boolean): List<HeardWord> {
            val lane = if (beside) 1 else 0
            synchronized(lock) {
                check(!closed) { "ear closed" }
                decoding++
            }
            // A pass can't be interrupted: a cancelled listen leaves at once and the pass ends on its own
            val lines = CompletableDeferred<String?>()
            lanes[lane].execute {
                val out = runCatching { TinyAsrNative.decode(ear, from, to, if (draft) 1 else BEAM, tail, lane) }.getOrNull()
                synchronized(lock) {
                    decoding--
                    freeIfDone()
                }
                lines.complete(out)
            }
            return parse(lines.await() ?: throw IllegalStateException("decode failed"))
        }

        override fun dropBefore(frame: Long) = TinyAsrNative.dropBefore(ear, frame)

        override fun close() = synchronized(lock) {
            if (closed) return
            closed = true
            freeIfDone()
        }

        private fun freeIfDone() {
            if (!closed || decoding > 0) return
            TinyAsrNative.earFree(ear)
            openEars--
            if (openEars == 0 && releaseWhenIdle) release()
        }
    }

    companion object {
        private const val MODEL = "tinyasr/tr-az.tzf"
        private const val VAD = "tinyasr/silero_vad.onnx"

        /** Width of the search for final text; drafts take the first guess. */
        private const val BEAM = 4

        /** Beside the voice: behind its threads, but not in Android's background group (few, slow cores). */
        private const val BESIDE_PRIORITY = 5

        private const val LANE_KEEP_S = 60L

        private val library by lazy { System.loadLibrary("tinyasr_jni") }

        private fun lane(name: String, beside: Boolean): ExecutorService =
            ThreadPoolExecutor(1, 1, LANE_KEEP_S, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
                Thread({
                    // The threads the library starts from here take over both
                    runCatching { Process.setThreadPriority(if (beside) BESIDE_PRIORITY else Process.THREAD_PRIORITY_DEFAULT) }
                    runCatching { TinyAsrNative.pinThread(beside) }
                    work.run()
                }, name)
            }.apply { allowCoreThreadTimeOut(true) }

        /** Lines of "first last word". */
        internal fun parse(lines: String): List<HeardWord> = lines.lineSequence().mapNotNull { line ->
            val a = line.indexOf(' ')
            val b = line.indexOf(' ', a + 1)
            if (a <= 0 || b < 0) return@mapNotNull null
            HeardWord(line.substring(b + 1), line.substring(0, a).toLong(), line.substring(a + 1, b).toLong())
        }.toList()
    }
}
