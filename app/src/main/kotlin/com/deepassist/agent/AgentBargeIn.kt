package com.deepassist.agent

import com.deepassist.speech.EchoFilter
import com.deepassist.speech.SttResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Lets the user talk to the screen agent while it works ("tamam, bu videoyu aç",
 * "dur"): the microphone stays open for the whole run, not only while something is
 * read out. The agent asks [heard] before every action, so nothing more is tapped
 * once the user starts talking.
 *
 * Pure coroutines; the service supplies the recognizer and the feedback.
 */
class AgentBargeIn(
    private val scope: CoroutineScope,
    private val hooks: Hooks
) {

    interface Hooks {
        /** Barge-in needs the recognizer on the phone; without it the agent works as before. */
        fun usable(): Boolean

        /** Another app is playing sound that the microphone may pick up. */
        fun mediaPlaying(): Boolean

        /** Listens until the user talks over [echo]; calls [onTalking] once they do. */
        suspend fun listen(echo: EchoFilter, onTalking: () -> Unit): SttResult

        /** The user started talking: stop the voice, show that we listen. */
        fun onTalking()

        /** It was noise after all; the agent carries on. */
        fun onFalseAlarm()

        fun now(): Long
    }

    private sealed interface State {
        data object Quiet : State
        data object Talking : State
        data class Heard(val text: String) : State
    }

    private val state = MutableStateFlow<State>(State.Quiet)
    private var job: Job? = null

    @Volatile private var speaking = false
    @Volatile private var spokeUntil = Long.MIN_VALUE / 2

    private val echo = EchoFilter("") {
        when {
            // Foreign titles come back misheard; it takes more than two odd words then
            speaking || hooks.now() - spokeUntil < ECHO_TAIL_MS -> EchoFilter.Mode.STRICT
            hooks.mediaPlaying() -> EchoFilter.Mode.COMMAND_ONLY
            else -> EchoFilter.Mode.NORMAL
        }
    }

    /** [alreadySpeaking]: a status phrase that may still be playing. */
    fun start(alreadySpeaking: String? = null) {
        alreadySpeaking?.let { echo.add(it) }
        if (job?.isActive == true || state.value is State.Heard || !hooks.usable()) return
        job = scope.launch { listenLoop() }
    }

    private suspend fun listenLoop() {
        var failures = 0
        try {
            while (scope.isActive && failures < MAX_FAILURES) {
                val result = hooks.listen(echo) {
                    state.value = State.Talking
                    hooks.onTalking()
                }
                val text = (result as? SttResult.Final)?.text?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    state.value = State.Heard(text)
                    return
                }
                if (state.value == State.Talking) {
                    hooks.onFalseAlarm()
                    state.value = State.Quiet
                }
                // Another app may take the microphone for a while: try again
                if (result is SttResult.Unavailable) failures++
                delay(RETRY_MS)
            }
        } finally {
            // Never leave the agent waiting for words that won't come
            if (state.value == State.Talking) state.value = State.Quiet
        }
    }

    /** Reads [text] with [say], so that it isn't taken for the user. */
    suspend fun speak(text: String, say: suspend (String) -> Unit) {
        echo.add(text)
        speaking = true
        try {
            say(text)
        } finally {
            speaking = false
            spokeUntil = hooks.now()
        }
    }

    /** What the user said, waiting for the end of the sentence if they are talking; null: carry on. */
    suspend fun heard(): String? = (state.first { it != State.Talking } as? State.Heard)?.text

    /** Frees the microphone while [block] listens for an answer of its own. */
    suspend fun <T> paused(block: suspend () -> T): T {
        job?.cancelAndJoin()
        try {
            return block()
        } finally {
            start()
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    companion object {
        /** Transcripts of the voice arrive a little after it went quiet. */
        const val ECHO_TAIL_MS = 1_500L
        private const val RETRY_MS = 300L
        private const val MAX_FAILURES = 3
    }
}
