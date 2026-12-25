package com.deepassist.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollingTest {

    @Test
    fun rightAndLeftStayHorizontalAndClearOfTheEdges() {
        val right = SwipeLine.within(0, 0, 1000, 2000, ScrollDirection.RIGHT)
        assertEquals(right.fromY, right.toY, 0f)
        assertTrue("finger moves left to show the page on the right", right.toX < right.fromX)
        assertTrue(right.toX > 100 && right.fromX < 900)

        val left = SwipeLine.within(0, 0, 1000, 2000, ScrollDirection.LEFT)
        assertTrue(left.toX > left.fromX)
    }

    @Test
    fun downMovesTheFingerUp() {
        val down = SwipeLine.within(0, 0, 1000, 2000, ScrollDirection.DOWN)
        assertEquals(down.fromX, down.toX, 0f)
        assertTrue(down.toY < down.fromY)
    }

    @Test
    fun swipeStaysInsideTheList() {
        val line = SwipeLine.within(100, 500, 900, 700, ScrollDirection.RIGHT)
        assertEquals(600f, line.fromY, 0f)
        assertTrue(line.toX > 100 && line.fromX < 900)
    }

    @Test
    fun directionNames() {
        assertEquals(ScrollDirection.RIGHT, ScrollDirection.from("right"))
        assertEquals(ScrollDirection.LEFT, ScrollDirection.from(" Left "))
        assertEquals(ScrollDirection.DOWN, ScrollDirection.from(""))
    }

    @Test
    fun drawerLoopIsStopped() {
        // The loop seen on 2026-12-26: scroll opens the drawer, home closes it, again and again
        val guard = LoopGuard()
        val verdicts = (1..4).flatMap {
            listOf(guard.check("home", "scroll:down"), guard.check("drawer", "home"))
        }
        assertEquals(LoopGuard.Verdict.OK, verdicts[3])
        assertEquals(LoopGuard.Verdict.REPEATED, verdicts[4])
        assertTrue(LoopGuard.Verdict.STUCK in verdicts)
    }

    @Test
    fun pagingThroughDifferentScreensIsFine() {
        val guard = LoopGuard()
        assertTrue((1..20).all { guard.check("page$it", "scroll:down") == LoopGuard.Verdict.OK })
    }
}
