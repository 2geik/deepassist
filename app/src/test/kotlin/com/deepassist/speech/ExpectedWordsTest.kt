package com.deepassist.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpectedWordsTest {

    @Test
    fun namesOfThePeopleCalledMostComeFirst() {
        val words = ExpectedWords.pick(listOf("Ayşe Teyze", "Sevinç Kaya", "Ömer", "Sevinç Kaya", "Ömer", "Ömer", "Dr. Bülent (Göz)"))
        assertEquals(listOf("Ömer", "Sevinç", "Kaya", "Ayşe", "Teyze", "Bülent", "Göz"), words.dropWhile { it != "Ömer" })
        assertEquals("WhatsApp", words.first())
    }

    @Test
    fun numbersAreLeftOutAndTheListStaysShort() {
        assertTrue("0532" !in ExpectedWords.pick(listOf("Usta 0532")))
        val many = ('a'..'z').flatMap { a -> ('a'..'z').map { b -> "Kişi$a$b" } }
        assertEquals(64, ExpectedWords.pick(many).size)
    }
}
