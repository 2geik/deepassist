package com.deepassist.agent

import kotlin.math.roundToInt

/**
 * Setting bars (text size, brightness, volume, speed): telling them apart from plain
 * text and finding the spot on the bar. Positions are 0 (left, least) to 100 (right,
 * most). Pure, so it is unit-tested.
 */
object Sliders {

    /**
     * A home-made bar that Android describes as plain text, like the text size bar in
     * HyperOS Settings ("%145, Yazı tipi boyutu"): one wide, flat view with a percentage.
     * In a settings app the percentage may be missing ("Yazı tipi ağırlığı", right below it).
     */
    fun looksLikeOne(
        className: String, label: String, width: Int, height: Int, screenWidth: Int, inSettings: Boolean
    ): Boolean =
        !className.startsWith("android.widget.") && label.isNotBlank() &&
            (inSettings || label.contains('%') && label.any(Char::isDigit)) &&
            width >= screenWidth * 0.4 && height > 0 && width >= height * 4

    /**
     * One step, then the user decides: a second move of the same bar needs their word in
     * between. On 2026-12-26 the agent took the text size to the very end on its own.
     */
    class AskFirst {
        private var movedBar: String? = null

        /** True while a bar was moved and the user hasn't been asked about it yet. */
        val pending: Boolean get() = movedBar != null

        fun mayMove(bar: String): Boolean = movedBar != bar

        fun moved(bar: String) {
            movedBar = bar
        }

        fun asked() {
            movedBar = null
        }
    }

    /** Where [value] sits on a bar from [min] to [max], or null when the bar doesn't say. */
    fun percentOf(value: Float, min: Float, max: Float): Int? =
        if (max > min) ((value - min) / (max - min) * 100).roundToInt().coerceIn(0, 100) else null

    fun valueAt(percent: Int, min: Float, max: Float): Float = min + (max - min) * percent.coerceIn(0, 100) / 100f

    /**
     * The finger's way along the bar. The knob's centre stays half a bar height inside
     * both ends. Without [from] the finger just lands on the target.
     */
    fun drag(left: Int, top: Int, right: Int, bottom: Int, from: Int?, to: Int): SwipeLine {
        val y = (top + bottom) / 2f
        val inset = minOf((bottom - top) / 2f, (right - left) / 4f)
        fun x(percent: Int) = left + inset + (right - left - 2 * inset) * percent.coerceIn(0, 100) / 100f
        return SwipeLine(x(from ?: to), y, x(to), y)
    }
}
