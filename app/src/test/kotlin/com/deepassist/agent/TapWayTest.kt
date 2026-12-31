package com.deepassist.agent

import com.deepassist.agent.TapWay.Box
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapWayTest {

    @Test
    fun aPageGetsTheFingerAndAnAppTheClick() {
        assertTrue(TapWay().finger("s", "Filtrele", web = true, covered = false))
        assertFalse(TapWay().finger("s", "Ekran", web = false, covered = false))
    }

    @Test
    fun whatChangedNothingIsTriedTheOtherWay() {
        val way = TapWay()
        assertTrue(way.finger("s", "Filtrele", web = true, covered = false))
        assertFalse(way.finger("s", "Filtrele", web = true, covered = false))
        // Another button, or the same one on a changed screen, starts over
        assertTrue(way.finger("s", "Sırala", web = true, covered = false))
        assertTrue(way.finger("s2", "Filtrele", web = true, covered = false))
        assertFalse(way.finger("s", "Ekran", web = false, covered = false))
        assertTrue(way.finger("s", "Ekran", web = false, covered = false))
    }

    @Test
    fun theFingerDoesNotPressTheBannerOverAButton() {
        val button = Box(0, 1400, 720, 1500)
        val banner = Box(0, 1430, 720, 1600)
        assertTrue(TapWay.covered(button, listOf(banner)))
        assertFalse(TapWay().finger("s", "Ara", web = true, covered = true))
        // Its row, its own label, and what lies elsewhere
        assertFalse(TapWay.covered(button, listOf(Box(0, 1300, 720, 1600), Box(200, 1420, 500, 1480), Box(0, 0, 720, 200))))
    }
}
