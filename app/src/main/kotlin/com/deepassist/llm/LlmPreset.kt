package com.deepassist.llm

import com.deepassist.data.Message
import com.deepassist.util.CreditWatch
import com.google.gson.JsonObject
import java.net.URI

/** The two models the user can set up: one answers, the other steps in when it fails. */
enum class LlmSlot(
    /** In front of the slot's settings in the store. */
    val prefix: String,
    val account: CreditWatch.Account
) {
    MAIN("", CreditWatch.Account.USER),
    BACKUP("backup_", CreditWatch.Account.USER_BACKUP)
}

/**
 * A language model service the user can pick in the settings and use with their own key. All of
 * them speak OpenAI's chat completions format; [build] adds what each one wants differently.
 *
 * The assistant needs a model that calls tools and sees images. The defaults do both.
 */
enum class LlmPreset(
    val id: String,
    val label: String,
    /** One line under the name in the list. */
    val detail: String,
    /** Up to, not including, "/chat/completions". Empty: the user types it. */
    val baseUrl: String,
    val defaultModel: String,
    /** Where the user creates a key. */
    val keyPage: String
) {
    OPENROUTER(
        "openrouter", "OpenRouter", "Tek anahtarla yüzlerce model",
        "https://openrouter.ai/api/v1", "meta/muse-ember-1.1", "https://openrouter.ai/settings/keys"
    ),
    GEMINI(
        "gemini", "Google Gemini", "Google AI Studio anahtarı",
        "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-3.8-flash", "https://aistudio.google.com/apikey"
    ),
    OPENAI(
        "openai", "OpenAI", "GPT modelleri; bazıları bu uygulamayla çalışmaz",
        "https://api.openai.com/v1", "gpt-6-luna", "https://platform.openai.com/api-keys"
    ),
    ANTHROPIC(
        "anthropic", "Anthropic", "Claude modelleri",
        "https://api.anthropic.com/v1", "claude-haiku-5-5", "https://platform.claude.com/keys/api-keys"
    ),
    META(
        "meta", "Meta", "Muse modelleri; deepAssist bununla geliştirildi",
        "https://api.meta.ai/v1", ChatProvider.MUSE.model, "https://dev.meta.ai"
    ),
    DEEPSEEK(
        "deepseek", "DeepSeek", "Ucuz ve hızlı",
        "https://api.deepseek.com", ChatProvider.DEEPSEEK.model, "https://platform.deepseek.com/api_keys"
    ),
    CUSTOM(
        "custom", "Başka bir sağlayıcı", "OpenAI uyumlu herhangi bir servis",
        "", "", ""
    );

    /** The service with the user's [model]; [customUrl] is the address they typed for [CUSTOM]. */
    fun build(
        model: String,
        customUrl: String = "",
        account: CreditWatch.Account = CreditWatch.Account.USER
    ): ChatProvider {
        val chosen = model.ifBlank { defaultModel }
        val endpoint = (if (this == CUSTOM) baseOf(customUrl).orEmpty() else baseUrl) + CHAT_PATH
        fun provider(
            chatExtras: (List<Message>, Boolean) -> Map<String, Any> = { _, _ -> emptyMap() },
            imageExtras: Map<String, Any> = emptyMap(),
            agentExtras: Map<String, Any> = emptyMap(),
            temperature: Boolean = false,
            jsonMode: Boolean = false,
            limitField: String = "max_tokens",
            headers: (String) -> Map<String, String> = { emptyMap() },
            adapt: (List<Message>) -> List<Message> = { it }
        ) = ChatProvider(
            name = id, endpoint = endpoint, model = chosen, account = account,
            chatExtras = chatExtras, imageExtras = imageExtras, agentExtras = agentExtras,
            temperature = temperature, jsonMode = jsonMode, limitField = limitField, headers = headers, adapt = adapt
        )
        return when (this) {
            META -> ChatProvider.MUSE.let {
                provider(it.chatExtras, it.imageExtras, it.agentExtras, temperature = true, jsonMode = true, adapt = ::unsigned)
            }
            DEEPSEEK -> ChatProvider.DEEPSEEK.let {
                provider(it.chatExtras, it.imageExtras, it.agentExtras, temperature = true, jsonMode = true, adapt = ::unsigned)
            }
            OPENAI -> {
                // Its reasoning models take function tools here only with reasoning off (some not
                // at all: the test in the settings finds that out), and no temperature
                val reasons = REASONING_GPT.containsMatchIn(chosen)
                val low: Map<String, Any> = if (reasons) mapOf("reasoning_effort" to "low") else emptyMap()
                provider(
                    chatExtras = { _, tools -> if (reasons && tools) mapOf("reasoning_effort" to "none") else low },
                    imageExtras = low, agentExtras = low,
                    jsonMode = true, limitField = "max_completion_tokens", adapt = ::plain
                )
            }
            GEMINI -> {
                // "low" keeps the wait for a spoken answer short; Gemini 3 and later can't turn it off
                val low = mapOf("reasoning_effort" to "low")
                provider({ _, _ -> low }, low, mapOf("reasoning_effort" to "medium"), jsonMode = true, adapt = ::signed)
            }
            // Refuses a temperature and json_object; the prompts ask for JSON themselves
            ANTHROPIC -> provider(
                chatExtras = { _, _ -> mapOf("max_tokens" to 8_000) },
                headers = { key -> mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01") },
                adapt = ::plain
            )
            OPENROUTER, CUSTOM -> provider()
        }
    }

    companion object {
        const val CHAT_PATH = "/chat/completions"

        private val REASONING_GPT = Regex("^(gpt-([6-9]|5\\.[1-9])|o\\d)")

        // When the backup steps in halfway through a turn, it gets the tool calls the other model
        // made, with that model's own fields on them. These leave out what a service would refuse.

        /** Without Gemini's signatures. */
        private fun unsigned(messages: List<Message>) = messages.map { m ->
            if (m.tool_calls?.any { it.extra_content != null } != true) m
            else m.copy(tool_calls = m.tool_calls.map { it.copy(extra_content = null) })
        }

        /** Without signatures and without another model's reasoning. */
        private fun plain(messages: List<Message>) = unsigned(messages).map {
            if (it.reasoning_content == null) it else it.copy(reasoning_content = null)
        }

        /**
         * Gemini refuses a turn's tool calls without a signature. For calls another model made,
         * its documentation gives this value to put there.
         */
        private fun signed(messages: List<Message>) = messages.map { m ->
            val calls = m.tool_calls.orEmpty()
            val foreign = calls.isNotEmpty() && calls.none { it.extra_content != null }
            val signature = JsonObject().apply {
                add("google", JsonObject().apply { addProperty("thought_signature", "skip_thought_signature_validator") })
            }
            m.copy(
                reasoning_content = null,
                tool_calls = if (foreign) calls.mapIndexed { i, c -> if (i == 0) c.copy(extra_content = signature) else c } else m.tool_calls
            )
        }

        fun byId(id: String?): LlmPreset? = entries.firstOrNull { it.id == id }

        /**
         * The base address in what the user typed, or null when it can't be one. Only https: the
         * key travels with every request.
         */
        fun baseOf(typed: String): String? {
            val url = typed.trim().trimEnd('/').removeSuffix(CHAT_PATH).trimEnd('/')
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) return null
            if (uri.userInfo != null || uri.query != null || uri.fragment != null) return null
            return url
        }
    }
}
