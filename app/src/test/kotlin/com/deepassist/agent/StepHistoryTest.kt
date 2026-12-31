package com.deepassist.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class StepHistoryTest {

    @Test
    fun stepsCarryTheirReasonAndWhetherTheScreenFollowed() {
        val h = StepHistory()
        h.because(1, "Ayarlar gerekli")
        h.because(2, "Bluetooth satırı burada")
        h.nothingChanged(2)
        assertEquals(
            listOf(
                "1. Uygulama aç \"Ayarlar\" → Ayarlar açıldı | amaç: Ayarlar gerekli",
                "2. Dokun [4] \"Bluetooth\" → dokunuldu (ekrandaki listede değişiklik görünmedi) | amaç: Bluetooth satırı burada",
                "Not: aşağı yönün sonu zaten görüldü.",
                "3. Bekledim."
            ),
            h.render(
                listOf(
                    "1. Uygulama aç \"Ayarlar\" → Ayarlar açıldı",
                    "2. Dokun [4] \"Bluetooth\" → dokunuldu",
                    "Not: aşağı yönün sonu zaten görüldü.",
                    "3. Bekledim."
                )
            )
        )
    }
}
