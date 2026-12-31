package com.deepassist.speech

/**
 * How finished a request sounds, from its text: how long a silence ends it. People pause in the middle
 * of a sentence ("Murat'a … akşam geliyorum diye … mesaj yaz"), and ending there would cut them off;
 * after "saat kaç?" the same silence is only waiting.
 *
 * The recognizer's own punctuation tells most of it: it left out the end mark in none of 100 finished
 * Turkish recordings and in 58 of 130 pauses inside a sentence. Where it writes a full stop too soon
 * ("…için.", "Murat'a.") the last word gives it away: Turkish sentences end with the verb.
 *
 * Pure Kotlin (no Android, no lookaround regex) so it is unit-tested on the JVM.
 */
enum class TurnEnd(val silenceMs: Int) {
    /** A whole request: answer soon. */
    DONE(1_000),

    /** Could be either. */
    UNSURE(1_800),

    /** Something is still to come. */
    OPEN(2_500);

    companion object {
        fun of(text: String): TurnEnd {
            val t = text.trim()
            if (t.isEmpty() || t.endsWith("..") || t.endsWith("…")) return OPEN
            if (t.last() == '?' || t.last() == '!') return DONE
            if (t.last() != '.') return OPEN
            val raw = t.trimEnd('.').substringAfterLast(' ')
            val word = EchoFilter.words(raw).lastOrNull() ?: return UNSURE
            return when {
                word in COMPLETE -> DONE
                word in LEADING || raw.hasCaseSuffix() -> OPEN
                VERB_ENDS.any { word.length > it.length + 1 && word.endsWith(it) } -> DONE
                CLAUSE_ENDS.any { word.length > it.length + 1 && word.endsWith(it) } -> OPEN
                else -> UNSURE
            }
        }

        /** "Murat'a", "Zeynep'i", "YouTube'dan": a name in a case that a verb must follow. */
        private fun String.hasCaseSuffix(): Boolean {
            val at = indexOfFirst { it == '\'' || it == '’' }
            return at > 0 && EchoFilter.fold(substring(at + 1)) in CASE_SUFFIXES
        }

        private val CASE_SUFFIXES = setOf(
            "e", "a", "ye", "ya", "i", "u", "yi", "yu", "de", "da", "te", "ta", "den", "dan", "ten", "tan", "in", "un", "nin", "nun", "le", "la", "yle", "yla"
        )

        /** Words that end a request on their own: orders and short answers. */
        private val COMPLETE = setOf(
            "ara", "ac", "kapat", "yaz", "oku", "cal", "sor", "soyle", "goster", "gonder", "ayarla", "kur", "bul", "ver",
            "et", "yap", "kis", "artir", "azalt", "yukselt", "dusur", "anlat", "hatirlat", "uyandir", "ekle", "sil", "degistir",
            "dur", "durdur", "sus", "gec", "atla", "devam", "bak", "arastir", "cevapla", "yanitla", "baslat", "oynat", "indir",
            "evet", "hayir", "olur", "olmaz", "tamam", "yeter", "iptal", "bosver", "peki", "tesekkurler", "eyvallah", "gorusuruz",
            "var", "yok", "ne", "kac", "nerede", "kim", "nasil", "lutfen", "mi", "mu", "misin", "musun", "miyim", "muyum", "miyiz", "muyuz"
        )

        /** Words that something always follows. */
        private val LEADING = setOf(
            "ve", "veya", "ya", "ama", "fakat", "ancak", "cunku", "ki", "ile", "icin", "diye", "gibi", "kadar", "sonra", "once",
            "hem", "yani", "mesela", "ornegin", "eger", "belki", "daha", "en", "cok", "diger", "sey", "hani", "iste", "simdi", "hadi", "kendi", "bir", "bu",
            "su", "o", "de", "da", "acaba", "hakkinda", "dolayi", "gore", "olarak", "beni", "bana", "ona", "onu"
        )

        /** No past tense: "saati", "kendi" end like it. */
        private val VERB_ENDS = listOf(
            "yor", "yorum", "yorsun", "yoruz", "yorlar", "cek", "cak", "cegim", "cagim", "cegiz", "cagiz", "sin", "sun",
            "dir", "dur", "tir", "tur", "ederim", "isterim", "lazim", "elim", "alim"
        )

        /** Verb forms that lead into the main clause: "gelirken", "arayarak", "gidince", "yapıp". */
        private val CLAUSE_ENDS = listOf("ken", "arak", "erek", "ince", "unca", "inca", "unce", "dikten", "duktan", "meden", "madan")
    }
}
