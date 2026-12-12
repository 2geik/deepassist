package com.deepassist.speech

import java.io.File
import java.security.MessageDigest

/**
 * Keeps the audio of fixed phrases ("Mesajlara bakıyorum...", "Seni anlayamadım...")
 * on the phone, so the realtime voice produces each one once and later plays it
 * for free, with no network wait. The key includes [voiceKey] (model, voice, speed),
 * so changing the voice makes the old files unused; the oldest are removed past
 * [maxEntries].
 */
class PhraseAudioCache(
    private val dir: File,
    private val voiceKey: String,
    private val maxEntries: Int = 64,
    private val maxBytes: Int = 1_500_000
) {

    fun get(text: String): ByteArray? {
        val f = fileFor(text)
        if (!f.isFile || f.length() == 0L) return null
        return runCatching {
            f.setLastModified(System.currentTimeMillis()) // recently used: kept longest
            f.readBytes()
        }.getOrNull()
    }

    fun has(text: String): Boolean = fileFor(text).let { it.isFile && it.length() > 0L }

    fun put(text: String, pcm: ByteArray) {
        if (pcm.isEmpty() || pcm.size > maxBytes) return
        runCatching {
            dir.mkdirs()
            val f = fileFor(text)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeBytes(pcm)
            if (!tmp.renameTo(f)) tmp.delete()
            trim()
        }
    }

    private fun trim() {
        val files = dir.listFiles { f -> f.name.endsWith(EXT) } ?: return
        if (files.size <= maxEntries) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxEntries)
            .forEach { it.delete() }
    }

    internal fun fileFor(text: String): File = File(dir, key(text) + EXT)

    private fun key(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$voiceKey\n${text.trim()}".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private companion object {
        const val EXT = ".pcm"
    }
}
