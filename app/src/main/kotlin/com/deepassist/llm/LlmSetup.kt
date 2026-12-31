package com.deepassist.llm

import com.deepassist.data.FunctionDef
import com.deepassist.data.Message
import com.deepassist.data.SecureStore
import com.deepassist.data.ToolDefinition
import com.deepassist.data.ToolParameters
import com.deepassist.data.ToolProperty
import com.deepassist.util.CreditWatch
import com.deepassist.util.Net.forApi
import com.google.gson.JsonParser
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Turns the user's choice in the settings into the language model, and tries a choice out. */
object LlmSetup {

    private class Choice(val provider: ChatProvider, val key: String)

    /**
     * What answers in [slot]: what the user set up there, else a debug build's own keys from .env
     * (Muse Ember, with DeepSeek behind it). DeepSeek never stands in for the user's own model
     * unasked: their words would go to a service they didn't pick.
     */
    private fun choice(store: SecureStore, slot: LlmSlot): Choice? {
        store.userProvider(slot)?.let { return Choice(it, store.userKey(slot)) }
        return when (slot) {
            LlmSlot.MAIN -> Choice(ChatProvider.MUSE, store.metaApiKey)
            LlmSlot.BACKUP -> Choice(ChatProvider.DEEPSEEK, store.deepseekApiKey).takeIf { store.userPreset(LlmSlot.MAIN) == null }
        }?.takeIf { it.key.isNotBlank() }
    }

    /** The assistant's language model. The settings are read on every request, so a change counts at once. */
    fun client(store: SecureStore): LlmClient {
        fun backend(slot: LlmSlot, none: ChatProvider) =
            ChatApiClient({ choice(store, slot)?.provider ?: none }) { choice(store, slot)?.key.orEmpty() }
        return LlmClient(
            primary = backend(LlmSlot.MAIN, ChatProvider.MUSE),
            primaryKey = { choice(store, LlmSlot.MAIN)?.key.orEmpty() },
            fallback = backend(LlmSlot.BACKUP, ChatProvider.DEEPSEEK),
            fallbackKey = { choice(store, LlmSlot.BACKUP)?.key.orEmpty() },
            primaryId = { choice(store, LlmSlot.MAIN)?.let { listOf(it.provider.endpoint, it.provider.model, it.key) } }
        )
    }

    /** True when every model that could answer has reported an empty account lately. */
    fun outOfCredit(store: SecureStore): Boolean {
        val accounts = LlmSlot.entries.mapNotNull { choice(store, it)?.provider?.account }
        return accounts.isNotEmpty() && accounts.all { CreditWatch.isOut(it) }
    }

    /** The hosts requests go to, to look up ahead of time. */
    fun hosts(store: SecureStore): Array<String> = LlmSlot.entries.mapNotNull { slot ->
        choice(store, slot)?.let { runCatching { java.net.URI(it.provider.endpoint).host }.getOrNull() }
    }.distinct().toTypedArray()

    /** What [test] found. [message] is a Turkish sentence for the screen and TalkBack. */
    data class TestResult(val ok: Boolean, val message: String)

    /**
     * Asks for one real tool call the way a conversation does, then shows [redPicture] and
     * asks for its colour. A key that only answers plain text would leave the assistant unable to do anything.
     */
    suspend fun test(provider: ChatProvider, key: String, redPicture: ByteArray): TestResult {
        val client = ChatApiClient(provider) { key }
        val events = withTimeoutOrNull(TEST_TIMEOUT_MS) {
            client.streamChat(
                listOf(
                    Message(role = "system", content = "Pil sorulursa get_battery aracını çağır."),
                    Message(role = "user", content = "Pilim yüzde kaç?")
                ),
                listOf(BATTERY)
            ).toList()
        } ?: return TestResult(false, "Sağlayıcı cevap vermedi. İnternetini kontrol edip yeniden dene.")
        events.firstNotNullOfOrNull { it.error }?.let { return TestResult(false, explain(it)) }
        if (events.none { !it.toolCalls.isNullOrEmpty() }) {
            return TestResult(
                false,
                "Anahtar çalışıyor ama bu model araç kullanamadı. Arama, mesaj ve ayar gibi işler için başka bir model seç."
            )
        }
        val sees = withTimeoutOrNull(TEST_TIMEOUT_MS) {
            client.describeImage("Tek kelimeyle, Türkçe cevap ver.", "Bu resim hangi renk?", redPicture).getOrNull()
        }?.lowercase()?.let { "kırmızı" in it || "red" in it } == true
        return TestResult(
            true,
            if (sees) "Çalışıyor, kaydedildi."
            else "Çalışıyor, kaydedildi. Ama bu model resimleri göremedi. Kamera ve ekran okuma için resim gören bir model seçmen gerekir."
        )
    }

