package com.deepassist.data

/**
 * Which memories go into the system prompt. Who the user is, their family, preferences and
 * corrections always come first: they decide who "oğlum" is. Interests fill what is left.
 *
 * Until 26 December 2026 the newest 4000 characters were sent. After two months those were
 * nearly all sheep breeds and singers, and the user's own name was no longer among them.
 */
object MemoryDigest {

    /** Measured with Muse: 13,000 characters start the answer no later than none at all. */
    const val MAX_CHARS = 13_000

    /** One "- text" line per memory; a memory that doesn't fit is left out, never cut. */
    fun lines(entries: List<MemoryEntry>, maxChars: Int = MAX_CHARS): String {
        val (interests, essentials) = entries.sortedByDescending { it.changedAt }.partition { isInterest(it.text) }
        val out = StringBuilder()
        for (entry in essentials + interests) {
            val line = "- ${entry.text}"
            val needed = line.length + if (out.isEmpty()) 0 else 1
            if (out.length + needed > maxChars) continue
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
        }
        return out.toString()
    }

    fun isInterest(text: String): Boolean = text.trimStart().startsWith(INTEREST)

    const val INTEREST = "[İlgi alanı]"

    private val MemoryEntry.changedAt: Long get() = maxOf(createdAt, updatedAt)
}
