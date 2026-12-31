package com.deepassist.llm

import com.deepassist.data.Message
import com.deepassist.data.ToolCall
import com.deepassist.data.ToolFunction
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmPresetTest {

    @Test
    fun everyPresetHasAnHttpsAddressAModelAndAKeyPage() {
        LlmPreset.entries.filter { it != LlmPreset.CUSTOM }.forEach {
            assertEquals(it.baseUrl, LlmPreset.baseOf(it.baseUrl))
            assertTrue(it.name, it.defaultModel.isNotBlank() && it.keyPage.startsWith("https://"))
            assertEquals(it.baseUrl + "/chat/completions", it.build("").endpoint)
            assertEquals("m", it.build("m").model)
        }
        assertEquals(LlmPreset.entries.size, LlmPreset.entries.map { it.id }.distinct().size)
    }

    @Test
    fun aTypedAddressMayBeTheBaseOrTheWholeEndpoint() {
        assertEquals("https://a.b/v1", LlmPreset.baseOf(" https://a.b/v1/ "))
        assertEquals("https://a.b/v1", LlmPreset.baseOf("https://a.b/v1/chat/completions"))
        assertEquals("https://a.b/v1/chat/completions", LlmPreset.CUSTOM.build("m", "https://a.b/v1").endpoint)
    }

    @Test
    fun theKeyNeverTravelsUnencrypted() {
        listOf("http://a.b/v1", "a.b/v1", "", "https://", "https://u:p@a.b/v1", "https://a.b/v1?key=x").forEach {
            assertNull(it, LlmPreset.baseOf(it))
        }
    }

    @Test
    fun modelListsLeaveOutWhatCannotTalkOrUseTools() {
        val body = """{"data":[{"id":"models/gemini-3.8-flash"},{"id":"gemini-3.8-flash-tts"},{"id":"text-embedding-3"},
            {"id":"x/no-tools","supported_parameters":["temperature"]},{"id":"x/tools","supported_parameters":["tools"]}]}"""
        assertEquals(listOf("gemini-3.8-flash", "x/tools"), LlmSetup.chatModels(body))
    }

    @Test
    fun errorsSayWhatToDo() {
        fun says(error: String, part: String) = assertTrue(LlmSetup.explain(error), part in LlmSetup.explain(error))
        says("openai API hatası (HTTP 401). Incorrect API key", "Anahtar kabul edilmedi")
        says("gemini API hatası (HTTP 400). Please pass a valid API key", "Anahtar kabul edilmedi")
        says("x API hatası (HTTP 404). model not found", "Model bulunamadı")
        says("x API hatası (HTTP 402). ", "bakiyesi")
        says("x API hatası (HTTP 429). Rate limit reached", "çok fazla istek")
        says("openai API hatası (HTTP 400). Function tools with reasoning_effort are not supported", "araçlarıyla çalışmıyor")
        says("Bağlantı hatası: timeout", "İnternetini")
    }

    /** The backup takes over a turn in which the other model already called a tool. */
    @Test
    fun aTurnStartedOnAnotherModelIsMadeAcceptable() {
        val signature = JsonParser.parseString("""{"google":{"thought_signature":"imza"}}""")
        fun turn(reasoning: String?, extra: JsonElement?) = listOf(
            Message(
                role = "assistant", reasoning_content = reasoning,
                tool_calls = listOf("a", "b").mapIndexed { i, id -> ToolCall(id, "function", ToolFunction("saat", "{}"), extra.takeIf { i == 0 }) }
            )
        )
        val fromMuse = turn("düşündüm", null)
        val fromGemini = turn(null, signature)

        val gemini = LlmPreset.GEMINI.build("").adapt
        gemini(fromMuse).single().let {
            assertNull(it.reasoning_content)
            assertTrue("skip_thought_signature_validator" in it.tool_calls!![0].extra_content.toString())
            assertNull(it.tool_calls!![1].extra_content)
        }
        assertEquals(signature, gemini(fromGemini).single().tool_calls!![0].extra_content)

        listOf(LlmPreset.OPENAI, LlmPreset.ANTHROPIC).forEach { preset ->
            val adapted = preset.build("").adapt(fromMuse + fromGemini)
            assertTrue(adapted.all { m -> m.reasoning_content == null && m.tool_calls!!.all { it.extra_content == null } })
        }
        // These need their own reasoning back
        val deepseek = LlmPreset.DEEPSEEK.build("").adapt(fromMuse + fromGemini)
        assertEquals("düşündüm", deepseek[0].reasoning_content)
        assertNull(deepseek[1].tool_calls!![0].extra_content)
    }

    /** The prompt is public: no one's own life in its examples. */
    @Test
    fun thePromptNamesNobody() {
        val rules = SystemPrompt.RULES
        listOf("Kağıthane", "hayvancılık", "keçi", "radyo tiyatrosu", "Duman").forEach { assertFalse(it, it in rules) }
    }
}
