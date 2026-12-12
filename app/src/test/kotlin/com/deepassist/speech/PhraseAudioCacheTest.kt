package com.deepassist.speech

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhraseAudioCacheTest {

    private fun tempDir(): File = Files.createTempDirectory("phrase-cache").toFile().also { it.deleteOnExit() }

    @Test
    fun storesAndReturnsAudio() {
        val cache = PhraseAudioCache(tempDir(), "v1")
        val pcm = byteArrayOf(1, 2, 3, 4)
        assertNull(cache.get("Bakıyorum..."))
        cache.put("Bakıyorum...", pcm)
        assertTrue(cache.has("Bakıyorum..."))
        assertArrayEquals(pcm, cache.get("Bakıyorum..."))
        // Surrounding spaces don't make a different phrase
        assertArrayEquals(pcm, cache.get("  Bakıyorum...  "))
    }

    @Test
    fun anotherVoiceDoesNotReuseTheAudio() {
        val dir = tempDir()
        PhraseAudioCache(dir, "marin|1.1").put("Hallediyorum...", byteArrayOf(9))
        assertFalse(PhraseAudioCache(dir, "marin|1.2").has("Hallediyorum..."))
    }

    @Test
    fun ignoresEmptyAndOversizedAudio() {
        val cache = PhraseAudioCache(tempDir(), "v1", maxBytes = 4)
        cache.put("a", ByteArray(0))
        cache.put("b", ByteArray(5))
        assertFalse(cache.has("a"))
        assertFalse(cache.has("b"))
    }

    @Test
    fun keepsOnlyTheNewestEntries() {
        val dir = tempDir()
        val cache = PhraseAudioCache(dir, "v1", maxEntries = 2)
        cache.put("bir", byteArrayOf(1))
        cache.fileFor("bir").setLastModified(1_000)
        cache.put("iki", byteArrayOf(2))
        cache.fileFor("iki").setLastModified(2_000)
        cache.put("üç", byteArrayOf(3))
        assertFalse(cache.has("bir"))
        assertTrue(cache.has("iki"))
        assertTrue(cache.has("üç"))
        assertEquals(2, dir.listFiles { f -> f.name.endsWith(".pcm") }!!.size)
    }
}
