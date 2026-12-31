package com.deepassist.llm

import com.deepassist.data.Message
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
    private fun client(delayMs: Long = 0): ChatApiClient {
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
                            val body = """{"choices":[{"message":{"role":"assistant","content":"tamam"}}]}"""
                            it.getOutputStream().write(
                                ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n" +
                                    "Content-Length: ${body.length}\r\n\r\n$body").toByteArray()
                            )
                        }
                    }
                }
            }
        }
        val muse = ChatProvider.MUSE
        return ChatApiClient(
            ChatProvider(
                name = "muse",
                endpoint = "http://127.0.0.1:${server.localPort}/",
                model = muse.model,
                account = CreditWatch.Account.META,
                chatExtras = muse.chatExtras,
                imageExtras = muse.imageExtras,
                agentExtras = muse.agentExtras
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
