package com.deepassist.speech

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Text to be read out that may still be growing: the model writes on while the voice already
 * reads. Readers keep their own position, so a second voice can start over from the beginning
 * when the first one fails.
 */
class SpeechText {

    data class State(val text: String, val closed: Boolean)

    private val _state = MutableStateFlow(State("", false))
    val state: StateFlow<State> = _state

    fun add(sentence: String) {
        if (sentence.isBlank()) return
        _state.update { if (it.closed) it else it.copy(text = if (it.text.isEmpty()) sentence else it.text + " " + sentence) }
    }

    /** Nothing more comes. */
    fun close() = _state.update { it.copy(closed = true) }

    /** What came after the first [from] characters, waiting for more if needed; null at the end. */
    suspend fun next(from: Int): String? =
        state.first { it.text.length > from || it.closed }.text.drop(from).ifEmpty { null }

    /** Waits until there are [length] characters; false when the text ended shorter. */
    suspend fun reaches(length: Int): Boolean =
        state.first { it.text.length >= length || it.closed }.text.length >= length

    companion object {
        fun of(text: String) = SpeechText().apply { add(text); close() }
    }
}

/**
 * The model's answer as it arrives: [shown] is what the panel displays so far, [add] hands
 * out each stretch of whole sentences once, for the voice.
 *
 * Pure Kotlin (no Android, no lookaround regex) so it is unit-tested on the JVM.
 */
class WrittenAnswer {

    private val raw = StringBuilder()
    private var given = 0

    /** For the model's own history; a time left spelled out there would be copied later. */
    val written: String get() = ClockText.fix(raw.toString().trim())

    /** Adds what just arrived; returns the sentences it completed, null when none. */
    fun add(delta: String): String? {
        raw.append(delta)
        val end = lastBoundary()
        if (end < 0) return null
        return clean(raw.substring(given, end)).also { given = end }
    }

    /** Whatever was not handed out yet; the answer is complete. */
    fun rest(): String = clean(raw.substring(given)).also { given = raw.length }

    /** The text so far without markdown, half-arrived code blocks and links included. */
    fun shown(): String {
        var text = raw.toString()
        if (openFence(text)) text = text.substring(0, text.lastIndexOf(FENCE))
        return clean(text.replace(HALF_LINK, "$1"))
    }

    /** The furthest place after [given] where a sentence has surely ended, or -1. */
    private fun lastBoundary(): Int {
        var i = raw.length - 1
        while (i > given) {
            if (endsAt(i)) {
                val part = raw.substring(given, i)
                if (longEnough(clean(part)) && !openFence(part) && !HALF_LINK.containsMatchIn(part)) return i
            }
            i--
        }
        return -1
    }

    /** True when [i] is the whitespace after a sentence. */
    private fun endsAt(i: Int): Boolean {
        if (raw[i] == '\n') return true
        if (!raw[i].isWhitespace()) return false
        // The next word tells a sentence from an abbreviation or "15. yüzyıl": wait for it
        val next = (i + 1 until raw.length).firstOrNull { !raw[it].isWhitespace() } ?: return false
        if (raw[next].isLowerCase()) return false
        var e = i - 1
        while (e > given && raw[e] in CLOSERS) e--
        return when (raw[e]) {
            '!', '?', '…' -> true
            '.' -> {
                var s = e
                while (s > given && raw[s - 1].isLetterOrDigit()) s--
                val word = raw.substring(s, e)
                // "Dr. Ayşe", "M. Kemal", "1. Elma", "3. Selim" go on
                word.isEmpty() || word.length > 1 && !word.all { it.isDigit() } && EchoFilter.fold(word) !in ABBREVIATIONS
            }
            else -> false
        }
    }

    companion object {
        private const val FENCE = "```"
        private const val CLOSERS = "\"'”’»)*_"
        // EMA slurs a word on its own: "Evet." waits for the next sentence
        private const val MIN_WORDS = 2
        private const val MIN_LETTERS = 12

        private val ABBREVIATIONS = setOf(
            "dr", "prof", "doc", "av", "yrd", "ord", "op", "uzm", "muh", "alb", "gen", "org",
            "orn", "bkz", "no", "tel", "cad", "sok", "mah", "apt", "hz", "st", "sn", "yy"
        )
        private val CODE = Regex("```[\\s\\S]*?```")
        private val LINK = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
        private val HALF_LINK = Regex("\\[([^\\]\\n]*)(?:\\]|\\]\\([^)\\n]*)?$")
        private val MARKS = Regex("[*_~`#>]+")
        private val BLANKS = Regex("[ \\t]+")
        private val SPACES = Regex("\\s+")

        /** Written answer to plain words: no markdown, links by their name only, times as 15:49. */
        fun clean(text: String): String = text
            .replace(CODE, " ")
            .replace(LINK, "$1")
            .replace(MARKS, "")
            .replace(BLANKS, " ")
            .trim()
            .let(ClockText::fix)

        private fun openFence(text: String): Boolean = text.split(FENCE).size % 2 == 0

        private fun longEnough(text: String): Boolean =
            text.count { it.isLetterOrDigit() } >= MIN_LETTERS && text.split(SPACES).size >= MIN_WORDS
    }
}
