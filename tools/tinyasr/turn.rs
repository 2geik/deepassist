//! Added to tinyasr for deepAssist (see README.md): decoding on request.
//!
//! [`crate::Session`] runs a streaming pass all the time and full passes at every pause; on a cheap phone that also
//! speaks with its own on-device voice, that is too much. Here the host decides when to decode: [`Ear`] collects the
//! microphone and tells speech from silence (Silero, a few percent of one core), and [`Ear::decode`] runs one
//! full-context pass over a stretch of it.

use std::sync::{Arc, Mutex};

use crate::context::ContextGraph;
use crate::model::Token;
use crate::session::{FR, compress};
use crate::text::words;
use crate::vad::{CHUNK, VadState};
use crate::{Models, par};

/// Samples per frame (40 ms), the unit of [`Ear`].
pub const FRAME: usize = FR as usize;

/// Threads for decoding; they start on first use and inherit the CPU affinity and niceness of the thread that decodes.
pub struct Workers(Option<Arc<par::Exec>>);

impl Workers {
    pub fn new(threads: usize) -> Workers {
        Workers((threads > 1).then(|| Arc::new(par::Exec::Pool(par::Pool::new(threads)))))
    }
}

/// Phrases the beam search leans towards (names, apps).
pub struct Bias(ContextGraph);

impl Models {
    pub fn bias(&self, lang: &str, phrases: &[&str]) -> Option<Bias> {
        self.asr.build_context_phrases(self.one_lang(lang).ok()?, phrases, crate::DEFAULT_CONTEXT_SCORE).map(Bias)
    }
}

/// The microphone of one listen: its audio with speech flags. `push` and `decode` may run on different threads.
pub struct Ear {
    lang: usize,
    voice: Mutex<Voice>,
    kept: Mutex<Kept>,
}

struct Voice {
    st: VadState,
    buf: Vec<f32>,
    on: bool,
}

struct Kept {
    first: i64, // number of the frame at pcm[0]
    pcm: Vec<i16>,
    voiced: Vec<bool>,
}

impl Ear {
    pub fn new(m: &Models, lang: &str) -> Result<Ear, String> {
        Ok(Ear {
            lang: m.one_lang(lang)?,
            voice: Mutex::new(Voice { st: VadState::new(), buf: Vec::new(), on: false }),
            kept: Mutex::new(Kept { first: 0, pcm: Vec::new(), voiced: Vec::new() }),
        })
    }

    /// Adds one frame of 16 kHz audio (a short one is padded with silence); true while somebody speaks.
    pub fn push(&self, m: &Models, frame: &[i16]) -> bool {
        let mut f = [0i16; FRAME];
        let n = frame.len().min(FRAME);
        f[..n].copy_from_slice(&frame[..n]);
        let on = {
            let mut v = self.voice.lock().unwrap_or_else(|e| e.into_inner());
            v.buf.extend(f.iter().map(|&s| s as f32 / 32768.0));
            while v.buf.len() >= CHUNK {
                let x: Vec<f32> = v.buf.drain(..CHUNK).collect();
                let p = m.vad.chunk(&mut v.st, &x);
                v.on = p > m.asr.vad_on || (v.on && p > m.asr.vad_off);
            }
            v.on
        };
        let mut k = self.kept.lock().unwrap_or_else(|e| e.into_inner());
        k.pcm.extend_from_slice(&f);
        k.voiced.push(on);
        on
    }

    /// Forgets the audio before a frame.
    pub fn drop_before(&self, frame: i64) {
        let mut k = self.kept.lock().unwrap_or_else(|e| e.into_inner());
        let n = (frame - k.first).clamp(0, k.voiced.len() as i64) as usize;
        k.pcm.drain(..n * FRAME);
        k.voiced.drain(..n);
        k.first += n as i64;
    }

    /// The words in frames [a, b), each with its first and last frame. `tail`: silence is added after them, for audio
    /// that stops inside speech; at a pause (0.24 s or more of quiet before b) the words come out better without it
    /// (Turkish FLEURS: WER 8.7 against 9.3).
    pub fn decode(&self, m: &Models, a: i64, b: i64, beam: usize, tail: bool, bias: Option<&Bias>, w: &Workers) -> Vec<(String, i64, i64)> {
        let (mut x, map) = {
            let k = self.kept.lock().unwrap_or_else(|e| e.into_inner());
            let n = k.voiced.len() as i64;
            let (i, j) = ((a - k.first).clamp(0, n) as usize, (b - k.first).clamp(0, n) as usize);
            if j <= i || !k.voiced[i..j].iter().any(|v| *v) {
                return Vec::new();
            }
            let fr: Vec<f32> = k.pcm[i * FRAME..j * FRAME].iter().map(|&s| s as f32 / 32768.0).collect();
            compress(&fr, &k.voiced[i..j], k.first + i as i64)
        };
        if map.is_empty() {
            return Vec::new();
        }
        if !tail {
            x.truncate(map.len() * FRAME);
        }
        let tk = par::enter(w.0.as_ref(), || m.asr.full(&x, self.lang, beam, true, bias.map(|b| &b.0)));
        crate::pool::clear(); // the pass's temporary buffers
        let at = |t: &Token| map[(t.frame as usize).min(map.len() - 1)] as u32;
        let tk: Vec<Token> = tk.iter().map(|t| Token { frame: at(t), ..*t }).collect();
        let frame = |s: f64| (s * crate::SAMPLE_RATE as f64 / FR as f64).round() as i64;
        words(&m.asr.pieces, &tk, 0.0).into_iter().map(|w| (w.w, frame(w.t), frame(w.te))).collect()
    }
}
