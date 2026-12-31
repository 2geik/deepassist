package com.deepassist.agent

import com.deepassist.agent.Settling.Look
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettlingTest {

    private fun look(from: Int, ad: String = "a", poor: Boolean = false) =
        Look((from until from + 10).map { "ilan $it" }.toSet() + "reklam $ad", "$from$ad", poor)

    @Test
    fun aRotatingAdvertDoesNotHoldUpAScroll() {
        val s = Settling(look(0), expectChange = false)
        assertFalse(s.settled(look(5, "a"), quietMs = 0, elapsed = 150))
        assertTrue(s.settled(look(5, "b"), quietMs = 0, elapsed = 350))
    }

    @Test
    fun aScreenStillMovingIsWaitedFor() {
        val s = Settling(look(0), expectChange = false)
        assertFalse(s.settled(look(3), 0, 150))
        assertFalse(s.settled(look(7), 0, 350))
        assertTrue(s.settled(look(7), 0, 550))
    }

    @Test
    fun aTapWaitsForThePageToAnswer() {
        val s = Settling(look(0), expectChange = true)
        assertFalse(s.settled(look(0), quietMs = 300, elapsed = 300))
        assertFalse(s.settled(look(0), quietMs = 700, elapsed = 700))
        assertFalse("half-built", s.settled(look(20, poor = true), 0, 900))
        assertFalse(s.settled(look(30), 0, 1_100))
        assertTrue(s.settled(look(30), 0, 1_300))
    }

    @Test
    fun aTapThatDidNothingEnds() {
        assertTrue(Settling(look(0), expectChange = true).settled(look(0), quietMs = 1_000, elapsed = 1_000))
        assertTrue(Settling(look(0), expectChange = true).settled(look(0), quietMs = 0, elapsed = 2_500))
    }
}
