package com.deepassist.agent

import com.deepassist.speech.EchoFilter
import com.deepassist.speech.SttResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentBargeInTest {

    private class Fake(val usable: Boolean = true) : AgentBargeIn.Hooks {
        val talk = CompletableDeferred<Unit>()
        val result = CompletableDeferred<SttResult>()
        var listens = 0
        var released = 0
        var falseAlarms = 0

        override fun usable() = usable
        override fun mediaPlaying() = false
        override suspend fun listen(echo: EchoFilter, onTalking: () -> Unit): SttResult {
            listens++
            try {
                if (listens > 1) awaitCancellation()
                talk.await()
                onTalking()
                return result.await()
            } finally {
                released++
            }
        }
        override fun onTalking() = Unit
        override fun onFalseAlarm() { falseAlarms++ }
        override fun now() = 0L
    }

    @Test
    fun agentWaitsForTheWholeSentence() = runBlocking {
        val fake = Fake()
        val bargeIn = AgentBargeIn(this, fake)
        bargeIn.start()
        yield()
        assertNull("nobody talks: carry on", bargeIn.heard())

        fake.talk.complete(Unit)
        yield()
        val heard = async { bargeIn.heard() }
        yield()
        assertFalse("still talking: the agent holds", heard.isCompleted)
        fake.result.complete(SttResult.Final("tamam bu videoyu aç"))
        assertEquals("tamam bu videoyu aç", withTimeout(2_000) { heard.await() })
        bargeIn.stop()
    }

    @Test
    fun noiseLetsTheAgentGoOnAndListensAgain() = runBlocking {
        val fake = Fake()
        val bargeIn = AgentBargeIn(this, fake)
        bargeIn.start()
        fake.talk.complete(Unit)
        fake.result.complete(SttResult.NoSpeech)
        withTimeout(2_000) { while (fake.listens < 2) kotlinx.coroutines.delay(20) }
        assertNull(bargeIn.heard())
        assertEquals(1, fake.falseAlarms)
        bargeIn.stop()
    }

    @Test
    fun aQuestionGetsTheMicrophoneForItself() = runBlocking {
        val fake = Fake()
        val bargeIn = AgentBargeIn(this, fake)
        bargeIn.start()
        yield()
        bargeIn.paused { assertEquals("microphone released", fake.listens, fake.released) }
        yield()
        assertTrue("listening again afterwards", fake.listens > fake.released)
        bargeIn.stop()
    }

    @Test
    fun withoutTheRecognizerNothingChanges() = runBlocking {
        val fake = Fake(usable = false)
        val bargeIn = AgentBargeIn(this, fake)
        bargeIn.start()
        yield()
        assertEquals(0, fake.listens)
        assertNull(bargeIn.heard())
    }
}
