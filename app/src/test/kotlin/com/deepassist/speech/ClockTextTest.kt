package com.deepassist.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockTextTest {

    @Test
    fun aTimeSpelledOutIsWrittenNormally() {
        assertEquals("Saat 15:49.", ClockText.fix("Saat bir beş dört dokuz."))
        assertEquals("Saat 15:49.", ClockText.fix("Saat on beş kırk dokuz."))
        assertEquals("Saat şu an 15:49, iyi günler.", ClockText.fix("Saat şu an on beş kırk dokuz, iyi günler."))
        assertEquals("Saat 09:15.", ClockText.fix("Saat dokuz bir beş."))
        assertEquals("Saat 09:15.", ClockText.fix("Saat dokuz on beş."))
        assertEquals("Saat 09:05.", ClockText.fix("Saat dokuz sıfır beş."))
        assertEquals("Saat 00:07.", ClockText.fix("Saat sıfır sıfır sıfır yedi."))
        assertEquals("Saat 20:30 civarı.", ClockText.fix("Saat yirmi otuz civarı."))
        assertEquals("Alarm kuruldu.\nSaat 07:30.", ClockText.fix("Alarm kuruldu.\nSaat yedi otuz."))
    }

    @Test
    fun everythingElseStays() {
        for (text in listOf(
            "Saat 15:49.", "Saat on beş.", "Saat beş.", "İki saat on beş dakika sürer.", "Üç saat kırk beş dakika.",
            "Saat on beş kırk dokuzda buluşuruz.", "Saat dokuz, on beş kişi geldi.", "Kod: bir beş dört dokuz.",
            "Saat altı yedi sekiz gibi.", "Saat dokuzu beş geçiyor.", "Hava on beş derece.", ""
        )) assertEquals(text, ClockText.fix(text))
    }

    @Test
    fun theVoiceSaysItRight() {
        assertEquals("saat on beş kırk dokuz.", EmaText.spoken(WrittenAnswer.clean("Saat bir beş dört dokuz.")))
    }
}
