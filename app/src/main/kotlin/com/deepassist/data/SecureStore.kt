package com.deepassist.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.deepassist.BuildConfig
import com.deepassist.llm.ChatProvider
import com.deepassist.llm.LlmPreset
import com.deepassist.llm.LlmSlot

class SecureStore(context: Context) {

    private val prefs: SharedPreferences = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "deepassist_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        // Keystore can be corrupted on some devices; degrade to plain prefs instead of crashing
        context.getSharedPreferences("deepassist_fallback", Context.MODE_PRIVATE)
    }

    // The developer's own keys from .env, in debug builds only; empty in a release
    val deepseekApiKey: String get() = BuildConfig.DEEPSEEK_API_KEY
    val metaApiKey: String get() = BuildConfig.META_API_KEY
    val tavilyApiKey: String get() = BuildConfig.TAVILY_API_KEY

    /** The provider the user picked for [slot]; null until they saved a key for it. */
    fun userPreset(slot: LlmSlot): LlmPreset? =
        LlmPreset.byId(prefs.getString(slot.prefix + KEY_LLM_PROVIDER, null))?.takeIf { savedKey(slot, it).isNotBlank() }

    /** One key per provider, for both slots; each slot can have its own [LlmPreset.CUSTOM] service. */
    fun savedKey(slot: LlmSlot, preset: LlmPreset): String = prefs.getString(keyName(slot, preset), "").orEmpty()

    private fun keyName(slot: LlmSlot, preset: LlmPreset) =
        (if (preset == LlmPreset.CUSTOM) slot.prefix else "") + KEY_LLM_KEY + preset.id

    fun savedModel(slot: LlmSlot, preset: LlmPreset): String =
        prefs.getString(slot.prefix + KEY_LLM_MODEL + preset.id, null) ?: preset.defaultModel

    fun customUrl(slot: LlmSlot): String = prefs.getString(slot.prefix + KEY_LLM_URL, "").orEmpty()

    fun userProvider(slot: LlmSlot): ChatProvider? =
        userPreset(slot)?.let { it.build(savedModel(slot, it), customUrl(slot), slot.account) }

    fun userKey(slot: LlmSlot): String = userPreset(slot)?.let { savedKey(slot, it) }.orEmpty()

    /** From now on [preset] answers in [slot]. */
    fun saveLlm(slot: LlmSlot, preset: LlmPreset, key: String, model: String, url: String) {
        prefs.edit()
            .putString(slot.prefix + KEY_LLM_PROVIDER, preset.id)
            .putString(keyName(slot, preset), key)
            .putString(slot.prefix + KEY_LLM_MODEL + preset.id, model)
            .apply { if (preset == LlmPreset.CUSTOM) putString(slot.prefix + KEY_LLM_URL, url) }
            .apply()
    }

    /** Nothing answers in [slot] any more; the keys stay. */
    fun clearLlm(slot: LlmSlot) = prefs.edit().remove(slot.prefix + KEY_LLM_PROVIDER).apply()

    fun forgetKey(slot: LlmSlot, preset: LlmPreset) = prefs.edit().remove(keyName(slot, preset)).apply()

    /** Reading documents with the camera first guides the hand ("biraz sola çevir"). */
    var framingGuideEnabled: Boolean
        get() = prefs.getBoolean(KEY_FRAMING_GUIDE, true)
        set(value) = prefs.edit().putBoolean(KEY_FRAMING_GUIDE, value).apply()

    var voiceResponseEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE_RESPONSE, true)
        set(value) = prefs.edit().putBoolean(KEY_VOICE_RESPONSE, value).apply()

    fun hasDeepSeekKey(): Boolean = deepseekApiKey.isNotBlank()

    /** One provider's key is enough for the whole app. */
    fun hasLlmKey(): Boolean = LlmSlot.entries.any { userPreset(it) != null } || hasMetaKey() || hasDeepSeekKey()

    fun hasMetaKey(): Boolean = metaApiKey.isNotBlank()

    companion object {
        private const val KEY_VOICE_RESPONSE = "voice_response_enabled"
        private const val KEY_LLM_PROVIDER = "llm_provider"
        private const val KEY_LLM_KEY = "llm_key_"
        private const val KEY_LLM_MODEL = "llm_model_"
        private const val KEY_LLM_URL = "llm_custom_url"
        private const val KEY_FRAMING_GUIDE = "framing_guide_enabled"
    }
}
