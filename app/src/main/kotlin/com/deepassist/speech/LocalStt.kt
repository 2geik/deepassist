package com.deepassist.speech

import android.os.SystemClock
import com.deepassist.service.VoiceActivity
import com.deepassist.util.DiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/**
 * Listens for one request with the recognizer on the phone ([TinyAsr]). The microphone starts at once;
 * what is said while the model still loads is kept and caught up with.
 *
 * When to decode and when the user is done is [ListenPlan]'s to decide; this class runs the
 * microphone and the decodes, one at a time, and reports.
 */
class LocalStt(private val recognizer: Recognizer, private val microphone: () -> Microphone? = { Mic.open() }) {

    private class Frame(val pcm: ShortArray, val peak: Int)

    /**
     * Listens for one request. [onPartial] gets the text so far; [onSpeechEnd] is called once, when the
     * microphone stops because the user is done.
     *
     * With [echo] it listens while the assistant speaks (barge-in): what it hears is ignored, without
     * time limits, until [echo] judges it to be the user rather than the answer coming back through the
     * microphone. Then [onBargeIn] is called (the caller stops the voice) and from there on it is a
     * normal listen. The caller cancels it when the answer ends without the user cutting in.
     */
    suspend fun listen(
        onPartial: (String) -> Unit,
        onSpeechEnd: () -> Unit,
        echo: EchoFilter? = null,
        onBargeIn: () -> Unit = {}
    ): SttResult = withContext(Dispatchers.Default) {
        val mic = microphone() ?: return@withContext SttResult.Unavailable()
        val plan = ListenPlan(echo)
        var ear: Recognizer.Ear? = null
        try {
            coroutineScope {
                val frames = Channel<Frame>(Channel.UNLIMITED)
                launch(Dispatchers.IO) {
                    try {
                        while (isActive) {
                            val pcm = mic.read() ?: break
                            val peak = Mic.peak(pcm, pcm.size)
                            VoiceActivity.reportPeak(peak)
                            frames.trySend(Frame(pcm, peak))
                        }
                    } finally {
                        mic.stop()
                        frames.close()
                    }
                }
                val opened = recognizer.open()
                ear = opened
                val result = if (opened == null) SttResult.Unavailable() else follow(opened, plan, frames, onPartial, echo != null, onBargeIn)
                if (result is SttResult.Final) onSpeechEnd()
                coroutineContext.cancelChildren()
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.event("Speech", "STT failed ${DiagLog.describe(e)}")
            SttResult.Unavailable(heardSpeech = plan.text.isNotEmpty())
        } finally {
            mic.release()
            ear?.close()
        }
    }

    private class Decoding(val step: ListenPlan.Step.Decode, val askedAt: Long, val startedAt: Long, val words: Deferred<List<HeardWord>>)

    private suspend fun follow(
        ear: Recognizer.Ear,
        plan: ListenPlan,
        frames: Channel<Frame>,
        onPartial: (String) -> Unit,
        bargeIn: Boolean,
        onBargeIn: () -> Unit
    ): SttResult = coroutineScope {
        var decoding: Decoding? = null
        var micOpen = true
        var dropped = 0L
        var shown = ""
        // Kept short in the journal: how much was decoded and how long it took
        var decodes = 0
        var decodedFrames = 0L
        var decodeMs = 0L

        fun finish(result: SttResult): SttResult {
            val kind = if (result is SttResult.Final) "done" else "no speech"
            DiagLog.event(
                "Speech",
                "STT $kind: heard ${plan.frames * ListenPlan.FRAME_MS} ms, quiet ${plan.quiet * ListenPlan.FRAME_MS} ms, " +
                    "$decodes decodes of ${decodedFrames * ListenPlan.FRAME_MS} ms in $decodeMs ms"
            )
            return result
        }

        // A listen beside the voice is mostly ended from outside, when the answer is over
        if (bargeIn) coroutineContext.job.invokeOnCompletion { cause ->
            if (cause is CancellationException && plan.gated) DiagLog.event(
                "Speech",
                "listened beside the voice: ${plan.frames * ListenPlan.FRAME_MS} ms, " +
                    "$decodes decodes of ${decodedFrames * ListenPlan.FRAME_MS} ms in $decodeMs ms"
            )
        }

        while (true) {
            // What the microphone has so far, then what follows from it
            while (true) {
                val next = frames.tryReceive()
                if (next.isClosed) micOpen = false
                val frame = next.getOrNull() ?: break
                plan.onFrame(ear.push(frame.pcm), frame.peak)
            }
            if (decoding == null) {
                when (val step = plan.next()) {
                    is ListenPlan.Step.Done -> return@coroutineScope finish(SttResult.Final(step.text))
                    ListenPlan.Step.NoSpeech -> return@coroutineScope finish(SttResult.NoSpeech)
                    is ListenPlan.Step.Decode -> {
                        val kind = step.kind
                        val beside = plan.gated
                        val tail = kind != ListenPlan.Kind.PAUSE && !(kind == ListenPlan.Kind.GATE && plan.quiet >= ListenPlan.PAUSE)
                        val draft = kind == ListenPlan.Kind.DRAFT || kind == ListenPlan.Kind.GATE
                        decoding = Decoding(
                            step, plan.frames, SystemClock.elapsedRealtime(),
                            async { ear.decode(step.from, step.to, draft, tail, beside) }
                        )
                    }
                    ListenPlan.Step.Wait -> Unit
                }
            }
            if (!micOpen && decoding == null) {
                // The microphone was taken away: what was understood still counts
                DiagLog.event("Speech", "STT microphone closed")
                return@coroutineScope if (plan.text.isNotEmpty()) finish(SttResult.Final(plan.text)) else SttResult.Unavailable()
            }

            val running = decoding
            select<Unit> {
                if (micOpen) frames.onReceiveCatching { next ->
                    val frame = next.getOrNull()
                    if (frame == null) micOpen = false else plan.onFrame(ear.push(frame.pcm), frame.peak)
                }
                running?.words?.onAwait { words ->
                    decoding = null
                    decodes++
                    decodedFrames += running.step.to - running.step.from
                    decodeMs += SystemClock.elapsedRealtime() - running.startedAt
                    if (plan.onDecoded(running.step, words, running.askedAt) == ListenPlan.News.BARGE_IN) {
                        DiagLog.event(
                            "Speech",
                            "barge-in after ${plan.frames * ListenPlan.FRAME_MS} ms: $decodes decodes of " +
                                "${decodedFrames * ListenPlan.FRAME_MS} ms in $decodeMs ms"
                        )
                        onBargeIn()
                    }
                    if (!plan.gated && plan.text != shown) {
                        shown = plan.text
                        if (shown.isNotEmpty()) onPartial(shown)
                    }
                }
            }
            if (plan.keepFrom - dropped >= DROP_EVERY) {
                // Not under a decode: it may still be waiting for its turn to copy its audio
                if (decoding == null) {
                    dropped = plan.keepFrom
                    ear.dropBefore(dropped)
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        SttResult.NoSpeech
    }

    private companion object {
        const val DROP_EVERY = 100L
    }
}
