package com.deepassist.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MemoryTest {

    @get:Rule val folder = TemporaryFolder()

    private fun entry(id: String, text: String, day: Int) = MemoryEntry(id, text, createdAt = day * 86_400_000L)

    private fun store(): Pair<MemoryStore, File> = File(folder.root, "memories.json").let { MemoryStore(it) to it }

    @Test
    fun oldEssentialsGoBeforeNewInterests() {
        val entries = listOf(entry("a", "[Aile ve yakınlar] Ali, oğlu.", 1), entry("n", "Kullanıcının adı: Ahmet", 1)) +
            (1..50).map { entry("i$it", "[İlgi alanı] Kullanıcı $it numaralı kamera modeliyle ilgileniyor.", 10 + it) }
        val lines = MemoryDigest.lines(entries, maxChars = 300).split('\n')
        assertTrue(lines.toString(), lines.take(2).containsAll(listOf("- [Aile ve yakınlar] Ali, oğlu.", "- Kullanıcının adı: Ahmet")))
        assertTrue("newest interest first: $lines", lines[2].contains(" 50 "))
    }

    @Test
    fun aMemoryIsLeftOutRatherThanCut() {
        val entries = listOf(entry("1", "[Tercih] " + "uzun ".repeat(30), 2), entry("2", "[Tercih] kısa", 1))
        assertEquals("- [Tercih] kısa", MemoryDigest.lines(entries, maxChars = 40))
        assertTrue(MemoryDigest.lines(entries, maxChars = 1_000).length <= 1_000)
    }

    @Test
    fun aFullMemoryDropsAnInterestNotTheName() {
        val (store, _) = store()
        store.add("Kullanıcının adı: Ahmet")
        repeat(205) { store.add("[İlgi alanı] konu $it") }
        val texts = store.list().map { it.text }
        assertEquals(200, texts.size)
        assertTrue("Kullanıcının adı: Ahmet" in texts)
        assertFalse("[İlgi alanı] konu 0" in texts)
    }

    @Test
    fun mergingKeepsTheRestAndACopy() {
        val (store, file) = store()
        store.add("[Aile ve yakınlar] Elif, eşi.")
        val ids = (1..4).map { store.add("[İlgi alanı] kamera modeli $it").id }.toSet()
        assertTrue(store.replace(ids, listOf("[İlgi alanı] Keçi ırklarını araştırıyor.")))
        assertEquals(
            listOf("[Aile ve yakınlar] Elif, eşi.", "[İlgi alanı] Keçi ırklarını araştırıyor."),
            MemoryStore(file).list().map { it.text }
        )
        assertEquals(5, MemoryStore(File(file.path + ".before-merge")).list().size)
    }

    @Test
    fun whatIsForgottenIsNotKeptInTheCopy() {
        val (store, file) = store()
        val ids = (1..3).map { store.add("[İlgi alanı] kamera $it").id }.toSet()
        store.replace(ids, listOf("[İlgi alanı] Kameralar."))
        assertEquals(1, store.removeMatching("kameralar"))
        assertFalse(File(file.path + ".before-merge").exists())
    }

    @Test
    fun onlyAProperMergeReplacesTheOldEntries() {
        fun reply(vararg items: String) = "Tabii: {\"interests\": [${items.joinToString { "\"$it\"" }}]}"
        assertEquals(
            listOf("[İlgi alanı] Müzik.", "[İlgi alanı] Koyun."),
            MemoryExtractor.mergedInterests(reply("[İlgi alanı] Müzik.", "[İlgi alanı] Koyun.", "[İlgi alanı] Müzik."), before = 20)
        )
        assertNull("no list", MemoryExtractor.mergedInterests("Bunu yapamam.", before = 20))
        assertNull("empty", MemoryExtractor.mergedInterests(reply(), before = 20))
        assertNull("other categories only", MemoryExtractor.mergedInterests(reply("[Kişisel] Adı Ahmet."), before = 20))
        assertNull("still too many", MemoryExtractor.mergedInterests(reply(*Array(16) { "[İlgi alanı] $it" }), before = 40))
    }
}