    /** A provider's error, in words that say what to do about it. */
    fun explain(error: String): String {
        val code = HTTP_CODE.find(error)?.groupValues?.get(1)?.toInt()
        val text = error.lowercase()
        return when {
            code == null -> "Sağlayıcıya ulaşılamadı. İnternetini ve adresi kontrol et."
            // Gemini and xAI answer 400 to a wrong key
            code == 401 || (code == 400 && ("api key" in text || "api_key" in text)) ->
                "Anahtar kabul edilmedi. Anahtarı ve sağlayıcıyı kontrol et."
            CreditWatch.looksLikeCredit(code, error) ->
                "Hesabın bakiyesi bitmiş ya da kullanım sınırı dolmuş. Sağlayıcının sayfasından kontrol et."
            code == 429 -> "Sağlayıcı şu an çok fazla istek aldığını söylüyor. Biraz sonra yeniden dene."
            code == 403 -> "Bu anahtarın bu modeli kullanma izni yok."
            code == 404 -> "Model bulunamadı. Model adını kontrol et."
            code >= 500 -> "Sağlayıcıda geçici bir sorun var. Biraz sonra yeniden dene."
            "tool" in text || "function" in text -> "Bu model bu uygulamanın araçlarıyla çalışmıyor. Başka bir model seç."
            else -> "Sağlayıcı isteği kabul etmedi (hata $code). Model adını kontrol et ya da başka bir model seç."
        }
    }

    /** The provider's chat models, by name; a failure carries a sentence from [explain]. */
    suspend fun models(provider: ChatProvider, key: String): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(provider.endpoint.removeSuffix(LlmPreset.CHAT_PATH) + "/models")
                .apply { provider.authorize(this, key) }
                .build()
            http.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@use Result.failure(IOException(explain("(HTTP ${resp.code}) ${body.take(300)}")))
                }
                Result.success(chatModels(body))
            }
        } catch (e: Exception) {
            Result.failure(IOException("Model listesi alınamadı. Model adını elle yazabilirsin."))
        }
    }

    /** Model ids in a /models answer, without the ones that can't hold a conversation. */
    internal fun chatModels(body: String): List<String> =
        JsonParser.parseString(body).asJsonObject.getAsJsonArray("data").mapNotNull { item ->
            val model = item.asJsonObject
            val id = model.get("id")?.asString?.removePrefix("models/") ?: return@mapNotNull null
            // OpenRouter says which models take tools
            val abilities = model.get("supported_parameters")?.takeIf { it.isJsonArray }?.asJsonArray?.map { it.asString }
            id.takeIf { (abilities == null || "tools" in abilities) && NOT_CHAT.none { word -> word in id.lowercase() } }
        }.distinct().sorted()

    private val NOT_CHAT = listOf(
        "embedding", "tts", "whisper", "transcribe", "audio", "realtime", "live", "image", "moderation",
        "dall-e", "sora", "veo", "imagen", "lyria"
    )
    private val HTTP_CODE = Regex("HTTP (\\d{3})")
    private const val TEST_TIMEOUT_MS = 45_000L

    private val BATTERY = ToolDefinition(
        function = FunctionDef(
            name = "get_battery",
            description = "Telefonun pil yüzdesini verir.",
            parameters = ToolParameters(
                properties = mapOf("unit" to ToolProperty(type = "string", description = "Birim, her zaman 'yüzde'")),
                required = emptyList()
            )
        )
    )

    private val http by lazy {
        OkHttpClient.Builder().forApi("models")
            .connectTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
