package com.deepassist.agent

/**
 * Which part of the content to bring into view: RIGHT shows the page on the
 * right, so the finger moves left — the same way DOWN moves the finger up.
 */
enum class ScrollDirection(val key: String, val spoken: String) {
    DOWN("down", "aşağı"),
    UP("up", "yukarı"),
    RIGHT("right", "sağa"),
    LEFT("left", "sola");

    val horizontal: Boolean get() = this == LEFT || this == RIGHT
    val forward: Boolean get() = this == DOWN || this == RIGHT

    companion object {
        fun from(key: String): ScrollDirection = entries.firstOrNull { it.key == key.trim().lowercase() } ?: DOWN
    }
}

/** A finger path in screen pixels. */
data class SwipeLine(val fromX: Float, val fromY: Float, val toX: Float, val toY: Float) {
    companion object {
        /**
         * A swipe through the middle of the given area. It stays clear of the area's
         * edges: at the screen edge the same movement is Android's back or home gesture.
         */
        fun within(left: Int, top: Int, right: Int, bottom: Int, direction: ScrollDirection): SwipeLine {
            val width = (right - left).toFloat()
            val height = (bottom - top).toFloat()
            return if (direction.horizontal) {
                val y = top + height / 2f
                val near = left + width * 0.18f
                val far = left + width * 0.82f
                if (direction.forward) SwipeLine(far, y, near, y) else SwipeLine(near, y, far, y)
            } else {
                val x = left + width / 2f
                val near = top + height * 0.30f
                val far = top + height * 0.72f
                if (direction.forward) SwipeLine(x, far, x, near) else SwipeLine(x, near, x, far)
            }
        }
    }
}

/** Tells a real scroll from a screen that merely changes by itself, like a playing preview. */
object ScrollCheck {

    /** A labelled thing on screen and its top left corner. */
    data class Placed(val label: String, val x: Int, val y: Int)

    private val clock = Regex("\\d+(:\\d{2})+|\\d+\\s*(saat|dakika|saniye|sa|dk|sn)\\b")

    /** Running times go; a player's clock ticks without anyone touching the phone. */
    fun withoutClock(label: String): String = clock.replace(label, "#")

    /**
     * True when things moved to another place or a good part of them was replaced.
     * Labels that occur twice ("Beğen" under every video) say nothing and are skipped.
     */
    fun moved(before: List<Placed>, after: List<Placed>, tolerance: Int = 12): Boolean {
        val old = unique(before)
        val new = unique(after)
        if (old.isEmpty()) return new.isNotEmpty()
        val common = old.keys.intersect(new.keys)
        val shifted = common.count { key ->
            val a = old.getValue(key)
            val b = new.getValue(key)
            kotlin.math.abs(a.x - b.x) > tolerance || kotlin.math.abs(a.y - b.y) > tolerance
        }
        if (shifted > 0 && shifted >= common.size * 0.2) return true
        val gone = old.keys - new.keys
        // The home screen's "Sayfa 1. Toplam sayfa: 3" changes only when the page does
        if (gone.any { it.contains("sayfa", ignoreCase = true) && it.any(Char::isDigit) }) return true
        return gone.size >= maxOf(2.0, old.size * 0.25)
    }

    private fun unique(items: List<Placed>): Map<String, Placed> =
        items.filter { it.label.isNotBlank() }
            .groupBy { withoutClock(it.label) }
            .filterValues { it.size == 1 }
            .mapValues { it.value.first() }
}

/**
 * Notices when the agent goes round in circles, e.g. opening the app drawer and
 * going home again: every screen differs from the one before, but the same
 * action keeps being tried on the same screen.
 */
class LoopGuard(private val maxTries: Int = 2, private val maxWarnings: Int = 2) {

    enum class Verdict { OK, REPEATED, STUCK }

    private val tries = mutableMapOf<String, Int>()
    private var warnings = 0

    fun check(screenSignature: String, action: String): Verdict {
        val key = "$screenSignature#$action"
        val count = (tries[key] ?: 0) + 1
        tries[key] = count
        if (count <= maxTries) return Verdict.OK
        return if (++warnings > maxWarnings) Verdict.STUCK else Verdict.REPEATED
    }
}
