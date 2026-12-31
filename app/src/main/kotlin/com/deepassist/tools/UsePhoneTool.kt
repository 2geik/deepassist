package com.deepassist.tools

import android.os.PowerManager
import android.util.Log
import com.deepassist.agent.AgentOverlay
import com.deepassist.agent.PanelControl
import com.deepassist.agent.ScreenAgent
import com.deepassist.agent.ShortcutStore
import com.deepassist.data.ToolProperty
import com.deepassist.data.ToolResult
import com.deepassist.llm.LlmClient
import com.deepassist.service.AccessibilitySvc
import com.google.gson.JsonObject

/**
 * use_phone: the screen agent as a tool. Anything the dedicated tools can't do
 * (settings, in-app navigation, forms) is done by looking at the screen and
 * tapping, with a spoken yes before messages and payments.
 */
class UsePhoneTool(private val llm: LlmClient) : Tool() {

    override val name = "use_phone"
    override val description =
        "Telefonu kullanıcının yerine ekrana bakıp dokunarak kullanır: ayar değiştirme (ör. yazı boyutu, Bluetooth, " +
            "ekran zaman aşımı), bir uygulamanın ya da sayfanın içinde gezinme, kaydırarak bütün listeyi okuma, bilgi bulma, form doldurma, başka bir araçla yapılamayan " +
            "her türlü telefon işi. Arama, SMS, WhatsApp mesajı, YouTube, alarm, ses, parlaklık gibi işler için ÖNCE kendi " +
            "araçlarını kullan; bu araç onların yapamadığı işler içindir. Sonuç doğrudan kullanıcıya okunur."
    override val parameters = mapOf(
        "goal" to ToolProperty(
            type = "string",
            description = "Yapılacak iş, kullanıcının söylediği ayrıntılarla tam bir cümle olarak. " +
                "Kullanıcı ne kadar olacağını söylemediyse (\"yazıyı küçült\") miktar uydurma; bunu iş sırasında kendisi sorar. " +
                "Ör. 'Ayarlardan yazı boyutunu en büyüğe getir', 'Alışveriş uygulamasında son siparişimin durumuna bak'"
        )
    )
    override val required = listOf("goal")
    // Not "Hallediyorum" on its own: EMA slurs single words, half the takes were unintelligible
    override val thinkingPhrase = "Tamam, hallediyorum."
    override val timeoutMs = ScreenAgent.DEADLINE_MS + 20_000L

    override suspend fun execute(args: JsonObject): ToolResult {
        val goal = args.optString("goal")?.trim().orEmpty()
        if (goal.isBlank()) return spoken(false, "Ne yapmamı istediğini anlayamadım.")
        val service = AccessibilitySvc.instance
            ?: return spoken(false, "Telefonu kullanabilmem için erişilebilirlik servisinin açık olması gerekiyor.")
        if (!AccessibilitySvc.hasScreenCapabilities()) {
            return spoken(
                false,
                "Telefonu kullanma iznim eksik. Bir yakının erişilebilirlik ayarlarında deepAssist'i kapatıp tekrar açmalı."
            )
        }
        ScreenUnlock.ensure(context)?.let { return spoken(false, it) }

        val power = context.getSystemService(PowerManager::class.java)
        @Suppress("DEPRECATION")
        val screenLock = power?.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "deepassist:agent"
        )
        runCatching { screenLock?.acquire(timeoutMs) }
        // The panel shrinks into the overlay's pill at the side: the user's helper can see it is working
        val overlay = AgentOverlay(service)
        val bargeIn = bargeIn?.invoke()
        try {
            overlay.attach()
            PanelControl.stepAside()
            bargeIn?.start(alreadySpeaking = thinkingPhrase)
            val agent = ScreenAgent(
                context = context,
                service = service,
                llm = llm,
                overlay = overlay,
                say = { text ->
                    overlay.tell(text)
                    if (bargeIn == null) say?.invoke(text) else bargeIn.speak(text) { say?.invoke(it) }
                },
                ask = { question ->
                    overlay.tell(question)
                    if (bargeIn == null) askUser?.invoke(question) else bargeIn.paused { askUser?.invoke(question) }
                },
                heard = { bargeIn?.heard() }
            )
            val shortcuts = ShortcutStore.get(context)
            val known = shortcuts.match(goal)
            val outcome = agent.run(goal, hint = known?.steps?.joinToString("\n"))
            Log.i(TAG, "goal done=${outcome.success} after ${outcome.steps.size} steps, shortcut=${known != null}")
            // Stopped by the user, so neither a recipe that works nor one that failed
            outcome.interruptedBy?.let { words ->
                return ToolResult(success = true, data = outcome.spoken, interruptedBy = words)
            }
            if (outcome.success) shortcuts.remember(goal, outcome.steps, known?.id)
            else if (!outcome.declined) known?.let { shortcuts.failed(it.id) }
            return spoken(outcome.success, outcome.spoken).copy(endsSession = outcome.success && outcome.playing)
        } finally {
            bargeIn?.stop()
            overlay.detach()
            runCatching { if (screenLock?.isHeld == true) screenLock.release() }
            // The panel comes back with the spoken result and the follow-up question
            PanelControl.restore()
        }
    }

    private fun spoken(ok: Boolean, text: String) =
        ToolResult(success = ok, data = if (ok) text else "", error = if (ok) null else text, speakDirectly = true)

    private companion object {
        const val TAG = "UsePhone"
    }
}
