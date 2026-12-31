package com.deepassist.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepCaptionTest {

    @Test
    fun aRowIsCalledByItsNameOnly() {
        assertEquals("“Ekran” öğesine dokunuyorum", StepCaption.of("tap", "Ekran – Parlaklık, yazı boyutu – Açık"))
    }

    @Test
    fun aLongLabelIsCutShort() {
        val caption = StepCaption.of("tap", "Sabah kahvaltısı için on dakikada hazırlanan pratik tarifler").orEmpty()
        assertTrue(caption, caption.contains("…") && caption.length < 60)
    }

    @Test
    fun theDirectionIsTold() {
        assertEquals("Aşağı kaydırıyorum", StepCaption.of("scroll", direction = ScrollDirection.DOWN))
        assertEquals("Sola kaydırıyorum", StepCaption.of("scroll", direction = ScrollDirection.LEFT))
    }

    @Test
    fun namelessThingsStillGetASentence() {
        assertEquals("Dokunuyorum", StepCaption.of("tap", ""))
        assertEquals("YouTube uygulamasını açıyorum", StepCaption.of("open_app", "YouTube"))
    }

    @Test
    fun askingAndFinishingLeaveTheCaptionAlone() {
        assertNull(StepCaption.of("ask_user"))
        assertNull(StepCaption.of("done"))
    }
}
