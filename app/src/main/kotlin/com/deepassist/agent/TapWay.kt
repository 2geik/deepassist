package com.deepassist.agent

/**
 * How to press something: with the accessibility click, or with a finger.
 *
 * The click hits the right view even when something lies over it, so apps get it first. Web
 * pages get the finger: a browser reports every click as done, but a button that waits for a
 * touch never hears of it (seen on 31 December 2026: a category and a filter button were pressed
 * twice each and nothing opened). Whichever way changed nothing, the next try is the other one.
 *
 * Pure Kotlin so it is unit-tested on the JVM.
 */
class TapWay {

    class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val x get() = (left + right) / 2
        val y get() = (top + bottom) / 2
        fun has(px: Int, py: Int) = px in left until right && py in top until bottom
        fun holds(other: Box) =
            left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom
    }

    private val tries = HashMap<String, Int>()

    /** True for the finger. [screen] and [target] say whether this is the same press on an unchanged screen. */
    fun finger(screen: String, target: String, web: Boolean, covered: Boolean): Boolean {
        val before = tries.merge("$screen|$target", 1, Int::plus)!! - 1
        val fingerFirst = web && !covered
        return if (before % 2 == 0) fingerFirst else !fingerFirst
    }

    companion object {
        /**
         * Whether one of [later], what can be pressed and comes after [target] in the page, lies over its
         * middle, such as a banner stuck to the bottom. What is inside the target or around it doesn't
         * count, and neither does what comes before it: a filter sheet lists after the page it covers.
         */
        fun covered(target: Box, later: List<Box>): Boolean = later.any {
            it.has(target.x, target.y) && !it.holds(target) && !target.holds(it)
        }
    }
}
