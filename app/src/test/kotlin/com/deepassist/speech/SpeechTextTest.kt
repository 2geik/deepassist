package com.deepassist.speech

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {

    /** Feeds [text] in pieces of [size] letters; what the voice gets, in order. */
    private fun spoken(text: String, size: Int = 1): List<String> {
        val answer = WrittenAnswer()
        val out = text.chunked(size).mapNotNull { answer.add(it) }.toMutableList()
        answer.rest().takeIf { it.isNotEmpty() }?.let { out += it }
        return out
    }

    @Test
    fun sentencesComeOutOneByOne() {
        val text = "Bugün hava güneşli olacak. Sıcaklık 24,5 derece. Akşam serinler mi? Evet, biraz."
        assertEquals(
            listOf("Bugün hava güneşli olacak.", "Sıcaklık 24,5 derece.", "Akşam serinler mi?", "Evet, biraz."),
            spoken(text)
        )
    }

    @Test
    fun nothingIsLostOrSaidTwiceHoweverItArrives() {
        val text = "**Barış Manço** 1943'te doğdu. Dr. Ayşe [bu sayfada](https://a.b/c) anlatıyor.\n" +
            "1. Gülpembe\n2. Dağlar Dağlar\n\nHangisini açayım? Söyle yeter!"
        val whole = WrittenAnswer.clean(text).split(Regex("\\s+"))
        for (size in 1..40) {
            assertEquals("size $size", whole, spoken(text, size).joinToString(" ").split(Regex("\\s+")))
        }
    }

    @Test
    fun abbreviationsOrdinalsAndInitialsDoNotEndASentence() {
        assertEquals(
            listOf("Prof. Dr. Ayşe Hanım 15. yüzyılı ve 3. Selim'i anlattı.", "Sonra M. Kemal geldi."),
            spoken("Prof. Dr. Ayşe Hanım 15. yüzyılı ve 3. Selim'i anlattı. Sonra M. Kemal geldi.")
        )
    }

    @Test
    fun aSingleWordWaitsForTheNextSentence() {
        assertEquals(listOf("Evet. Yarın yağmur var.", "Şemsiyeni al."), spoken("Evet. Yarın yağmur var. Şemsiyeni al."))
    }

    @Test
    fun aFinishedSentenceWaitsUntilTheNextWordStarts() {
        val answer = WrittenAnswer()
        assertNull(answer.add("Hemen bakıyorum sana."))
        assertNull(answer.add(" "))
        assertEquals("Hemen bakıyorum sana.", answer.add("Bir"))
    }

    @Test
    fun thePanelNeverShowsHalfMarkdown() {
        val answer = WrittenAnswer()
        answer.add("Bak: **kalın** ve [site](https://ornek")
        assertEquals("Bak: kalın ve site", answer.shown())
        answer.add(".com) burada. ```kod parça")
        assertEquals("Bak: kalın ve site burada.", answer.shown())
    }

    @Test
    fun aReaderWaitsForMoreAndEndsWhenClosed() = runBlocking {
        val speech = SpeechText()
        val first = async { speech.next(0) }
        yield()
        assertFalse(first.isCompleted)
        speech.add("Bir cümle.")
        assertEquals("Bir cümle.", first.await())
        speech.add("İki.")
        speech.add("Üç.")
        // All that arrived meanwhile comes together; another voice can start over
        assertEquals(" İki. Üç.", speech.next(10))
        assertEquals("Bir cümle. İki. Üç.", speech.next(0))
        assertTrue(speech.reaches(15))
        speech.close()
        assertFalse(speech.reaches(500))
        assertNull(speech.next(speech.state.value.text.length))
    }
}
