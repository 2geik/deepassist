package com.deepassist.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TellingTest {

    @Test
    fun progressIsSaid() = listOf(
        "Siteyi açtım", "Tarihi seçiyorum", "İzmir'i seçiyorum", "Fiyatı ayarlıyorum", "Seferlere bakıyorum",
        "Bisikletleri buldum", "Ayarları açtım", "Mesajı yazıyorum"
    ).forEach { assertTrue(it, Telling().worthSaying(it)) }

    @Test
    fun howTheScreenIsBuiltIsNot() = listOf(
        "Arama kelimesi alanını açtım", "Filtre panelini açtım", "Uygula düğmesine basıyorum", "Listeyi kaydırıyorum",
        "Onay kutusunu işaretledim", "Adres çubuğuna yazıyorum", "Klavyeyi kapattım", "Menüye dokunuyorum", ""
    ).forEach { assertFalse(it, Telling().worthSaying(it)) }

    @Test
    fun nothingIsSaidTwice() {
        val telling = Telling()
        assertTrue(telling.worthSaying("Seferlere bakıyorum"))
        assertFalse(telling.worthSaying("Seferlere bakıyorum "))
    }
}
