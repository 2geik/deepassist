package com.deepassist.agent

/**
 * The earlier steps as the model reads them: what was done, why, and whether the screen
 * followed. The model sees only the current screen, so without the reason it can't tell a
 * step that is finished from one still to do. Pure, so it is unit-tested.
 */
class StepHistory {

    private val reasons = mutableMapOf<Int, String>()
    private val silent = mutableSetOf<Int>()

    fun because(step: Int, thought: String) {
        if (thought.isNotBlank()) reasons[step] = thought.trim().take(MAX_REASON)
    }

    /** The list on screen looks the same after [step]; it may still have worked (a heart, a pause button). */
    fun nothingChanged(step: Int) {
        silent += step
    }

    /** [lines] start with their step number ("7. Dokun ..."); notes without one stay as they are. */
    fun render(lines: List<String>): List<String> {
        val explained = mutableSetOf<Int>()
        return lines.map { line ->
            val step = line.substringBefore(". ", "").toIntOrNull() ?: return@map line
            buildString {
                append(line)
                if (step in silent) append(" (ekrandaki listede değişiklik görünmedi)")
                if (explained.add(step)) reasons[step]?.let { append(" | amaç: ").append(it) }
            }
        }
    }

    private companion object {
        const val MAX_REASON = 110
    }
}
