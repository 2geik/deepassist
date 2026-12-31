package com.deepassist.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmaTextTest {

    @Test
    fun numbersInWords() {
        assertEquals("sıfır", EmaText.number(0))
        assertEquals("on altı", EmaText.number(16))
        assertEquals("yüz", EmaText.number(100))
        assertEquals("iki yüz kırk üç", EmaText.number(243))
        assertEquals("bin", EmaText.number(1000))
        assertEquals("bin iki yüz elli", EmaText.number(1250))
        assertEquals("iki bin yirmi altı", EmaText.number(2026))
        assertEquals("bir milyon beş yüz bin", EmaText.number(1_500_000))
        assertEquals("eksi beş", EmaText.number(-5))
    }

    @Test
    fun writtenTextIsReadAloud() {
        assertEquals("saat on altı otuz dört.", EmaText.spoken("Saat 16:32 değil, 16:34."
            .replace("16:32 değil, ", "")))
        assertEquals("saat on beş kırk sekiz.", EmaText.spoken("Saat 15:48."))
        assertEquals("saat on beş kırk sekiz'de, dokuz beş'te ya da on yedi'de.", EmaText.spoken("Saat 15:48'de, 09:05'te ya da 17:00'de."))
        assertEquals("yüzde on beş indirim", EmaText.spoken("%15 indirim"))
        assertEquals("dolar kırk iki virgül on beş lira.", EmaText.spoken("Dolar 42,15 TL."))
        assertEquals("nüfus bir milyon iki yüz elli bin.", EmaText.spoken("Nüfus 1.250.000."))
        assertEquals("hava altı derece.", EmaText.spoken("Hava 6°C."))
        assertEquals("üç virgül sıfır beş", EmaText.spoken("3,05"))
        // The Turkish dotted/dotless i, accents and typography
        assertEquals("istanbul'da ışıklar kanaatkar \"yanıyor\" - evet...", EmaText.spoken("İSTANBUL’da IŞIKLAR kanaatkâr “yanıyor” – evet…"))
        // Symbols the model can't read become spaces, and spaces collapse
        assertEquals("a b", EmaText.spoken("a * # b"))
    }

    /** Read off a listings page on 31 December 2026, where "m²" and "+" went unsaid. */
    @Test
    fun listingsAreReadInWords() {
        for (area in listOf("60 m²", "60m²", "60 m^2", "60m2", "60 m2")) assertEquals("altmış metrekare", EmaText.spoken(area))
        assertEquals("brüt metrekare: yüz on", EmaText.spoken("Brüt m²: 110"))
        assertEquals("iki artı bir kiralık daire", EmaText.spoken("2+1 kiralık daire"))
        assertEquals("üç artı bir, iki buçuk artı bir", EmaText.spoken("3 + 1, 2.5+1"))
        assertEquals("iki artı bir, doksan metrekare, otuz iki bin beş yüz lira.", EmaText.spoken("2+1, 90 m², 32.500 TL."))
        assertEquals("beş yüz lira metrekare başına", EmaText.spoken("500 TL/m²"))
        assertEquals("üçüncü katta, yirmi birinci yüzyıl", EmaText.spoken("3. katta, 21. yüzyıl"))
        assertEquals("metroya iki yüz elli metre, yüz elli gram, beş dakika.", EmaText.spoken("Metroya 250 m, 150 gr, 5 dk."))
        assertEquals("akasya sokak gül apartmanı", EmaText.spoken("Akasya Sok. Gül Apt."))
        // What only looks like one of these
        assertEquals("üç mütevazı ev, iki gün, beş mavi", EmaText.spoken("3 mütevazı ev, 2 gün, 5 mavi"))
        assertEquals("evler üç. sonra dört.", EmaText.spoken("Evler 3. Sonra 4."))
    }

    @Test
    fun pieceMatchesEmasOwnInput() {
        // Reference values from ema_lightning's Engine.piece for the same text
        val p = EmaText.piece("saat on altı otuz dört.", 0f)
        assertArrayEquals(longArrayOf(35, 17, 17, 36, 2, 31, 30, 2, 17, 28, 36, 47, 2, 31, 36, 37, 42, 2, 20, 44, 34, 36, 12), p.ids)
        assertArrayEquals(longArrayOf(0, 0, 0, 0, 0, 1, 1, 1, 2, 2, 2, 2, 2, 3, 3, 3, 3, 3, 4, 4, 4, 4, 4), p.cw)
        assertArrayEquals(longArrayOf(0, 0, 0, 0, 0, 5, 5, 5, 8, 8, 8, 8, 8, 13, 13, 13, 13, 13, 18, 18, 18, 18, 18), p.wstart)
    }

    @Test
    fun spokenMatchesEmasFrontendForPlainText() {
        val written = "Venüs Güneş'e Dünya'dan daha yakındır, bu yüzden bir yılı iki yüz yirmi beş Dünya günü sürer."
        assertEquals(
            "venüs güneş'e dünya'dan daha yakındır, bu yüzden bir yılı iki yüz yirmi beş dünya günü sürer.",
            EmaText.spoken(written)
        )
    }

    @Test
    fun longTextIsCutAtSentencesWithAShortFirstPiece() {
        val text = "Zeytin ağacı dayanıklı bir bitkidir. Bakımda esas, budama ile birlikte dönemine uygun sulama ve gübrelemedir. " +
            "Çiçeklenme, meyve tutumu ve hasat dönemlerinde sulama artırılmalıdır. Toprak her zaman nemli olmalıdır. " +
            "Gübre kuru ve yanmış olmalı, dibi de havalandırılmalıdır."
        val pieces = EmaText.chunk(EmaText.spoken(text))
        assertTrue(pieces.size >= 3)
        assertTrue(pieces.first().first.length <= 90)
        assertEquals("zeytin ağacı dayanıklı bir bitkidir.", pieces.first().first)
        assertEquals(EmaText.SENTENCE_PAUSE, pieces.first().second)
        pieces.forEach { (p, _) ->
            assertTrue(p, p.length <= 181)
            assertTrue(p, p.last() in ".!?")
        }
        assertEquals(0f, pieces.last().second)
        // Nothing is lost or repeated
        assertEquals(EmaText.spoken(text).replace(" ", ""), pieces.joinToString("") { it.first }.replace(" ", ""))
    }

    @Test
    fun aPieceWithoutSentenceEndGetsOne() {
        assertEquals(listOf("tamam." to 0f), EmaText.chunk("tamam"))
        assertEquals(listOf("peki." to 0f), EmaText.chunk("peki,"))
    }

    @Test
    fun englishIsNotTurkish() {
        assertTrue(EmaText.isTurkish("Saat on altı otuz dört."))
        assertTrue(EmaText.isTurkish("Tamam, hemen bakıyorum"))
        assertTrue(EmaText.isTurkish("Merhaba Mehmet"))
        assertFalse(EmaText.isTurkish("The weather is nice today and you can go out."))
        assertFalse(EmaText.isTurkish("What is the capital of France?"))
    }

    @Test
    fun timelineGivesEachWordItsFrames() {
        // Two words: durations sum to 2.4 and 3.6 frames -> 2 and 4 frames
        val cw = longArrayOf(0, 0, 0, 1, 1, 1)
        val dur = floatArrayOf(0.8f, 0.8f, 0.8f, 1.2f, 1.2f, 1.2f)
        val (fw, fp) = EmaText.timeline(cw, dur)
        assertArrayEquals(longArrayOf(0, 0, 1, 1, 1, 1), fw)
        assertArrayEquals(floatArrayOf(0f, 0.5f, 0f, 0.25f, 0.5f, 0.75f), fp, 1e-6f)
    }
}
