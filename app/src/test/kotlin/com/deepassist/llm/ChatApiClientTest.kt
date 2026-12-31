package com.deepassist.llm

import com.deepassist.data.Message
import org.junit.Assert.assertFalse
import kotlinx.coroutines.flow.toList
import com.deepassist.data.ToolParameters
import com.deepassist.data.ToolDefinition
import com.deepassist.data.FunctionDef
import com.deepassist.util.CreditWatch
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What really goes over the wire, against a tiny local HTTP server. */
class ChatApiClientTest {

    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    private val requests = LinkedBlockingQueue<JsonObject>()

    @After
    fun close() = server.close()

    /** Answers every request after [delayMs]. */
    private fun client(delayMs: Long = 0, of: ChatProvider = ChatProvider.MUSE, answer: String? = null): ChatApiClient {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        socket.use {
                            val input = it.getInputStream()
                            val head = StringBuilder()
                            while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                            val length = Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt()
                            requests.put(JsonParser.parseString(String(input.readNBytes(length))).asJsonObject)
                            Thread.sleep(delayMs)
                            val body = answer ?: """{"choices":[{"message":{"role":"assistant","content":"tamam"}}]}"""
                            it.getOutputStream().write(
                                ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n" +
                                    "Content-Length: ${body.toByteArray().size}\r\n\r\n$body").toByteArray()
                            )
                        }
                    }
                }
            }
        }
        return ChatApiClient(
            ChatProvider(
                name = of.name,
                endpoint = "http://127.0.0.1:${server.localPort}/",
                model = of.model,
                account = CreditWatch.Account.META,
                chatExtras = of.chatExtras,
                imageExtras = of.imageExtras,
                agentExtras = of.agentExtras,
                temperature = of.temperature,
                jsonMode = of.jsonMode,
                limitField = of.limitField,
                headers = of.headers
            )
        ) { "test" }
    }

    private fun sent() = requests.poll(5, TimeUnit.SECONDS)!!

    @Test
    fun museThinksHighAndTheScreenAgentExtraHigh() = runBlocking {
        val client = client()

        assertEquals("tamam", client.complete(listOf(Message(role = "user", content = "selam")), emptyList())?.content)
        assertEquals("high", sent()["reasoning_effort"].asString)

        assertEquals("tamam", client.describeImage("s", "q", ByteArray(3)).getOrThrow())
        assertEquals("high", sent()["reasoning_effort"].asString)

        assertEquals("tamam", client.completeJson("s", "u").getOrThrow())
        val step = sent()
        assertEquals("xhigh", step["reasoning_effort"].asString)
        // Reasoning counts towards the limit; at 800 a hard screen came back empty
        assertTrue(step["max_tokens"].asInt >= 8_000)
    }

    private val tool = ToolDefinition(function = FunctionDef("saat", "Saat", ToolParameters(properties = emptyMap(), required = emptyList())))
    private val hello = listOf(Message(role = "user", content = "selam"))

    @Test
    fun openAiGetsOnlyFieldsItTakes() = runBlocking {
        val client = client(of = LlmPreset.OPENAI.build("gpt-6-luna"))
        client.complete(hello, listOf(tool))
        sent().let {
            assertEquals("none", it["reasoning_effort"].asString) // tools need reasoning off
            assertFalse(it.has("temperature"))
        }
        client.completeJson("s", "u")
        sent().let {
            assertTrue(it.has("max_completion_tokens"))
            assertFalse(it.has("max_tokens") || it.has("temperature"))
            assertEquals("json_object", it["response_format"].asJsonObject["type"].asString)
        }
    }

    @Test
    fun claudeGetsNoTemperatureAndNoJsonMode() = runBlocking {
        val client = client(of = LlmPreset.ANTHROPIC.build(""))
        client.completeJson("s", "u")
        val step = sent()
        assertEquals("claude-haiku-5-5", step["model"].asString)
        assertFalse(step.has("temperature") || step.has("response_format"))
    }

    /** Gemini: parallel calls all numbered 0, a signature on the call, "stop" at the end. */
    @Test
    fun geminiToolCallsArriveWhole() = runBlocking {
        fun call(id: String, name: String, extra: String = "") =
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"$id"$extra,"function":{"name":"$name","arguments":"{}"}}]}}]}"""
        val stream = listOf(
            call("a", "saat", ""","extra_content":{"google":{"thought_signature":"imza"}}"""), call("b", "hava"),
            """data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""", "data: [DONE]"
        ).joinToString("\n\n", postfix = "\n\n")
        val events = client(of = LlmPreset.GEMINI.build(""), answer = stream).streamChat(hello, listOf(tool)).toList()
        val calls = events.last { it.finishReason == "tool_calls" }.toolCalls!!.map { it.toToolCall() }
        assertEquals(listOf("saat", "hava"), calls.map { it.function!!.name })
        assertEquals("""{"google":{"thought_signature":"imza"}}""", calls[0].extra_content.toString())
    }

    /** Some servers send an empty tool_calls list next to the words. */
    @Test
    fun wordsNextToAnEmptyToolListAreKept() = runBlocking {
        val stream = """data: {"choices":[{"index":0,"delta":{"content":"tamam","tool_calls":[]},"finish_reason":"stop"}]}""" + "\n\n"
        val events = client(of = LlmPreset.OPENROUTER.build(""), answer = stream).streamChat(hello, listOf(tool)).toList()
        assertEquals("tamam", events.first().contentDelta)
        assertTrue(events.last().isComplete)
    }

    @Test
    fun cancellingStopsTheRequestAtOnce() = runBlocking {
        val client = client(delayMs = 5_000)
        val start = System.nanoTime()
        assertNull(withTimeoutOrNull(500) { client.completeJson("s", "u") })
        assertNull(withTimeoutOrNull(500) { client.complete(listOf(Message(role = "user", content = "selam")), emptyList()) })
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000)
    }
}
