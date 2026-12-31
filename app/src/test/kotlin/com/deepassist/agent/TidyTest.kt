package com.deepassist.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class TidyTest {

    @Test
    fun aListingIsNamedOnceAndWithoutItsNumber() {
        assertEquals("AZ KULLANILMIŞ 28 JANT BİSİKLET", Tidy.label("AZ KULLANILMIŞ 28 JANT BİSİKLET #1234567890 AZ KULLANILMIŞ 28 JANT BİSİKLET"))
        assertEquals("Çocuk Bisikleti - Yan Tekerlekli, 16 jant", Tidy.label("Çocuk Bisikleti - Yan Tekerlekli, 16 jant #1234567891 Çocuk Bisikleti - Ya"))
    }

    @Test
    fun otherLabelsStay() {
        for (s in listOf("Teslimat Bilgileri Ev", "Bisikletler ve aksesuarlar 9 ürün", "Beden Orta", "",
            "Şehir bisikleti kırmızı, şehir bisikleti mavi", "Şehir bisikleti ucuz Şehir bisikleti pahalı")) assertEquals(s, Tidy.label(s))
    }

    @Test
    fun numbersNobodyAskedForAreNotReadOut() {
        assertEquals("Mavi bisiklet, 4.500 TL", Tidy.spoken("Mavi bisiklet, #1234567890, 4.500 TL"))
        assertEquals("Mavi bisiklet, 4.500 TL", Tidy.spoken("Mavi bisiklet, İlan No: 1234567890, 4.500 TL"))
        assertEquals("Mavi bisiklet, 4.500 TL", Tidy.spoken("Mavi bisiklet, 1234567890, 4.500 TL"))
        assertEquals("FIRSAT! Yeni bisiklet", Tidy.spoken("FIRSAT!!! Yeni bisiklet"))
        assertEquals("", Tidy.spoken("#1234567890"))
        // Prices, sizes and phone numbers are wanted
        assertEquals("1.250.000 TL, 60 m², 2+1, 05321234567", Tidy.spoken("1.250.000 TL, 60 m², 2+1, 05321234567"))
    }
}
