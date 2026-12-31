package com.deepassist.llm

import android.os.SystemClock
import com.deepassist.util.CreditWatch
import com.deepassist.util.DiagLog
import com.deepassist.util.Net.forApi
import com.deepassist.data.CompletionResponse
import com.deepassist.data.Message
import com.deepassist.data.StreamResponse
import com.deepassist.data.ToolCall
import com.deepassist.data.ToolDefinition
import com.deepassist.data.ToolFunction
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Tool call assembled from multiple SSE deltas, keyed by stream index. */
class AccumulatingToolCall(val index: Int, val wireIndex: Int = index) {
    var extraContent: JsonElement? = null
    var id: String? = null
    var name: String? = null
    val arguments = StringBuilder()

    fun toToolCall(): ToolCall = ToolCall(
        id = id,
        type = "function",
        function = ToolFunction(name = name ?: "", arguments = arguments.toString()),
        extra_content = extraContent
    )
}

/** A chat API call that got an HTTP error back (the body is logged, never shown). */
class ChatHttpException(val provider: String, val code: Int) : IOException("$provider HTTP $code")

/** The model used up its tokens thinking and never got to the answer; the service itself is fine. */
class AnswerCutOffException(provider: String) : IOException("$provider ran out of tokens while thinking")

/** A language model service the assistant can talk to. */
interface ChatBackend {
    /** Short name for logs: "muse", "deepseek". */
    val name: String

    fun streamChat(messages: List<Message>, tools: List<ToolDefinition>): Flow<StreamEvent>

    /** Non-streaming completion for background work; null on any failure. */
    suspend fun complete(messages: List<Message>, tools: List<ToolDefinition>): Message?

    suspend fun describeImage(system: String, question: String, jpeg: ByteArray, maxTokens: Int = 4_000): Result<String>

    suspend fun completeJson(system: String, user: String, jpeg: ByteArray? = null, maxTokens: Int = 8_000): Result<String>
}

/**
 * One OpenAI-compatible chat completions service. [chatExtras], [imageExtras] and
 * [agentExtras] add the service's own request fields (thinking / reasoning settings) to
 * conversation turns, to image questions and to the screen agent's steps.
 */
class ChatProvider(
    /** Short name for logs: "muse", "deepseek". */
    val name: String,
    val endpoint: String,
    val model: String,
    /** The paid account behind it, told to [CreditWatch] when it runs out of credit. */
    val account: CreditWatch.Account,
    /** Fields for a conversation turn, from its messages and whether tools go with it. */
    val chatExtras: (List<Message>, Boolean) -> Map<String, Any> = { _, _ -> emptyMap() },
    val imageExtras: Map<String, Any> = emptyMap(),
    val agentExtras: Map<String, Any> = emptyMap(),
    /** Newer models of some services refuse any temperature. */
    val temperature: Boolean = true,
    /** Whether it knows response_format json_object. */
    val jsonMode: Boolean = true,
    /** The field that limits the answer's length. */
    val limitField: String = "max_tokens",
    /** Headers next to the bearer token, from the key. */
    val headers: (String) -> Map<String, String> = { emptyMap() },
    /** Makes a conversation that another model took part in acceptable to this one. */
    val adapt: (List<Message>) -> List<Message> = { it }
) {
    fun authorize(request: Request.Builder, key: String) {
        request.addHeader("Authorization", "Bearer $key")
        headers(key).forEach { (name, value) -> request.addHeader(name, value) }
    }

    companion object {
        /** Meta Muse Ember 1.1 on the Meta Model API. */
        val MUSE = ChatProvider(
            name = "muse",
            account = CreditWatch.Account.META,
            endpoint = "https://api.meta.ai/v1/chat/completions",
            model = "muse-ember-1.1",
            // Measured 2026-12-26: "high" starts answering in 2-7 s, an image takes about 3 s;
            // an "xhigh" agent step takes 1-2 s on an easy screen, up to 15 s on a hard one.
            // Reasoning counts towards max_tokens: too small a limit gives an empty answer
            chatExtras = { _, _ -> mapOf("reasoning_effort" to "high") },
            imageExtras = mapOf("reasoning_effort" to "high"),
            agentExtras = mapOf("reasoning_effort" to "xhigh")
        )

        val DEEPSEEK = ChatProvider(
            name = "deepseek",
            account = CreditWatch.Account.DEEPSEEK,
            endpoint = "https://api.deepseek.com/chat/completions",
            model = "deepseek-flash",
            // deepseek-flash thinks by default and answers HTTP 400 to a tool-call message
            // without its reasoning, which a turn started on another model never has
            chatExtras = { messages, _ ->
                val foreignToolCall = messages.any {
                    it.role == "assistant" && !it.tool_calls.isNullOrEmpty() && it.reasoning_content.isNullOrEmpty()
                }
                if (foreignToolCall) mapOf("thinking" to mapOf("type" to "disabled")) else emptyMap()
            },
            imageExtras = mapOf("thinking" to mapOf("type" to "disabled")),
            agentExtras = mapOf("thinking" to mapOf("type" to "disabled"))
        )
    }
}

