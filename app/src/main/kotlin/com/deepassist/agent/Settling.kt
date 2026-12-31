package com.deepassist.agent

/**
 * Decides when a screen has settled after a step. Waiting for the app to fall silent took the
 * longest part of a step on web pages: their adverts never do. What counts is whether the
 * things on screen stay where they are, a rotating banner aside.
 *
 * Pure Kotlin so it is unit-tested on the JVM.
 */
class Settling(
    private val before: Look?,
    /** After a tap the old screen may stand for a while until the page answers. */
    private val expectChange: Boolean
) {

    /** One look at the screen: [things] is what is where, [signature] changes with any detail. */
    class Look(val things: Set<String>, val signature: String, val poor: Boolean)

    private var last: Look? = null

    /** [quietMs]: how long the app has reported nothing; [elapsed]: since the step. */
    fun settled(now: Look, quietMs: Long, elapsed: Long): Boolean {
        val same = last?.let { alike(it.things, now.things) } == true
        last = now
        val changed = before == null || now.signature != before.signature
        return when {
            elapsed >= MAX_MS -> true
            // Half-built: a page that has shown its frame only
            now.poor && changed && expectChange -> false
            expectChange && !changed -> quietMs >= NO_ANSWER_MS
            // A detail: a box that got its tick, or only the next advert while the page still loads
            expectChange && before != null && alike(before.things, now.things) && elapsed < DETAIL_MS -> false
            else -> quietMs >= QUIET_MS || same
        }
    }

    companion object {
        const val MAX_MS = 2_500L
        /** A tap that caused nothing at all for this long changed nothing that shows. */
        const val NO_ANSWER_MS = 1_000L
        const val QUIET_MS = 250L
        const val DETAIL_MS = 800L

        fun alike(a: Set<String>, b: Set<String>): Boolean {
            if (a.isEmpty() || b.isEmpty()) return a.isEmpty() && b.isEmpty()
            return a.count { it in b } >= maxOf(a.size, b.size) * 0.85
        }
    }
}
