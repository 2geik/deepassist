package com.deepassist.llm

import com.deepassist.data.Message
import com.deepassist.data.ToolCall
import com.deepassist.data.ToolFunction
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Properties
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The settings' own check against the real services, with the keys in .env. Runs only with LIVE_LLM=1. */
class LiveProviderTest {

    private val red = ByteArrayOutputStream().also {
        val image = BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply { color = Color.RED; fillRect(0, 0, 256, 256) }
        ImageIO.write(image, "jpg", it)
    }.toByteArray()

    private fun key(name: String): String {
        assumeTrue(System.getenv("LIVE_LLM") == "1")
        val env = Properties().apply { File("../.env").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
        return env.getProperty(name, "").trim().also { assumeTrue(it.isNotEmpty()) }
    }

    private fun works(preset: LlmPreset, keyName: String) = runBlocking {
        val key = key(keyName)
        val result = LlmSetup.test(preset.build(""), key, red)
        println("${preset.id}: $result")
        assertTrue(result.message, result.ok)
        assertTrue(preset.defaultModel in LlmSetup.models(preset.build(""), key).getOrThrow())
    }

    @Test fun meta() = works(LlmPreset.META, "META_API_KEY")

    @Test fun deepseek() = works(LlmPreset.DEEPSEEK, "DEEPSEEK_API_KEY")

    /** A refused key on the main model: the backup answers, also halfway through a turn the main one started. */
    @Test
    fun theBackupTakesOver() = runBlocking {
        val key = key("DEEPSEEK_API_KEY")
        val client = LlmClient(
            primary = ChatApiClient(LlmPreset.OPENROUTER.build("")) { "gecersiz-deneme-anahtari" }, primaryKey = { "x" },
            fallback = ChatApiClient(LlmPreset.DEEPSEEK.build("")) { key }, fallbackKey = { key }, clock = { 0L }
        )
        val turn = listOf(
            Message(role = "user", content = "Pilim yüzde kaç?"),
            Message(role = "assistant", tool_calls = listOf(ToolCall("a1", "function", ToolFunction("get_battery", "{}")))),
            Message(role = "tool", tool_call_id = "a1", content = "yüzde 73")
        )
        val answer = client.streamChat(turn, emptyList()).toList()
        assertEquals(null, answer.firstNotNullOfOrNull { it.error })
        assertTrue("73" in answer.joinToString("") { it.contentDelta.orEmpty() })
    }

    /** Every service must say "wrong key" in a way [LlmSetup.explain] understands. */
    @Test
    fun aWrongKeyIsToldApart() = runBlocking {
        assumeTrue(System.getenv("LIVE_LLM") == "1")
        LlmPreset.entries.filter { it != LlmPreset.CUSTOM }.forEach {
            val result = LlmSetup.test(it.build(""), "gecersiz-deneme-anahtari", red)
            println("${it.id}: ${result.message}")
            assertFalse(result.ok)
            assertEquals(it.id, "Anahtar kabul edilmedi. Anahtarı ve sağlayıcıyı kontrol et.", result.message)
        }
    }
}
