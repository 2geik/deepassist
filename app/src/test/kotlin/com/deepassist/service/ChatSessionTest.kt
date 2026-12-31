package com.deepassist.service

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ChatSessionTest {

    private fun texts() = ChatSession.snapshot().map { it.text }

    @Before
    fun start() {
        ChatSession.newSession("Dinliyorum...")
        ChatSession.addUser("soru")
        ChatSession.addStatus("Düşünüyorum...")
    }

    @Test
    fun theAnswerGrowsInOneBubble() {
        ChatSession.updateAssistant("Bir")
        ChatSession.updateAssistant("Bir iki")
        ChatSession.finishAssistant()
        assertEquals(listOf("soru", "Bir iki"), texts())
        ChatSession.updateAssistant("Yeni")
        assertEquals(listOf("soru", "Bir iki", "Yeni"), texts())
    }

    @Test
    fun aLateUpdateStaysAboveTheUserTalkingOverIt() {
        ChatSession.updateAssistant("Bir")
        ChatSession.updatePartial("dur")
        ChatSession.updateAssistant("Bir iki")
        assertEquals(listOf("soru", "Bir iki", "dur"), texts())
    }

    @Test
    fun wordsBeforeAToolCallGoAwayButEarlierAnswersStay() {
        ChatSession.addAssistant("Bakıyorum")
        ChatSession.updateAssistant("Bakıyorum")
        ChatSession.dropAssistant()
        assertEquals(listOf("soru", "Bakıyorum"), texts())
    }
}
