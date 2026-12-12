package com.deepassist.llm

import android.os.SystemClock
import com.deepassist.data.Message
import com.deepassist.data.ToolDefinition
import com.deepassist.util.DiagLog
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The assistant's language model: [primary] (Muse Ember) answers, and [fallback]
 * (DeepSeek) takes over when the primary has no key, answers with an error, or is
 * silent too long. After a failure the fallback keeps answering for [holdMs], so a
 * service that is down doesn't cost every turn a timeout.
 *
 * A streamed answer switches only before its first piece arrived: once words or a
 * tool call went out, an error is passed on rather than starting the answer again.
 */
class LlmClient(
    private val primary: ChatBackend,
    private val primaryKey: () -> String,
    private val fallback: ChatBackend,
    private val fallbackKey: () -> String,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val firstEventTimeoutMs: Long = FIRST_EVENT_TIMEOUT_MS,
    private val completeTimeoutMs: Long = COMPLETE_TIMEOUT_MS,
    private val holdMs: Long = HOLD_MS
) {

    @Volatile
    private var primaryDownUntil = 0L

    private fun primaryUsable(): Boolean =
        primaryKey().isNotBlank() && clock() >= primaryDownUntil

    private fun fallbackUsable(): Boolean = fallbackKey().isNotBlank()

    private fun primaryFailed(why: String) {
        primaryDownUntil = clock() + holdMs
        DiagLog.event("LLM", "${primary.name} failed ($why), ${fallback.name} for ${holdMs / 60_000} min")
    }

    fun streamChat(messages: List<Message>, tools: List<ToolDefinition>): Flow<StreamEvent> = flow {
        if (!primaryUsable()) {
            emitAll(fallback.streamChat(messages, tools))
            return@flow
        }
        var failure: String? = null
        coroutineScope {
            val events = Channel<StreamEvent>(Channel.UNLIMITED)
            val producer = launch {
                try {
                    primary.streamChat(messages, tools).collect { events.send(it) }
                } finally {
                    events.close()
                }
            }
            var started = false
            while (true) {
                val next = if (started) {
                    events.receiveCatching()
                } else {
                    withTimeoutOrNull(firstEventTimeoutMs) { events.receiveCatching() }
                }
                if (next == null) {
                    failure = "no answer in $firstEventTimeoutMs ms"
                    break
                }
                val ev = next.getOrNull() ?: break // the primary's stream ended
                if (!started && ev.error != null) {
                    failure = ev.error.take(80)
                    break
                }
                started = true
                emit(ev)
            }
            producer.cancel()
        }
        failure?.let { why ->
            primaryFailed(why)
            if (fallbackUsable()) {
                emitAll(fallback.streamChat(messages, tools))
            } else {
                emit(StreamEvent(error = "Yapay zekâ servisine ulaşılamadı."))
            }
        }
    }

    /** Non-streaming completion used for tool-result follow-ups. */
    suspend fun complete(messages: List<Message>, tools: List<ToolDefinition>): Message? {
        if (primaryUsable()) {
            val reply = withTimeoutOrNull(completeTimeoutMs) { primary.complete(messages, tools) }
            if (reply != null) return reply
            primaryFailed("no completion")
        }
        return if (fallbackUsable()) fallback.complete(messages, tools) else null
    }

    suspend fun describeImage(
        system: String,
        question: String,
        jpeg: ByteArray,
        maxTokens: Int = 700
    ): Result<String> = withFallback { it.describeImage(system, question, jpeg, maxTokens) }

    suspend fun completeJson(
        system: String,
        user: String,
        jpeg: ByteArray? = null,
        maxTokens: Int = 500
    ): Result<String> = withFallback { it.completeJson(system, user, jpeg, maxTokens) }

    private suspend fun withFallback(call: suspend (ChatBackend) -> Result<String>): Result<String> {
        var primaryError: Throwable? = null
        if (primaryUsable()) {
            val result = withTimeoutOrNull(completeTimeoutMs) { call(primary) }
            if (result != null && result.isSuccess) return result
            primaryError = result?.exceptionOrNull()
            primaryFailed(primaryError?.javaClass?.simpleName ?: "timeout")
        }
        if (fallbackUsable()) return call(fallback)
        return Result.failure(primaryError ?: IllegalStateException("no language model key"))
    }

    companion object {
        /** Muse answers in about 1.5 s; well past that it is stuck, not thinking. */
        const val FIRST_EVENT_TIMEOUT_MS = 15_000L
        const val COMPLETE_TIMEOUT_MS = 30_000L
        const val HOLD_MS = 10 * 60_000L
    }
}
