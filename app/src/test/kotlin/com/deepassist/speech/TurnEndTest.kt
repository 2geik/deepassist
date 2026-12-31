package com.deepassist.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class TurnEndTest {

    private fun check(end: TurnEnd, vararg texts: String) = texts.forEach { assertEquals(it, end, TurnEnd.of(it)) }

    @Test
    fun wholeRequestsEndSoon() = check(
        TurnEnd.DONE,
        "Saat kaç?", "Murat oğlumu ara.", "Birinciyi aç.", "Evet.", "Hayır.", "Dur.", "Tamam.", "Teşekkürler.",
        "Sesi biraz kıs.", "Yarım saat sonra müziği kapat.", "Yarın hava nasıl olacak?", "Murat'a akşam yemeğe geliyorum diye mesaj yaz.",
        "Yarın sabah yedide beni uyandır.", "Müzik dinlemek istiyorum.", "Akşam geliyorum.", "Dur!"
    )

    @Test
    fun somethingIsStillToCome() = check(
        TurnEnd.OPEN,
        // No end mark: the recognizer itself heard no end
        "Yaralılar hastaneye nakledildikten sonra", "Murat'a mesaj yaz,", "Mesela",
        // A full stop too soon: the last word gives it away
        "Murat'a.", "Zeynep'i.", "Yarın Ankara'da.", "Saat 5'te.", "YouTube'dan.", "Akşam geliyorum ama.", "Bu yüzden diye.", "Daha güçlü bir rakip olmak için.",
        "Yetişkin oldukları döneme kadar olgunlaşırken.", "Yerin neresinde olduklarını sezerek, koklayarak.", "Eve gidince.",
        "Kutup ayısı hakkında.", "Diğer.", "Murat'a...", "Şimdi.", ""
    )

    @Test
    fun namesAndNounsWaitALittleLonger() = check(
        TurnEnd.UNSURE,
        "Annemi.", "Yarın akşam.", "Saati.", "Ayşe teyze.", "Zeytinyağı.", "Akşam yemeği."
    )

    @Test
    fun silencesGrowWithDoubt() {
        assertEquals(TurnEnd.entries.toList(), TurnEnd.entries.sortedBy { it.silenceMs })
    }
}
