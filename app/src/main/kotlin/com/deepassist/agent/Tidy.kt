package com.deepassist.agent

/**
 * Takes out what nobody wants to hear. Pages give their links a hidden text of their own, such as
 * "Mavi bisiklet #1234567890 Mavi bisiklet", and the agent read out the number.
 *
 * Pure Kotlin so it is unit-tested on the JVM.
 */
object Tidy {

    private val HASH_NUMBER = Regex("#\\s?\\d{4,}")
    private val NAMED_NUMBER =
        Regex("\\b(?:ilan|ürün|stok|referans|ref|portföy)\\s*(?:no|numarası|kodu|id)?\\s*[.:#-]?\\s*\\d{5,}", RegexOption.IGNORE_CASE)
    /** Longer than any price; phone numbers start with 0 or +. */
    private val LONG_NUMBER = Regex("(^|[\\s(,])[1-9]\\d{8,}\\??([\\s),.]|$)")
    private val SHOUTING = Regex("([!?.])[!?.]+")
    private val SPACES = Regex("\\s+")
    private const val HEAD = 14

    /** A label from a page: without its number, and once if it says everything twice. */
    fun label(raw: String): String {
        val text = raw.replace(HASH_NUMBER, " ").replace(SPACES, " ").trim()
        if (text.length < HEAD * 2) return text
        val again = text.indexOf(text.take(HEAD), HEAD)
        // The second time may be cut short, but must not say anything new
        return if (again > 0 && text.startsWith(text.substring(again).trim())) text.take(again).trim() else text
    }

    /** A line the agent wants read out; empty when only a number was in it. */
    fun spoken(line: String): String = line
        .replace(HASH_NUMBER, " ").replace(NAMED_NUMBER, " ").replace(LONG_NUMBER, "$1$2")
        .replace(SHOUTING, "$1").replace(Regex("\\s+([,.!?])"), "$1").replace(Regex(",(\\s*,)+"), ",")
        .replace(SPACES, " ").trim().trim(',', ' ')
        .takeIf { text -> text.any { it.isLetterOrDigit() } }.orEmpty()
}
