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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The assistant's language model: [primary] answers, and [fallback] takes over when the primary has no key, answers with an error, or is
 * silent too long. With no key for the fallback, the user's own provider being all there is,
 * the primary gets more time and is asked every time. After a failure the fallback keeps answering for [holdMs], so a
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
    /** What the primary is right now: once the user changes it, an earlier failure no longer counts. */
    private val primaryId: () -> Any? = { null },
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val firstEventTimeoutMs: Long = FIRST_EVENT_TIMEOUT_MS,
    private val completeTimeoutMs: Long = COMPLETE_TIMEOUT_MS,
    private val holdMs: Long = HOLD_MS
) {

    @Volatile
    private var primaryDownUntil = 0L

    @Volatile
    private var downId: Any? = null

    private fun primaryUsable(): Boolean =
        primaryKey().isNotBlank() && (clock() >= primaryDownUntil || !fallbackUsable() || downId != primaryId())

    private fun fallbackUsable(): Boolean = fallbackKey().isNotBlank()

    /** Nobody to hand over to: waiting longer beats giving up. */
    private fun patience(ms: Long): Long = if (fallbackUsable()) ms else ms * ALONE_FACTOR

    private fun primaryFailed(why: String) {
        if (!fallbackUsable()) {
            DiagLog.event("LLM", "${primary.name} failed (${why.take(40)}), no fallback")
            return
        }
        primaryDownUntil = clock() + holdMs
        downId = primaryId()
        DiagLog.event("LLM", "${primary.name} failed ($why), ${fallback.name} for ${holdMs / 60_000} min")
    }

    /** [firstEventTimeoutMs]: how long the primary may think before its first word or tool call. */
    fun streamChat(
        messages: List<Message>,
        tools: List<ToolDefinition>,
        firstEventTimeoutMs: Long = this.firstEventTimeoutMs
    ): Flow<StreamEvent> = flow {
        if (!primaryUsable()) {
            emitAll(fromFallback(messages, tools))
            return@flow
        }
        var failure: String? = null
        var error: String? = null
        val patience = patience(firstEventTimeoutMs)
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
                    withTimeoutOrNull(patience) { events.receiveCatching() }
                }
                if (next == null) {
                    failure = "no answer in $patience ms"
                    break
                }
                val ev = next.getOrNull() ?: break // the primary's stream ended
                if (!started && ev.error != null) {
                    failure = ev.error.take(80)
                    error = ev.error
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
                emitAll(fromFallback(messages, tools))
            } else {
                emit(StreamEvent(error = error?.let { LlmSetup.explain(it) } ?: "Yapay zekâ servisi cevap vermedi."))
            }
        }
    }

    /** Its errors in words: no one is left to hand over to. */
    private fun fromFallback(messages: List<Message>, tools: List<ToolDefinition>): Flow<StreamEvent> =
        fallback.streamChat(messages, tools).map { ev -> ev.error?.let { ev.copy(error = LlmSetup.explain(it)) } ?: ev }

    /** The answer to tool results: streamed too, with more time to think about what the tools found. */
    fun streamFollowUp(messages: List<Message>, tools: List<ToolDefinition>): Flow<StreamEvent> =
        streamChat(messages, tools, completeTimeoutMs)

    /** Non-streaming completion for background work (memory). */
    suspend fun complete(messages: List<Message>, tools: List<ToolDefinition>): Message? {
        if (primaryUsable()) {
            val reply = withTimeoutOrNull(patience(completeTimeoutMs)) { primary.complete(messages, tools) }
            if (reply != null) return reply
            primaryFailed("no completion")
        }
        return if (fallbackUsable()) fallback.complete(messages, tools) else null
    }

    suspend fun describeImage(
        system: String,
        question: String,
        jpeg: ByteArray,
        maxTokens: Int = 4_000
    ): Result<String> = withFallback { it.describeImage(system, question, jpeg, maxTokens) }

    suspend fun completeJson(
        system: String,
        user: String,
        jpeg: ByteArray? = null,
        maxTokens: Int = 8_000
    ): Result<String> = withFallback { it.completeJson(system, user, jpeg, maxTokens) }

    private suspend fun withFallback(call: suspend (ChatBackend) -> Result<String>): Result<String> {
        var primaryError: Throwable? = null
        if (primaryUsable()) {
            val result = withTimeoutOrNull(patience(completeTimeoutMs)) { call(primary) }
            if (result != null && result.isSuccess) return result
            primaryError = result?.exceptionOrNull()
            // One question it thought about for too long: the fallback answers this one only
            if (primaryError is AnswerCutOffException) DiagLog.event("LLM", "${primary.name} thought too long, ${fallback.name} for this step")
            else primaryFailed(primaryError?.javaClass?.simpleName ?: "timeout")
        }
        if (fallbackUsable()) return call(fallback)
        return Result.failure(primaryError ?: IllegalStateException("no language model key"))
    }

    companion object {
        /** Muse thinks for up to 7 s before its first word; well past that it is stuck. */
        const val FIRST_EVENT_TIMEOUT_MS = 15_000L
        /** Leaves room for a full 8,000-token agent step (about 25 s). */
        const val COMPLETE_TIMEOUT_MS = 30_000L
        const val ALONE_FACTOR = 3
        const val HOLD_MS = 10 * 60_000L
    }
}
