package com.deepassist.tools

import com.deepassist.llm.ChatApiClient
import com.deepassist.llm.ChatProvider
import com.deepassist.llm.LlmClient
import com.deepassist.llm.SystemPrompt
import com.google.gson.GsonBuilder
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDefinitionsTest {

    @Test
    fun everyToolIsWellFormed() {
        val definitions = ToolRegistry({ null }, LlmClient(ChatApiClient(ChatProvider.MUSE) { "" }, { "" }, ChatApiClient(ChatProvider.DEEPSEEK) { "" }, { "" })).getDefinitions()
        val names = definitions.map { it.function.name }
        assertEquals("duplicate tool names", names.size, names.toSet().size)
        for (d in definitions) {
            val f = d.function
            assertTrue("${f.name}: empty description", f.description.isNotBlank())
            for (r in f.parameters.required) {
                assertTrue("${f.name}: required '$r' is not a parameter", r in f.parameters.properties)
            }
        }
        // A renamed tool must not live on in the prompt
        val mentioned = Regex("\\b[a-z]+(?:_[a-z]+)+\\b").findAll(SystemPrompt.RULES).map { it.value }.toSet()
        val known = names.toSet() + definitions.flatMap { d ->
            d.function.parameters.properties.flatMap { (key, p) -> listOf(key) + p.enum.orEmpty() }
        }
        assertEquals("unknown names in the prompt", emptySet<String>(), mentioned - known)
        // Prompt-routing checks run against exactly what the app sends
        File("build/tool_definitions.json").writeText(GsonBuilder().setPrettyPrinting().create().toJson(definitions))
    }
}
