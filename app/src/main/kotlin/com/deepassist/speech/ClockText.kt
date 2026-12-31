package com.deepassist.speech

/**
 * Writes a time of day the normal way. Asked to write "15:49", the language model now and then spells it
 * out, sometimes digit by digit: "Saat bir beş dört dokuz." The answer should show 15:49, and [EmaText]
 * then reads that as "on beş kırk dokuz".
 *
 * Only right after the word "saat", and only when hour and minute are both there; "iki saat on beş
 * dakika" and "saat on beş" stay as they are.
 *
 * Pure Kotlin so it is unit-tested on the JVM.
 */
object ClockText {

    private val ONES = listOf("sifir", "bir", "iki", "uc", "dort", "bes", "alti", "yedi", "sekiz", "dokuz")
        .withIndex().associate { it.value to it.index }
    private val TENS = mapOf("on" to 10, "yirmi" to 20, "otuz" to 30, "kirk" to 40, "elli" to 50)
    private val FILLERS = setOf("su", "an", "anda", "simdi", "tam")
    private val UNITS = setOf("dakika", "saniye", "derece", "lira")

    fun fix(text: String): String {
        if (!text.contains("saat", ignoreCase = true)) return text
        val words = text.split(' ').toMutableList()
        var i = 0
        while (i < words.size) {
            if (EchoFilter.fold(words[i]).substringAfterLast('\n') in setOf("saat", "saati")) {
                var from = i + 1
                while (from < words.size && EchoFilter.fold(words[from]) in FILLERS) from++
                time(words, from)?.let { (time, count) ->
                    words[from + count - 1] = time + words[from + count - 1].dropWhile { it.isLetter() }
                    repeat(count - 1) { words.removeAt(from) }
                }
            }
            i++
        }
        return words.joinToString(" ")
    }

    /** The time spelled out from word [from] and how many words it takes, or null. */
    private fun time(words: List<String>, from: Int): Pair<String, Int>? {
        // Number words in a row; one with a comma or full stop after it is the last
        val run = ArrayList<String>()
        for (i in from until minOf(words.size, from + 5)) {
            val word = EchoFilter.fold(words[i].takeWhile { it.isLetter() })
            if (word !in ONES && word !in TENS) {
                // "dokuzda", "kırkta": the number goes on with a suffix
                if ((ONES.keys + TENS.keys).any { it.length > 2 && word.startsWith(it) } || word in UNITS) return null
                break
            }
            run += word
            if (words[i].any { !it.isLetter() }) break
        }
        val digits = run.mapNotNull { ONES[it] }
        val (hour, minute) = if (digits.size == run.size) {
            when (run.size) {
                4 -> digits[0] * 10 + digits[1] to digits[2] * 10 + digits[3]
                3 -> digits[0] to digits[1] * 10 + digits[2]
                else -> return null
            }
        } else {
            spelled(run) ?: return null
        }
        if (hour > 23 || minute > 59) return null
        return "%02d:%02d".format(java.util.Locale.ROOT, hour, minute) to run.size
    }

    /** "on beş kırk dokuz" → 15, 49. The hour takes the first ten and one it can. */
    private fun spelled(run: List<String>): Pair<Int, Int>? {
        var at = 0
        fun number(): Int? {
            val ten = TENS[run.getOrNull(at)]?.also { at++ }
            val one = ONES[run.getOrNull(at)]?.takeIf { ten == null || it > 0 }?.also { at++ }
            return if (ten == null && one == null) null else (ten ?: 0) + (one ?: 0)
        }
        val hour = number() ?: return null
        // A minute below ten is said with its zero: "dokuz sıfır beş"
        if (run.getOrNull(at) == "sifir" && at + 1 < run.size) at++ else if (run.getOrNull(at) !in TENS) return null
        val minute = number() ?: return null
        return if (at == run.size) hour to minute else null
    }
}
