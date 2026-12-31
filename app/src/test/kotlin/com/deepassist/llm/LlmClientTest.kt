package com.deepassist.llm

import com.deepassist.data.Message
import com.deepassist.data.ToolDefinition
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmClientTest {

    private class FakeBackend(
        override val name: String,
        private val stream: () -> Flow<StreamEvent> = { flow { emit(StreamEvent(contentDelta = name)) } },
        private val reply: suspend () -> Message? = { Message(role = "assistant", content = name) },
        private val json: suspend () -> Result<String> = { Result.success(name) }
    ) : ChatBackend {
        var streamCalls = 0
        var completeCalls = 0

        override fun streamChat(messages: List<Message>, tools: List<ToolDefinition>): Flow<StreamEvent> {
            streamCalls++
            return stream()
        }

        override suspend fun complete(messages: List<Message>, tools: List<ToolDefinition>): Message? {
            completeCalls++
            return reply()
        }

        override suspend fun describeImage(system: String, question: String, jpeg: ByteArray, maxTokens: Int) = json()

        override suspend fun completeJson(system: String, user: String, jpeg: ByteArray?, maxTokens: Int) = json()
    }

    private var now = 0L

    private fun client(primary: ChatBackend, fallback: ChatBackend, primaryKey: String = "k") = LlmClient(
        primary = primary,
        primaryKey = { primaryKey },
        fallback = fallback,
        fallbackKey = { "k" },
        clock = { now },
        firstEventTimeoutMs = 200,
        completeTimeoutMs = 200,
        holdMs = 1_000
    )

    private fun texts(events: List<StreamEvent>) = events.mapNotNull { it.contentDelta ?: it.error }

    /** The user's own provider: no fallback key. */
    private fun alone(only: ChatBackend) = LlmClient(
        primary = only, primaryKey = { "k" }, fallback = FakeBackend("deepseek"), fallbackKey = { "" },
        clock = { now }, firstEventTimeoutMs = 100, completeTimeoutMs = 100, holdMs = 1_000
    )

    @Test
    fun aLoneProviderIsAskedAgainRightAfterAFailure() = runBlocking {
        var fail = true
        val only = FakeBackend("user", stream = {
            flow { emit(if (fail) StreamEvent(error = "user API hatası (HTTP 401). no") else StreamEvent(contentDelta = "ok")) }
        })
        val client = alone(only)
        assertTrue(texts(client.streamChat(emptyList(), emptyList()).toList()).single().startsWith("Anahtar kabul edilmedi"))
        fail = false
        assertEquals(listOf("ok"), texts(client.streamChat(emptyList(), emptyList()).toList()))
        assertEquals(2, only.streamCalls)
    }

    @Test
    fun aChangedPrimaryIsTriedAtOnce() = runBlocking {
        var id = "eski"
        val main = FakeBackend("main", stream = {
            flow { emit(if (id == "eski") StreamEvent(error = "main (HTTP 401)") else StreamEvent(contentDelta = "main")) }
        })
        val client = LlmClient(
            primary = main, primaryKey = { "k" }, fallback = FakeBackend("backup"), fallbackKey = { "k" },
            primaryId = { id }, clock = { now }, firstEventTimeoutMs = 200, completeTimeoutMs = 200, holdMs = 1_000
        )
        assertEquals(listOf("backup"), texts(client.streamChat(emptyList(), emptyList()).toList()))
        assertEquals(listOf("backup"), texts(client.streamChat(emptyList(), emptyList()).toList()))
        assertEquals(1, main.streamCalls) // held
        id = "yeni"
        assertEquals(listOf("main"), texts(client.streamChat(emptyList(), emptyList()).toList()))
    }

    @Test
    fun aLoneProviderGetsMoreTime() = runBlocking {
        val slow = FakeBackend("user", json = { kotlinx.coroutines.delay(180); Result.success("ok") })
        assertEquals("ok", alone(slow).completeJson("s", "u").getOrThrow())
    }

    @Test
    fun primaryAnswersWhenHealthy() = runBlocking {
        val muse = FakeBackend("muse")
        val deepseek = FakeBackend("deepseek")
        assertEquals(listOf("muse"), texts(client(muse, deepseek).streamChat(emptyList(), emptyList()).toList()))
        assertEquals(0, deepseek.streamCalls)
    }

    @Test
    fun errorBeforeAnyAnswerSwitchesToFallback() = runBlocking {
        val muse = FakeBackend("muse", stream = { flow { emit(StreamEvent(error = "muse API hatası (HTTP 500)")) } })
        val deepseek = FakeBackend("deepseek")
        assertEquals(listOf("deepseek"), texts(client(muse, deepseek).streamChat(emptyList(), emptyList()).toList()))
    }

    @Test
    fun silentPrimarySwitchesToFallback() = runBlocking {
        val muse = FakeBackend("muse", stream = { flow { awaitCancellation() } })
        val deepseek = FakeBackend("deepseek")
        assertEquals(listOf("deepseek"), texts(client(muse, deepseek).streamChat(emptyList(), emptyList()).toList()))
    }

    @Test
    fun errorAfterTheAnswerStartedIsPassedOn() = runBlocking {
        val muse = FakeBackend("muse", stream = {
            flow {
                emit(StreamEvent(contentDelta = "Merhaba"))
                emit(StreamEvent(error = "Bağlantı hatası"))
            }
        })
        val deepseek = FakeBackend("deepseek")
        val events = client(muse, deepseek).streamChat(emptyList(), emptyList()).toList()
        assertEquals(listOf("Merhaba", "Bağlantı hatası"), texts(events))
        assertEquals(0, deepseek.streamCalls)
    }

    @Test
    fun fallbackIsKeptForTheHoldThenPrimaryIsTriedAgain() = runBlocking {
        var museFails = true
        val muse = FakeBackend("muse", reply = { if (museFails) null else Message(role = "assistant", content = "muse") })
        val deepseek = FakeBackend("deepseek")
        val llm = client(muse, deepseek)

        assertEquals("deepseek", llm.complete(emptyList(), emptyList())?.content)
        museFails = false
        now = 500 // still within the hold: Muse isn't asked
        assertEquals("deepseek", llm.complete(emptyList(), emptyList())?.content)
        assertEquals(1, muse.completeCalls)
        now = 1_500 // hold over
        assertEquals("muse", llm.complete(emptyList(), emptyList())?.content)
    }

    @Test
    fun missingPrimaryKeyUsesFallbackDirectly() = runBlocking {
        val muse = FakeBackend("muse")
        val deepseek = FakeBackend("deepseek")
        val llm = client(muse, deepseek, primaryKey = "")
        assertEquals(listOf("deepseek"), texts(llm.streamChat(emptyList(), emptyList()).toList()))
        assertEquals(0, muse.streamCalls)
    }

    @Test
    fun jsonCallFallsBackOnFailure() = runBlocking {
        val muse = FakeBackend("muse", json = { Result.failure(IOException("HTTP 503")) })
        val deepseek = FakeBackend("deepseek")
        val result = client(muse, deepseek).completeJson("s", "u")
        assertTrue(result.isSuccess)
        assertEquals("deepseek", result.getOrNull())
    }

    @Test
    fun thinkingTooLongOnceDoesNotRetireThePrimary() = runBlocking {
        var tooLong = true
        val muse = FakeBackend("muse", json = {
            if (tooLong) Result.failure(AnswerCutOffException("muse")) else Result.success("muse")
        })
        val deepseek = FakeBackend("deepseek")
        val llm = client(muse, deepseek)
        assertEquals("deepseek", llm.completeJson("s", "u").getOrNull())
        tooLong = false
        assertEquals("muse", llm.completeJson("s", "u").getOrNull())
    }

    @Test
    fun deepSeekTurnsThinkingOffForAnotherModelsToolCall() {
        val museToolCall = Message(
            role = "assistant",
            tool_calls = listOf(com.deepassist.data.ToolCall(id = "1", type = "function",
                function = com.deepassist.data.ToolFunction(name = "get_weather", arguments = "{}")))
        )
        assertEquals(
            mapOf("thinking" to mapOf("type" to "disabled")),
            ChatProvider.DEEPSEEK.chatExtras(listOf(museToolCall), true)
        )
        val ownToolCall = museToolCall.copy(reasoning_content = "hava aracı")
        assertEquals(emptyMap<String, Any>(), ChatProvider.DEEPSEEK.chatExtras(listOf(ownToolCall), true))
    }

    @Test
    fun aFollowUpMayThinkLongerThanAFirstAnswer() = runBlocking {
        fun slow() = FakeBackend("muse", stream = { flow { kotlinx.coroutines.delay(150); emit(StreamEvent(contentDelta = "muse")) } })
        fun client(muse: ChatBackend) = LlmClient(
            muse, { "k" }, FakeBackend("deepseek"), { "k" }, clock = { now },
            firstEventTimeoutMs = 50, completeTimeoutMs = 2_000, holdMs = 1_000
        )
        assertEquals(listOf("deepseek"), texts(client(slow()).streamChat(emptyList(), emptyList()).toList()))
        assertEquals(listOf("muse"), texts(client(slow()).streamFollowUp(emptyList(), emptyList()).toList()))
    }
}
