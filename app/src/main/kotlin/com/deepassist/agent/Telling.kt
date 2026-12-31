package com.deepassist.agent

/**
 * Which of the agent's progress lines are worth saying aloud. Someone who can't see the screen
 * wants to know how far the job is ("Tarihi seçiyorum"), never how the screen is built
 * ("Arama kelimesi alanını açtım"). The model is told so too; this catches what slips through.
 *
 * Pure Kotlin so it is unit-tested on the JVM.
 */
class Telling {

    private val said = HashSet<String>()

    fun worthSaying(line: String): Boolean {
        val text = line.trim().lowercase(TURKISH)
        if (text.isEmpty() || SCREEN_PARTS.containsMatchIn(text)) return false
        return said.add(text)
    }

    private companion object {
        val TURKISH = java.util.Locale("tr", "TR")

        /** Words for parts of a screen, with any Turkish ending. */
        val SCREEN_PARTS = Regex(
            "(?<!\\p{L})(alan[ıi]|panel|düğme|buton|menü|sekme|kutu(su|cu|yu|ya|da|lar|nun|$|\\s)|öğe|simge|ikon|pencere|klavye|" +
                "adres çubu|çubu[kğ]|url|link|bağlantıy|kaydır|dokun|tıkl|ekran görüntü|numaral[ıi] |arama kelimesi|filtre (ekran|sayfa|liste))"
        )
    }
}
