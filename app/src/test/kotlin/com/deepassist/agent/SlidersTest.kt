package com.deepassist.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlidersTest {

    @Test
    fun theTextSizeBarIsFoundAndPlainTextIsNot() {
        // HyperOS Settings on the user's phone, 2026-12-26: 470 x 53 on a 720 px wide screen
        fun bar(cls: String, label: String, width: Int, height: Int, inSettings: Boolean = true) =
            Sliders.looksLikeOne(cls, label, width, height, screenWidth = 720, inSettings = inSettings)
        assertTrue(bar("android.view.View", "%145, Yazı tipi boyutu", 470, 53))
        assertTrue(bar("android.view.View", "Yazı tipi ağırlığı", 470, 53))
        assertTrue(bar("android.view.View", "%40, Oynatma hızı", 470, 53, inSettings = false))
        assertFalse(bar("android.widget.TextView", "%145 Kalın", 636, 99))
        assertFalse(bar("android.view.View", "Son dakika haberleri", 470, 53, inSettings = false))
        assertFalse(bar("android.view.View", "%53", 60, 40))
    }

    @Test
    fun theFingerLandsOnTheDots() {
        // The bar spans 125..595; its 7 dots are drawn from x=151 to x=565, the knob at 427
        val oneStepSmaller = Sliders.drag(125, 1319, 595, 1372, from = 67, to = 50)
        assertEquals(427f, oneStepSmaller.fromX, 5f)
        assertEquals(358f, oneStepSmaller.toX, 5f)
        assertEquals(1345.5f, oneStepSmaller.fromY, 0f)
        assertEquals(oneStepSmaller.fromY, oneStepSmaller.toY, 0f)
        assertEquals(151f, Sliders.drag(125, 1319, 595, 1372, null, 0).toX, 5f)
        assertEquals(565f, Sliders.drag(125, 1319, 595, 1372, null, 100).toX, 5f)
    }

    @Test
    fun positionsAndValues() {
        assertEquals(50, Sliders.percentOf(5f, 0f, 10f))
        assertEquals(0, Sliders.percentOf(-3f, 0f, 10f))
        assertNull(Sliders.percentOf(1f, 0f, 0f))
        assertEquals(191.25f, Sliders.valueAt(75, 0f, 255f), 0.01f)
        assertEquals(10f, Sliders.valueAt(140, 0f, 10f), 0f)
    }

    @Test
    fun theUserIsAskedBeforeASecondStep() {
        val ask = Sliders.AskFirst()
        assertTrue(ask.mayMove("size"))
        ask.moved("size")
        assertTrue(ask.pending)
        assertFalse("not a second step on its own", ask.mayMove("size"))
        assertTrue("another bar is another matter", ask.mayMove("weight"))
        ask.asked()
        assertTrue("the user wants more", ask.mayMove("size"))
        assertFalse(ask.pending)
    }

    @Test
    fun barsThatDoSomethingAtTheEndAreNeverMoved() {
        assertNotNull(AgentSafety.blockedSlide("com.bank", "Ödemek için kaydır"))
        assertNotNull(AgentSafety.blockedSlide("com.bank", "Para gönder"))
        assertNotNull(AgentSafety.blockedSlide("com.app", "Slide to confirm"))
        assertNull(AgentSafety.blockedSlide("com.android.settings", "%145, Yazı tipi boyutu"))
        assertNull(AgentSafety.blockedSlide("com.android.settings", "Parlaklık"))
    }
}
