package com.deepassist.speech

import java.text.Normalizer

/**
 * Text preparation for EMA Lightning: written Turkish in, model-ready pieces out.
 *
 * A port of what EMA does in Python (normalizer-tr, its alphabet step and its chunker) cut down
 * to what the assistant's answers need: the model has no digits, so numbers, decimals, times,
 * percentages and money signs are written out; the rest is lowercased the Turkish way and mapped
 * onto the model's 49-symbol alphabet. Long text is cut into pieces of at most ten seconds at a
 * sentence end, else a clause mark, else a space; the first piece is kept shorter so the voice
 * starts sooner.
 *
 * Pure Kotlin (no Android, no lookaround regex: Android's ICU rejects some) so it is unit-tested
 * on the JVM.
 */
object EmaText {

    /** The model's alphabet, in its id order (0 is padding, 1 unknown). */
    val VOCAB: List<String> = listOf(
        "<pad>", "<unk>", " ", "!", "\"", "%", "&", "'", "(", ")", ",", "-", ".", "/", ":", ";", "?",
        "a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l", "m", "n", "o", "p", "q", "r", "s",
        "t", "u", "v", "w", "x", "y", "z", "ç", "ö", "ü", "ğ", "ı", "ş"
    )
    private val ID: Map<Char, Int> = VOCAB.withIndex().filter { it.value.length == 1 }
        .associate { it.value[0] to it.index }

    private const val TURKISH = "çğıöşüÇĞİÖŞÜ"
    private const val LETTERS_PER_SECOND = 18.0
    private const val MAX_LETTERS = 180 // ten seconds
    private const val FIRST_MAX_LETTERS = 90 // five: the first piece decides when the voice starts
    const val SENTENCE_PAUSE = 0.25f
    const val CLAUSE_PAUSE = 0.12f

    /** One pass of the model: letters, the word of each letter, that word's first letter, then silence. */
    class Piece(val text: String, val ids: LongArray, val cw: LongArray, val wstart: LongArray, val pause: Float)

    /** [opening]: the voice starts with this text, so its first piece is kept short. */
    fun pieces(written: String, opening: Boolean = true): List<Piece> =
        chunk(spoken(written), opening = opening).map { (text, pause) -> piece(text, pause) }

    // ---------------------------------------------------------------- reading aloud