data class StreamEvent(
    val contentDelta: String? = null,
    val toolCalls: List<AccumulatingToolCall>? = null,
    val finishReason: String? = null,
    val isComplete: Boolean = false,
    val error: String? = null,
    /** Thinking-mode reasoning of a tool-call turn; send it back as [Message.reasoning_content]. */
    val reasoning: String? = null
)

/** [providerSource] is asked on every request: the user can change the provider at any time. */
class ChatApiClient(
    private val providerSource: () -> ChatProvider,
    private val apiKeyProvider: () -> String
) : ChatBackend {

    constructor(provider: ChatProvider, apiKeyProvider: () -> String) : this({ provider }, apiKeyProvider)

    override val name: String get() = providerSource().name

    private val gson = Gson()
    private val jsonMediaType = "application/json".toMediaType()
    private val client = OkHttpClient.Builder().forApi("llm")
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    override fun streamChat(messages: List<Message>, tools: List<ToolDefinition>): Flow<StreamEvent> = flow {
        val provider = providerSource()
        val apiKey = apiKeyProvider()
        if (apiKey.isBlank()) {
            emit(StreamEvent(error = "${provider.name} API anahtarı ayarlanmamış."))
            return@flow
        }

        val request = buildRequest(provider, apiKey, messages, tools, stream = true)

        val requestStart = SystemClock.elapsedRealtime()
        val call = client.newCall(request)
        coroutineScope {
            // A blocking socket read ignores coroutine cancellation: cancel the HTTP call
            // itself, so ending a session stops the request at once instead of waiting for it
            val canceller = launch {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val detail = try {
                            resp.body?.string()?.take(300)
                        } catch (e: Exception) {
                            null
                        }
                        httpFailed(provider, resp.code, detail)
                        emit(StreamEvent(error = "${provider.name} API hatası (HTTP ${resp.code}). ${detail.orEmpty()}"))
                        return@use
                    }
                    val source = resp.body?.source()
                    if (source == null) {
                        emit(StreamEvent(error = "${provider.name} API boş yanıt döndürdü."))
                        return@use
                    }

                    val accumulating = sortedMapOf<Int, AccumulatingToolCall>()

                    var firstDeltaLogged = false
                    var announcedFirstToolCall = false
                    val reasoning = StringBuilder()

                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank() || !line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") break

                        val parsed = try {
                            gson.fromJson(data, StreamResponse::class.java)
                        } catch (e: Exception) {
                            null
                        } ?: continue
                        val choice = parsed.choices?.firstOrNull() ?: continue
                        val delta = choice.delta
                        if (!firstDeltaLogged && (delta?.content != null || delta?.tool_calls != null)) {
                            // The model's own time to its first answer token (reasoning included)
                            firstDeltaLogged = true
                            DiagLog.event("Net", "${provider.name} first answer token ${SystemClock.elapsedRealtime() - requestStart} ms")
                        }

                        delta?.reasoning_content?.let { reasoning.append(it) }

                        // Disjoint branches (gotcha #6): a delta is either tool-call data or content
                        when {
                            !delta?.tool_calls.isNullOrEmpty() -> {
                                for (tc in delta?.tool_calls.orEmpty()) {
                                    // Gemini numbers parallel calls all 0: another id is another call
                                    val sameIndex = accumulating.values.lastOrNull { it.wireIndex == tc.index }
                                    val another = tc.function?.name != null && tc.id != null &&
                                        sameIndex?.id != null && sameIndex.id != tc.id
                                    val acc = sameIndex?.takeUnless { another }
                                        ?: AccumulatingToolCall(accumulating.size, tc.index).also { accumulating[it.index] = it }
                                    tc.extra_content?.let { acc.extraContent = it }
                                    tc.id?.let { acc.id = it }
                                    tc.function?.name?.let { acc.name = (acc.name ?: "") + it }
                                    tc.function?.arguments?.let { acc.arguments.append(it) }
                                }
                                // Early signal so the orchestrator can speak the thinking phrase
                                // as soon as the first tool call is identified
                                if (!announcedFirstToolCall) {
                                    val first = accumulating.values.firstOrNull()
                                    if (first != null && !first.name.isNullOrBlank()) {
                                        announcedFirstToolCall = true
                                        emit(StreamEvent(toolCalls = listOf(first)))
                                    }
                                }
                            }
                            delta?.content != null -> emit(StreamEvent(contentDelta = delta.content))
                        }

                        // finish_reason handled separately so it is never clobbered
                        when (choice.finish_reason) {
                            // Some services end a turn of tool calls with "stop"
                            "tool_calls", "stop" -> if (accumulating.isNotEmpty()) {
                                emit(
                                    StreamEvent(
                                        toolCalls = accumulating.values.toList(),
                                        finishReason = "tool_calls",
                                        reasoning = reasoning.toString().ifEmpty { null }
                                    )
                                )
                                return@use
                            } else {
                                emit(StreamEvent(finishReason = "stop", isComplete = true))
                                return@use
                            }
                        }
                    }
                    // Stream ended without an explicit finish_reason
                    if (accumulating.isNotEmpty()) {
                        emit(
                            StreamEvent(
                                toolCalls = accumulating.values.toList(),
                                finishReason = "tool_calls",
                                reasoning = reasoning.toString().ifEmpty { null }
                            )
                        )
                    } else {
                        emit(StreamEvent(finishReason = "stop", isComplete = true))
                    }
                }
            } finally {
                canceller.cancel()
            }
        }
    }
        .catch { e -> emit(StreamEvent(error = "Bağlantı hatası: ${e.message}")) }
        .flowOn(Dispatchers.IO)

    /** Non-streaming completion for background work. */
    override suspend fun complete(messages: List<Message>, tools: List<ToolDefinition>): Message? =
        withContext(Dispatchers.IO) {
            val apiKey = apiKeyProvider()
            if (apiKey.isBlank()) return@withContext null
            val provider = providerSource()
            try {
                val request = buildRequest(provider, apiKey, messages, tools, stream = false)
                client.newCall(request).executeCancellable { resp ->
                    if (!resp.isSuccessful) {
                        val detail = runCatching { resp.body?.string()?.take(300) }.getOrNull()
                        Log.w(TAG, "${provider.name} complete HTTP ${resp.code}: $detail")
                        httpFailed(provider, resp.code, detail)
                        return@executeCancellable null
                    }
                    val body = resp.body?.string() ?: return@executeCancellable null
                    val parsed = gson.fromJson(body, CompletionResponse::class.java)
                    parsed.choices?.firstOrNull()?.message
                }
            } catch (e: Exception) {
                ensureActive() // a cancelled call ends in an IOException
                Log.w(TAG, "${provider.name} complete failed: ${e.javaClass.simpleName} ${e.message}")
                null
            }
        }

    /**
     * One image plus a question (about 3 s for a 1280 px JPEG). The image travels
     * inline in this request only and never enters the conversation history.
     */
    override suspend fun describeImage(
        system: String,
        question: String,
        jpeg: ByteArray,
        maxTokens: Int
    ): Result<String> = rawCompletion(
        system = system,
        userContent = listOf(textPart(question), imagePart(jpeg)),
        maxTokens = maxTokens,
        extras = { it.imageExtras },
        json = false
    )

    /**
     * A JSON-only answer (response_format json_object) — the screen agent's
     * one-action-per-step calls. [jpeg] adds a screenshot when needed.
     */
    override suspend fun completeJson(
        system: String,
        user: String,
        jpeg: ByteArray?,
        maxTokens: Int
    ): Result<String> = rawCompletion(
        system = system,
        userContent = listOfNotNull(textPart(user), jpeg?.let { imagePart(it) }),
        maxTokens = maxTokens,
        extras = { it.agentExtras },
        json = true
    )

    private suspend fun rawCompletion(
        system: String,
        userContent: List<Map<String, Any>>,
        maxTokens: Int,
        extras: (ChatProvider) -> Map<String, Any>,
        json: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        val provider = providerSource()
        val apiKey = apiKeyProvider()
        if (apiKey.isBlank()) return@withContext Result.failure(IOException("${provider.name} key missing"))
        val payload = mutableMapOf<String, Any>(
            "model" to provider.model,
            "messages" to listOf(
                mapOf("role" to "system", "content" to system),
                mapOf("role" to "user", "content" to userContent)
            ),
            "stream" to false,
            provider.limitField to maxTokens
        )
        if (provider.temperature) payload["temperature"] = 0.3
        payload.putAll(extras(provider))
        if (json && provider.jsonMode) payload["response_format"] = mapOf("type" to "json_object")
        val request = Request.Builder()
            .url(provider.endpoint)
            .apply { provider.authorize(this, apiKey) }
            .post(gson.toJson(payload).toRequestBody(jsonMediaType))
            .build()
        try {
            client.newCall(request).executeCancellable { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Log.w(TAG, "${provider.name} rawCompletion HTTP ${resp.code}: ${body.take(300)}")
                    httpFailed(provider, resp.code, body.take(300))
                    return@executeCancellable Result.failure(ChatHttpException(provider.name, resp.code))
                }
                val choice = JsonParser.parseString(body).asJsonObject
                    .getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
                val content = choice?.getAsJsonObject("message")?.get("content")
                    ?.takeUnless { it.isJsonNull }?.asString
                val cutOff = choice?.get("finish_reason")?.takeUnless { it.isJsonNull }?.asString == "length"
                when {
                    !content.isNullOrBlank() -> Result.success(content.trim())
                    cutOff -> Result.failure(AnswerCutOffException(provider.name))
                    else -> Result.failure(IOException("empty answer"))
                }
            }
        } catch (e: Exception) {
            ensureActive() // a cancelled call ends in an IOException
            Log.w(TAG, "${provider.name} rawCompletion failed: ${e.javaClass.simpleName} ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Runs the call and hands its response to [read]. Cancelling the coroutine cancels the
     * HTTP call too: a step that thinks for 15 s must not outlive the session it belongs to.
     */
    private suspend fun <T> Call.executeCancellable(read: (Response) -> T): T = coroutineScope {
        val call = this@executeCancellable
        val canceller = launch {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use(read)
        } finally {
            canceller.cancel()
        }
    }

    /** Logs an HTTP error and tells [CreditWatch] when it means the account ran out of credit. */
    private fun httpFailed(provider: ChatProvider, code: Int, body: String?) {
        val credit = CreditWatch.looksLikeCredit(code, body)
        DiagLog.event("Net", "${provider.name} HTTP $code${if (credit) " (credit)" else ""}")
        if (credit) CreditWatch.report(provider.account)
    }

    private fun textPart(text: String): Map<String, Any> = mapOf("type" to "text", "text" to text)

    private fun imagePart(jpeg: ByteArray): Map<String, Any> = mapOf(
        "type" to "image_url",
        "image_url" to mapOf(
            "url" to "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg),
            "detail" to "high"
        )
    )

    private fun buildRequest(
        provider: ChatProvider,
        apiKey: String,
        messages: List<Message>,
        tools: List<ToolDefinition>,
        stream: Boolean
    ): Request {
        val payload = mutableMapOf<String, Any>(
            "model" to provider.model,
            "messages" to provider.adapt(messages),
            "stream" to stream
        )
        if (provider.temperature) payload["temperature"] = 0.7
        if (tools.isNotEmpty()) {
            payload["tools"] = tools
        }
        payload.putAll(provider.chatExtras(messages, tools.isNotEmpty()))
        return Request.Builder()
            .url(provider.endpoint)
            .apply { provider.authorize(this, apiKey) }
            .addHeader("Content-Type", "application/json")
            .post(gson.toJson(payload).toRequestBody(jsonMediaType))
            .build()
    }

    private companion object {
        const val TAG = "ChatApiClient"
    }
}
