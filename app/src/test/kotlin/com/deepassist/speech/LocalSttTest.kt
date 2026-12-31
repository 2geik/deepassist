package com.deepassist.speech

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class LocalSttTest {

    /** [speech] frames of speech after ten of silence; a frame every 2 ms. Ends after [frames]. */
    private class FakeMic(private val speech: Int, private val frames: Int = Int.MAX_VALUE) : Microphone {
        var read = 0
        @Volatile var released = 0
        @Volatile var stopped = false
        override fun read(): ShortArray? {
            if (read >= frames) return null
            Thread.sleep(2)
            val loud: Short = if (read in 10 until 10 + speech) 8_000 else 0
            read++
            return ShortArray(Mic.FRAME) { loud }
        }
        override fun stop() { stopped = true }
        override fun release() { released++ }
    }

    private class FakeRecognizer(
        private val text: String = "Saat kaç?",
        private val opens: suspend () -> Boolean = { true },
        private val fails: Boolean = false
    ) : Recognizer {
        val open = AtomicInteger()
        val decodes = AtomicInteger()
        override suspend fun open(): Recognizer.Ear? {
            if (!opens()) return null
            open.incrementAndGet()
            return object : Recognizer.Ear {
                override fun push(frame: ShortArray) = frame[0] > 1_000
                override suspend fun decode(from: Long, to: Long, draft: Boolean, tail: Boolean, beside: Boolean): List<HeardWord> {
                    decodes.incrementAndGet()
                    if (fails) error("boom")
                    return text.split(' ').mapIndexed { i, w -> HeardWord(w, 10L + i, 11L + i) }
                }
                override fun dropBefore(frame: Long) = Unit
                override fun close() { open.decrementAndGet() }
            }
        }
    }

    private fun listen(mic: FakeMic?, recognizer: Recognizer, ended: () -> Unit = {}) = runBlocking {
        withTimeout(10_000) { LocalStt(recognizer) { mic }.listen({ }, ended) }
    }

    @Test
    fun hearsARequestAndLetsEverythingGo() {
        val mic = FakeMic(speech = 30)
        val recognizer = FakeRecognizer()
        var ended = 0
        assertEquals(SttResult.Final("Saat kaç?"), listen(mic, recognizer) { ended++ })
        assertEquals(1, ended)
        assertTrue(mic.stopped)
        assertEquals(1, mic.released)
        assertEquals("the listen was closed", 0, recognizer.open.get())
    }

    @Test
    fun whatIsSaidWhileTheModelLoadsIsNotLost() {
        val recognizer = FakeRecognizer(opens = { delay(200); true }) // the request is over by then
        assertEquals(SttResult.Final("Saat kaç?"), listen(FakeMic(speech = 30), recognizer))
    }

    @Test
    fun silenceIsNoSpeech() {
        val recognizer = FakeRecognizer()
        assertEquals(SttResult.NoSpeech, listen(FakeMic(speech = 0), recognizer))
        assertEquals("silence costs no decode", 0, recognizer.decodes.get())
    }

    @Test
    fun failuresHandOverToTheFallback() {
        assertTrue(listen(null, FakeRecognizer()) is SttResult.Unavailable)
        val mic = FakeMic(speech = 30)
        assertTrue(listen(mic, FakeRecognizer(opens = { false })) is SttResult.Unavailable)
        assertEquals("the fallback needs the microphone", 1, mic.released)
        val broken = FakeRecognizer(fails = true)
        assertTrue(listen(FakeMic(speech = 30), broken) is SttResult.Unavailable)
        assertEquals(0, broken.open.get())
    }

    @Test
    fun aMicrophoneTakenAwayStillGivesWhatWasUnderstood() {
        assertEquals(SttResult.Final("Saat kaç?"), listen(FakeMic(speech = 30, frames = 50), FakeRecognizer()))
        assertTrue(listen(FakeMic(speech = 0, frames = 20), FakeRecognizer()) is SttResult.Unavailable)
    }

    @Test
    fun cancellingFreesTheMicrophoneAtOnce() = runBlocking {
        val mic = FakeMic(speech = 0)
        val recognizer = FakeRecognizer()
        val job = launch { LocalStt(recognizer) { mic }.listen({ }, { }, echo = EchoFilter("uzun bir cevap")) }
        delay(100)
        withTimeout(1_000) { job.cancelAndJoin() }
        assertEquals(1, mic.released)
        assertEquals(0, recognizer.open.get())
    }

    @Test
    fun theVoiceIsCutOnceWhenTheUserTalksOverIt() = runBlocking {
        val cut = CompletableDeferred<Unit>()
        var cuts = 0
        val result = withTimeout(10_000) {
            LocalStt(FakeRecognizer("Tamam yeter.")) { FakeMic(speech = 30) }.listen(
                { }, { assertFalse("the end comes after the cut", !cut.isCompleted) },
                echo = EchoFilter("Ankara Türkiye'nin başkentidir"), onBargeIn = { cuts++; cut.complete(Unit) }
            )
        }
        assertEquals(SttResult.Final("Tamam yeter."), result)
        assertEquals(1, cuts)
    }

    @Test
    fun readsTheNativeLines() {
        assertEquals(
            listOf(HeardWord("Saat", 12, 20), HeardWord("kaç?", 21, 30)),
            TinyAsr.parse("12 20 Saat\n21 30 kaç?\n")
        )
        assertEquals(emptyList<HeardWord>(), TinyAsr.parse(""))
    }
}