    /** Written text to the model's alphabet: numbers and signs read out, Turkish lowercase, unknowns dropped. */
    fun spoken(written: String): String {
        var t = written
        for ((from, to) in TYPOGRAPHY) t = t.replace(from, to)
        t = readNumbers(t)
        t = t.replace("İ", "i").replace("I", "ı").lowercase(java.util.Locale.ROOT)
        val out = StringBuilder()
        for (ch in t) {
            val c = if (ch in TURKISH) ch.toString() else
                Normalizer.normalize(ch.toString(), Normalizer.Form.NFKD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            out.append(if (c.isNotEmpty() && c.all { it in ID }) c else " ")
        }
        return out.toString().replace(SPACES, " ").trim()
    }

    private val TYPOGRAPHY = listOf(
        "’" to "'", "‘" to "'", "ʼ" to "'", "´" to "'", "`" to "'", "“" to "\"", "”" to "\"", "„" to "\"",
        "«" to "\"", "»" to "\"", "–" to "-", "—" to "-", "−" to "-", "…" to "...", "\n" to " ", "\t" to " "
    )
    private val SPACES = Regex("\\s+")

    // A number: "1.250.000", "42,15", "3", with an optional sign or unit before/after
    private val NUMBER = Regex("(%\\s?)?(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,(\\d+))?(\\s?%)?")
    private val TIME = Regex("\\b([01]?\\d|2[0-3])[:.]([0-5]\\d)\\b")
    private val UNITS = listOf(
        Regex("(\\d)\\s?₺") to "$1 lira", Regex("(\\d)\\s?TL\\b") to "$1 lira", Regex("\\$\\s?(\\d)") to "$1 dolar ",
        Regex("(\\d)\\s?\\$") to "$1 dolar", Regex("€\\s?(\\d)") to "$1 avro ", Regex("(\\d)\\s?€") to "$1 avro",
        Regex("(\\d)\\s?°C?") to "$1 derece",
        unit("km", "kilometre"), unit("kg", "kilo"), unit("cm", "santim"), unit("mm", "milimetre"), unit("m", "metre"),
        unit("gr?", "gram"), unit("mg", "miligram"), unit("lt|L", "litre"), unit("ml|mL", "mililitre"),
        unit("GB", "gigabayt"), unit("MB", "megabayt"), unit("dk|DK|Dk", "dakika"), unit("sn", "saniye"), unit("sa", "saat")
    )

    /** [short] right after a number and not the start of a longer word. */
    private fun unit(short: String, word: String) = Regex("(\\d)\\s?(?:$short)([^\\p{L}\\d]|$)") to "$1 $word$2"

    // What listings and forms are full of: "3+1, 120 m², 2. kat, Akasya Sok."
    private val SIGNS = listOf(
        Regex("\\s?/\\s?(?:m²|m\\^2|m2\\b)") to " metrekare başına",
        Regex("\\bkm(?:²|\\^2|2\\b)") to " kilometrekare", Regex("\\bcm(?:²|\\^2|2\\b)") to " santimetrekare",
        Regex("(\\d)km(?:²|\\^2|2\\b)") to "$1 kilometrekare", Regex("(\\d)m(?:²|\\^2|2\\b)") to "$1 metrekare",
        Regex("(\\d)m(?:³|\\^3|3\\b)") to "$1 metreküp",
        Regex("\\bm(?:²|\\^2|2\\b)") to " metrekare", Regex("\\bm(?:³|\\^3|3\\b)") to " metreküp",
        // Half rooms: 2.5+1
        Regex("(\\d)[.,]5\\s?\\+\\s?(\\d)") to "$1 buçuk artı $2",
        Regex("(\\d)\\s?\\+\\s?(\\d)") to "$1 artı $2",
        Regex("(\\d)\\s?[x×]\\s?(\\d)") to "$1 çarpı $2",
        Regex("\\b(?:Mah|Mh)\\.") to "Mahallesi", Regex("\\b(?:Cad|Cd)\\.") to "Caddesi",
        Regex("\\b(?:Sok|Sk)\\.") to "Sokak", Regex("\\bApt\\.") to "Apartmanı"
    )

    /** "2. kat": a number that goes on in lower case is an ordinal, not the end of a sentence. */
    private val ORDINAL = Regex("(^|[^\\d.,])(\\d{1,4})\\.\\s([a-zçğıöşü])")
    private val ORDINALS = mapOf(
        "bir" to "birinci", "iki" to "ikinci", "üç" to "üçüncü", "dört" to "dördüncü", "beş" to "beşinci",
        "altı" to "altıncı", "yedi" to "yedinci", "sekiz" to "sekizinci", "dokuz" to "dokuzuncu", "on" to "onuncu",
        "yirmi" to "yirminci", "otuz" to "otuzuncu", "kırk" to "kırkıncı", "elli" to "ellinci", "altmış" to "altmışıncı",
        "yetmiş" to "yetmişinci", "seksen" to "sekseninci", "doksan" to "doksanıncı", "yüz" to "yüzüncü", "bin" to "bininci"
    )

    private fun ordinal(n: Long): String {
        val words = number(n).split(' ')
        return (words.dropLast(1) + (ORDINALS[words.last()] ?: words.last())).joinToString(" ")
    }

    private fun readNumbers(text: String): String {
        var t = text
        // Times first, so "14:30" is not read as two numbers and a colon
        t = TIME.replace(t) { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            if (min == 0) "${number(h.toLong())}" else "${number(h.toLong())} ${number(min.toLong())}"
        }
        for ((re, to) in SIGNS) t = re.replace(t, to)
        for ((re, to) in UNITS) t = re.replace(t, to)
        t = ORDINAL.replace(t) { m -> "${m.groupValues[1]}${ordinal(m.groupValues[2].toLong())} ${m.groupValues[3]}" }
        t = NUMBER.replace(t) { m ->
            val percent = m.groupValues[1].isNotEmpty() || m.groupValues[4].isNotEmpty()
            val whole = m.groupValues[2].replace(".", "").toLongOrNull()
                ?: return@replace m.value
            val frac = m.groupValues[3]
            val words = buildString {
                append(number(whole))
                if (frac.isNotEmpty()) {
                    append(" virgül ")
                    // Leading zeros are said one by one: 3,05 -> üç virgül sıfır beş
                    val zeros = frac.takeWhile { it == '0' }
                    zeros.forEach { _ -> append("sıfır ") }
                    val rest = frac.drop(zeros.length)
                    if (rest.isNotEmpty()) append(number(rest.toLong()))
                }
            }.trim()
            val spaceBefore = if (m.range.first > 0 && !t[m.range.first - 1].isWhitespace()) " " else ""
            spaceBefore + (if (percent) "yüzde $words" else words)
        }
        return t
    }

    private val ONES = listOf("", "bir", "iki", "üç", "dört", "beş", "altı", "yedi", "sekiz", "dokuz")
    private val TENS = listOf("", "on", "yirmi", "otuz", "kırk", "elli", "altmış", "yetmiş", "seksen", "doksan")
    private val SCALES = listOf("" to 1L, "bin" to 1_000L, "milyon" to 1_000_000L, "milyar" to 1_000_000_000L,
        "trilyon" to 1_000_000_000_000L)

    /** A whole number in Turkish words: 1250 -> "bin iki yüz elli". */
    fun number(n: Long): String {
        if (n == 0L) return "sıfır"
        if (n < 0) return "eksi " + number(-n)
        val parts = ArrayList<String>()
        var rest = n
        for (i in SCALES.indices.reversed()) {
            val (name, size) = SCALES[i]
            val group = (rest / size).toInt()
            rest %= size
            if (group == 0) continue
            // "bin", not "bir bin"; but "bir milyon"
            if (!(name == "bin" && group == 1)) parts += hundreds(group)
            if (name.isNotEmpty()) parts += name
        }
        return parts.filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun hundreds(n: Int): String {
        val h = n / 100
        val t = (n % 100) / 10
        val o = n % 10
        return listOf(
            if (h == 0) "" else if (h == 1) "yüz" else "${ONES[h]} yüz",
            TENS[t], ONES[o]
        ).filter { it.isNotEmpty() }.joinToString(" ")
    }

    // ---------------------------------------------------------------- language

    private val ENGLISH = setOf(
        "the", "and", "is", "are", "you", "to", "of", "what", "how", "this", "that", "it", "for", "with",
        "your", "can", "i", "we", "have", "be", "on", "in", "do", "not", "will", "there"
    )

    /** False for text that reads as English: EMA speaks only Turkish. */
    fun isTurkish(text: String): Boolean {
        if (text.any { it in TURKISH }) return true
        val words = text.lowercase(java.util.Locale.ROOT).split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val english = words.count { it in ENGLISH }
        return !(english >= 2 && english * 6 >= words.size)
    }

    // ---------------------------------------------------------------- chunking

    private val SENTENCE_END = Regex("[.!?]+[\"')]*\\s")
    private val CLAUSE_END = Regex("[,;:]\\s")
    private val LETTER = Regex("[a-zçğıöşü]")

    /** Spoken text to [(piece, seconds of silence after it)], each piece ending on a sentence end. */
    fun chunk(spoken: String, speed: Double = 1.0, opening: Boolean = true): List<Pair<String, Float>> {
        val out = ArrayList<Pair<String, Float>>()
        var rest = spoken.trim()
        while (rest.isNotEmpty()) {
            val max = if (opening && out.isEmpty()) FIRST_MAX_LETTERS else MAX_LETTERS
            val limit = minOf(max, (LETTERS_PER_SECOND * 10 * speed).toInt())
            var cut = rest.length
            var pause = 0f
            if (rest.length > limit) {
                cut = limit
                // The last good spot inside the limit: a sentence end, a clause mark, a space
                val window = rest.substring(0, minOf(rest.length, limit + 1))
                val sentence = SENTENCE_END.findAll(window).lastOrNull()
                val clause = CLAUSE_END.findAll(window).lastOrNull()
                val space = window.lastIndexOf(' ').takeIf { it > 0 }
                when {
                    sentence != null -> { cut = sentence.range.last; pause = SENTENCE_PAUSE }
                    clause != null -> { cut = clause.range.last; pause = CLAUSE_PAUSE }
                    space != null -> { cut = space; pause = CLAUSE_PAUSE }
                }
            }
            val piece = rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
            if (LETTER.containsMatchIn(piece)) out += finish(piece) to pause
        }
        if (out.isNotEmpty()) out[out.lastIndex] = out.last().first to 0f
        return out
    }

    /** Every piece ends the way the model was trained: on a sentence end. */
    private fun finish(piece: String): String {
        val core = piece.trimEnd('"', '\'', ')')
        if (core.lastOrNull() in setOf('.', '!', '?')) return piece
        return piece.trimEnd(',', ';', ':', '-', ' ') + "."
    }

    // ---------------------------------------------------------------- model input

    fun piece(text: String, pause: Float): Piece {
        val ids = LongArray(text.length) { (ID[text[it]] ?: 1).toLong() }
        val cw = LongArray(text.length)
        val wstart = LongArray(text.length)
        var word = -1
        var start = 0
        for (i in text.indices) {
            // A word starts at a non-space after a space (or at 0); its spaces belong to the word before
            if (text[i] != ' ' && (i == 0 || text[i - 1] == ' ')) {
                word++
                start = i
            }
            cw[i] = maxOf(word, 0).toLong()
            wstart[i] = if (word < 0) 0 else start.toLong()
        }
        return Piece(text, ids, cw, wstart, pause)
    }

    /**
     * The frame timeline (EMA's Engine.plan): frames per word from the letter durations, then each
     * frame's word and its position inside that word.
     */
    fun timeline(cw: LongArray, dur: FloatArray, speed: Float = 1f): Pair<LongArray, FloatArray> {
        val words = (cw.last() + 1).toInt()
        val sums = DoubleArray(words)
        for (i in cw.indices) sums[cw[i].toInt()] += (dur[i] / speed).toDouble()
        val counts = IntArray(words) { Math.rint(sums[it]).toInt().coerceIn(1, 250) }
        val frames = minOf(counts.sum(), 3000)
        val fw = LongArray(frames)
        val fp = FloatArray(frames)
        var f = 0
        loop@ for (w in 0 until words) for (k in 0 until counts[w]) {
            if (f == frames) break@loop
            fw[f] = w.toLong()
            fp[f] = (k.toDouble() / counts[w]).toFloat()
            f++
        }
        return fw to fp
    }
}
