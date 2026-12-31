package com.deepassist.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.SystemClock
import com.deepassist.util.DiagLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The assistant's voice: EMA Lightning, a Turkish text-to-speech model run on the phone with ONNX
 * Runtime (8.6M parameters, Apache-2.0, https://github.com/canberk7/ema-lightning). No network and
 * no cost.
 *
 * The three stages ship in assets/ema/ (in ONNX Runtime's own format, optimized beforehand) and are mapped from the APK. Per piece of text
 * ([EmaText]) the text stage gives letter durations, the frame timeline is built here, four flow
 * steps make 25 Hz latents, and the decoder turns them into 48 kHz audio one window at a time (one
 * second first, then four). A producer makes the windows while a consumer plays them, so the voice
 * starts after the first window; on this phone's CPU that is about 0.5 to 1 s, and the rest is made
 * about three times faster than it plays.
 *
 * Fixed phrases asked with `cache = true` are kept as audio after their first complete playback
 * ([PhraseAudioCache]) and later play at once without running the model.
 */
class EmaTts(private val context: Context, cacheDir: File? = null) {

    enum class Outcome {
        PLAYED,

        /** Nothing played (model not loaded, runtime error); the caller uses Android's voice. */
        FAILED,

        STOPPED,

        /** Not Turkish: EMA can't read it. Android's voice reads this one, EMA stays in use. */
        NOT_TURKISH
    }

    private val phraseCache = cacheDir?.let { PhraseAudioCache(it, "ema|$MODEL_VERSION|$SAMPLE_RATE") }
    private val speaking = Mutex()
    private val loader = Executors.newSingleThreadExecutor { Thread(it, "ema-load") }

    private class Sessions(val env: OrtEnvironment, val text: OrtSession, val sound: OrtSession, val decoder: OrtSession)

    @Volatile private var sessions: Sessions? = null
    @Volatile private var loading: java.util.concurrent.Future<*>? = null
    @Volatile private var loadFailed = false
    @Volatile private var currentTrack: AudioTrack? = null
    @Volatile private var stopRequested = false
    @Volatile private var currentWindows: Channel<ByteArray>? = null

    /** Loads the model in the background (about 3 s); later calls do nothing. */
    @Synchronized
    fun warmUp() {
        if (sessions != null || loadFailed || loading?.isDone == false) return
        loading = loader.submit { load() }
    }

    private fun load() {
        val start = SystemClock.elapsedRealtime()
        try {
            // Earlier versions kept a copy of the models here, 34 MB each
            context.filesDir.listFiles { f -> f.name == "ema" || f.name.startsWith("ema-") }?.forEach { it.deleteRecursively() }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(THREADS)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                // The arena never gives back what the longest sentence once needed
                setCPUArenaAllocator(false)
                setMemoryPatternOptimization(false)
            }
            fun session(name: String) = env.createSession(asset("$name.ort"), opts)
            val made = Sessions(env, session("text"), session("sound"), session("decoder"))
            sessions = made
            DiagLog.event("Speech", "EMA loaded in ${SystemClock.elapsedRealtime() - start} ms")
        } catch (e: Throwable) {
            loadFailed = true
            DiagLog.event("Speech", "EMA load failed ${DiagLog.describe(e)}")
        }
    }

    /** The model where it lies in the APK (stored uncompressed), mapped rather than read. */
    private fun asset(name: String): ByteBuffer = context.assets.openFd("ema/$name").use { fd ->
        fd.createInputStream().use { it.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length) }
    }

    /** Gives the model's memory back once nothing is being said; [warmUp] loads it again. */
    suspend fun release() = speaking.withLock {
        val old = synchronized(this) {
            if (loading?.isDone == false) return@withLock
            loading = null
            sessions.also { sessions = null }
        } ?: return@withLock
        old.text.close()
        old.sound.close()
        old.decoder.close()
        DiagLog.event("Speech", "EMA released")
    }

    fun hasCached(text: String): Boolean = phraseCache?.has(text) == true

    /**
     * Speaks [text]; returns when it has been heard to the end. FAILED when nothing played,
     * NOT_TURKISH for text EMA can't read, STOPPED when [stop] cut it.
     */
    suspend fun speak(text: String, cache: Boolean = false, onFirstAudio: () -> Unit = {}): Outcome =
        speak(SpeechText.of(text), if (cache) text else null, onFirstAudio)

    /**
     * Speaks [source] while it may still be growing: starts with what is there, then takes in
     * whatever has arrived since. [phrase] is the fixed phrase to keep the audio of, if it is one.
     */
    suspend fun speak(source: SpeechText, phrase: String? = null, onFirstAudio: () -> Unit = {}): Outcome =
        speaking.withLock {
            withContext(Dispatchers.IO) { speakLocked(source, phrase, onFirstAudio) }
        }

    private suspend fun speakLocked(source: SpeechText, phrase: String?, onFirstAudio: () -> Unit): Outcome {
        stopRequested = false
        val opening = source.next(0)
        if (opening.isNullOrBlank()) return Outcome.PLAYED
        if (phrase != null) phraseCache?.get(phrase)?.let { pcm ->
            var given = false
            return play({ if (given) null else pcm.also { given = true } }, onFirstAudio, null)
        }
        if (!EmaText.isTurkish(opening)) return Outcome.NOT_TURKISH

        warmUp()
        val s = sessions ?: withTimeoutOrNull(LOAD_WAIT_MS) {
            while (sessions == null && !loadFailed) delay(50)
            sessions
        }
        if (s == null) {
            DiagLog.event("Speech", "EMA not ready")
            return Outcome.FAILED
        }
        if (stopRequested) return Outcome.STOPPED

        val start = SystemClock.elapsedRealtime()
        val record = if (phrase != null && phraseCache != null) ByteArrayOutputStream() else null
        var failure: Throwable? = null
        val windows = Channel<ByteArray>(Channel.UNLIMITED)
        currentWindows = windows
        if (stopRequested) windows.close()
        return coroutineScope {
            // Producer: windows of audio as fast as the CPU makes them
            val producer = launch(Dispatchers.Default) {
                try {
                    fun silence(seconds: Float) {
                        if (seconds > 0 && !stopRequested) windows.trySend(ByteArray((seconds * SAMPLE_RATE).roundToInt() * 2))
                    }
                    var read = 0
                    var index = 0
                    while (!stopRequested) {
                        // All that arrived while the last stretch was made: fuller pieces sound better
                        val text = source.next(read) ?: break
                        read += text.length
                        val pieces = EmaText.pieces(text, opening = index == 0)
                        if (index > 0 && pieces.isNotEmpty()) silence(EmaText.SENTENCE_PAUSE)
                        for (piece in pieces) {
                            if (stopRequested) break
                            synthesize(s, piece, index++) { pcm ->
                                if (!stopRequested) windows.trySend(pcm)
                                !stopRequested
                            }
                            silence(piece.pause)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failure = e
                } finally {
                    windows.close()
                }
            }
            var first = true
            val outcome = play(
                {
                    windows.receiveCatching().getOrNull()?.also { next ->
                        if (first) {
                            first = false
                            DiagLog.event("Speech", "EMA first audio ${SystemClock.elapsedRealtime() - start} ms")
                        }
                        record?.write(next)
                    }
                },
                onFirstAudio,
                failureCheck = { failure }
            )
            producer.cancel()
            if (currentWindows === windows) currentWindows = null
            failure?.let { DiagLog.event("Speech", "EMA failed ${DiagLog.describe(it)}") }
            if (outcome == Outcome.PLAYED && record != null && phrase != null && failure == null) phraseCache?.put(phrase, record.toByteArray())
            outcome
        }
    }

    /** One piece through the three stages; [emit] gets each window's PCM16 and says whether to go on. */
    private fun synthesize(s: Sessions, piece: EmaText.Piece, index: Int, emit: (ByteArray) -> Boolean) {
        val L = piece.ids.size.toLong()
        val (h, dur) = tensor(s.env, piece.ids, longArrayOf(1, L)).use { ids ->
            s.text.run(mapOf("ids" to ids)).use { r ->
                (r[0] as OnnxTensor).floatBuffer.toArray() to (r[1] as OnnxTensor).floatBuffer.toArray()
            }
        }
        val (fw, fp) = EmaText.timeline(piece.cw, dur)
        val frames = fw.size
        val rnd = Random(SEED + index)
        val noise = FloatArray(STEPS * frames * LATENT) { rnd.nextGaussian().toFloat() }
        val d = (h.size / L).toLong()
        val inputs = mapOf(
            "h" to tensor(s.env, h, longArrayOf(1, L, d)),
            "dur" to tensor(s.env, dur, longArrayOf(1, L)),
            "cw" to tensor(s.env, piece.cw, longArrayOf(1, L)),
            "wstart" to tensor(s.env, piece.wstart, longArrayOf(1, L)),
            "fw" to tensor(s.env, fw, longArrayOf(1, frames.toLong())),
            "fp" to tensor(s.env, fp, longArrayOf(1, frames.toLong())),
            "noise" to tensor(s.env, noise, longArrayOf(1, STEPS.toLong(), frames.toLong(), LATENT.toLong()))
        )
        val latents = try {
            s.sound.run(inputs).use { r -> (r[0] as OnnxTensor).floatBuffer.toArray() } // [1, T, 64]
        } finally {
            inputs.values.forEach { it.close() }
        }
        // The decoder, window by window, each with CONTEXT frames of latents on both sides
        var ws = 0
        while (ws < frames) {
            val we = min(frames, ws + if (ws == 0) FIRST_WINDOW else WINDOW)
            val a = maxOf(0, ws - CONTEXT)
            val b = min(frames, we + CONTEXT)
            val n = b - a
            val z = FloatArray(LATENT * n)
            for (c in 0 until LATENT) for (t in 0 until n) z[c * n + t] = latents[(a + t) * LATENT + c]
            val audio = tensor(s.env, z, longArrayOf(1, LATENT.toLong(), n.toLong())).use { zt ->
                s.decoder.run(mapOf("z" to zt)).use { r -> (r[0] as OnnxTensor).floatBuffer.toArray() }
            }
            if (!emit(pcm16(audio, (ws - a) * HOP, min(audio.size, (we - a) * HOP)))) return
            ws = we
        }
    }

    /** Plays PCM16 windows as they come; returns once they have been heard. */
    private suspend fun play(next: suspend () -> ByteArray?, onFirstAudio: () -> Unit, failureCheck: (() -> Throwable?)?): Outcome {
        val track = createTrack() ?: return Outcome.FAILED
        currentTrack = track
        var frames = 0L
        var played = false
        try {
            if (!write(track, ByteArray(LEAD_IN_BYTES))) return Outcome.STOPPED
            frames += LEAD_IN_BYTES / 2
            while (true) {
                if (stopRequested) return Outcome.STOPPED
                val pcm = next() ?: break
                if (!write(track, pcm)) return Outcome.STOPPED // released by stop()
                frames += pcm.size / 2
                if (!played) {
                    played = true
                    onFirstAudio()
                }
            }
            if (stopRequested) return Outcome.STOPPED
            if (!played) return if (failureCheck?.invoke() != null) Outcome.FAILED else Outcome.PLAYED
            drain(track, frames)
            // Heard as a stutter: the phone was too busy to make the next window in time
            val gaps = runCatching { track.underrunCount }.getOrDefault(0)
            if (gaps > 0) DiagLog.event("Speech", "EMA ran dry $gaps times in ${frames / SAMPLE_RATE} s")
            return if (stopRequested) Outcome.STOPPED else Outcome.PLAYED
        } finally {
            runCatching { track.release() }
            if (currentTrack === track) currentTrack = null
        }
    }

    /** Cuts the current utterance (session end, barge-in, audio focus loss, watchdog). */
    fun stop() {
        stopRequested = true
        currentWindows?.close() // the player stops waiting for the next window at once
        currentTrack?.let {
            runCatching { it.pause() }
            runCatching { it.flush() }
            runCatching { it.release() }
        }
        currentTrack = null
    }

    private fun write(t: AudioTrack, data: ByteArray): Boolean {
        var written = 0
        while (written < data.size) {
            val n = try {
                t.write(data, written, data.size - written)
            } catch (e: IllegalStateException) {
                return false // stop() released it a moment ago: the voice was cut, nothing went wrong
            }
            if (n <= 0) return false
            written += n
        }
        return true
    }

    /**
     * Waits until the last written frame has been heard. The end time comes from [AudioTimestamp]
     * (when a given frame comes out of the speaker), read while the track still plays.
     */
    private suspend fun drain(t: AudioTrack, frames: Long) {
        val ts = AudioTimestamp()
        val playing = runCatching { t.getTimestamp(ts) }.getOrDefault(false) && ts.framePosition > 0
        // MODE_STREAM: stop() plays out what was written (and starts a track whose few frames never
        // filled the buffer, so very short audio is heard too)
        runCatching { t.stop() }
        val endNs = if (playing) {
            ts.nanoTime + (frames - ts.framePosition) * 1_000_000_000L / SAMPLE_RATE
        } else {
            System.nanoTime() + frames * 1_000_000_000L / SAMPLE_RATE + FALLBACK_LATENCY_NS
        }
        val tailMs = ((endNs - System.nanoTime()) / 1_000_000L).coerceIn(0L, MAX_DRAIN_MS)
        val deadline = SystemClock.elapsedRealtime() + tailMs
        while (!stopRequested && SystemClock.elapsedRealtime() < deadline) {
            delay(minOf(50L, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)))
        }
    }

    private fun createTrack(): AudioTrack? = runCatching {
        val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
            maxOf(minBuf * 2, 32_768),
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE
        ).also { it.play() }
    }.getOrNull()

    private fun pcm16(audio: FloatArray, from: Int, to: Int): ByteArray {
        val out = ByteBuffer.allocate((to - from).coerceAtLeast(0) * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in from until to) out.putShort((audio[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
        return out.array()
    }

    private fun tensor(env: OrtEnvironment, data: LongArray, shape: LongArray) =
        OnnxTensor.createTensor(env, LongBuffer.wrap(data), shape)

    private fun tensor(env: OrtEnvironment, data: FloatArray, shape: LongArray) =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    private fun FloatBuffer.toArray(): FloatArray = FloatArray(remaining()).also { get(it) }

    companion object {
        /** Bumped with the model files in assets/ema/: a new value copies them again. */
        private const val MODEL_VERSION = "1.1.2"
        const val SAMPLE_RATE = 48_000
        private const val THREADS = 4 // measured on the MT6769: 4 beat 1 and 2
        private const val HOP = 1920 // samples per 25 Hz frame
        private const val FIRST_WINDOW = 25
        private const val WINDOW = 100
        private const val CONTEXT = 8
        private const val LATENT = 64
        private const val STEPS = 4
        private const val SEED = 7L
        private const val LOAD_WAIT_MS = 6_000L

        /** A little silence first: the output path may swallow its first syllable. */
        private const val LEAD_IN_BYTES = SAMPLE_RATE * 2 * 80 / 1000
        private const val FALLBACK_LATENCY_NS = 150_000_000L
        private const val MAX_DRAIN_MS = 3_000L
    }
}
