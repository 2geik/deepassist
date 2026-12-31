package com.deepassist.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.deepassist.agent.AgentOverlay
import com.deepassist.agent.ScreenCapture
import com.deepassist.agent.ScreenReader
import com.deepassist.data.MemoryExtractor
import com.deepassist.data.MemoryStore
import com.deepassist.data.SecureStore
import com.deepassist.llm.LlmSetup
import com.deepassist.service.AccessibilitySvc
import com.deepassist.service.AssistantForegroundService
import com.deepassist.service.OverlayService
import com.deepassist.service.VoiceActivity
import com.deepassist.speech.Mic
import com.deepassist.util.DiagLog
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * adb test hooks (debug builds only, DUMP-protected):
 *
 *   adb shell am broadcast -a com.deepassist.DEBUG_PROMPT --es text "saat kaç"
 *
 * starts a session whose first request is the given text instead of speech.
 *
 *   adb shell am broadcast -p com.deepassist -a com.deepassist.DUMP_SCREEN
 *
 * logs what ScreenReader sees on the current screen (tag ScreenDump) — only on
 * this explicit request, so screen content never reaches logcat otherwise.
 *
 *   adb shell am broadcast -p com.deepassist -a com.deepassist.DEBUG_STT --es mode android
 *   adb shell am broadcast -p com.deepassist -a com.deepassist.DEBUG_TTS --es mode android
 *
 * use Android's recognizer / voice (the fallbacks) until the process restarts;
 * "auto" goes back to TinyASR / EMA.
 *
 *   adb shell am broadcast -p com.deepassist -a com.deepassist.DEBUG_HEAR --es files a.wav,b.wav --el delay 500
 *
 * the next listens hear these recordings (16 kHz mono PCM16, in the app's files/hear/) instead of the
 * microphone, one each, starting after the delay (ms) and followed by silence. With --ez mix true they
 * are added to what the microphone hears: somebody talking over the assistant's real voice.
 *
 *   adb shell am broadcast -p com.deepassist -a com.deepassist.DEBUG_UI --es state listening
 *
 * shows the session panel with made-up lines in that state (listening, thinking, speaking,
 * start; "end" closes it), or with "agent" the overlay of the screen agent for 20 s, going
 * through a few captions and one screenshot. No microphone, no request.
 *
 *   adb shell am broadcast -p com.deepassist -a com.deepassist.MERGE_MEMORY
 *
 * merges the interests in the memory now instead of after the next session;
 * FORGET_MEMORY --es text "..." deletes the memories containing that text.
 */
class DebugReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AssistantForegroundService.ACTION_DEBUG_PROMPT -> {
                val text = intent.getStringExtra(AssistantForegroundService.EXTRA_DEBUG_TEXT) ?: return
                runCatching {
                    context.startForegroundService(
                        Intent(context, AssistantForegroundService::class.java)
                            .setAction(AssistantForegroundService.ACTION_DEBUG_PROMPT)
                            .putExtra(AssistantForegroundService.EXTRA_DEBUG_TEXT, text)
                    )
                }
            }
            ACTION_DEBUG_STT, ACTION_DEBUG_TTS -> {
                val mode = intent.getStringExtra("mode")?.trim()?.lowercase()
                if (mode != AssistantForegroundService.SPEECH_MODE_AUTO &&
                    mode != AssistantForegroundService.SPEECH_MODE_ANDROID
                ) {
                    Log.w(TAG, "mode must be auto or android")
                    return
                }
                if (intent.action == ACTION_DEBUG_STT) {
                    AssistantForegroundService.debugSttMode = mode
                } else {
                    AssistantForegroundService.debugTtsMode = mode
                }
                DiagLog.event("Debug", "${intent.action?.substringAfterLast('.')} $mode")
            }
            ACTION_DEBUG_HEAR -> {
                val files = intent.getStringExtra("files").orEmpty().split(',').filter { it.isNotBlank() }
                val recordings = java.util.concurrent.ConcurrentLinkedQueue(files.map { java.io.File(context.filesDir, "hear/$it") })
                val delayMs = intent.getLongExtra("delay", 500L)
                val mix = intent.getBooleanExtra("mix", false)
                AssistantForegroundService.debugMicrophone = {
                    recordings.poll()?.let { WavMicrophone(it, delayMs, if (mix) Mic.open() else null) }
                }
                DiagLog.event("Debug", "hear ${files.size} recordings, mix=$mix")
            }
            ACTION_DEBUG_UI -> showSample(context.applicationContext, intent.getStringExtra("state").orEmpty())
            ACTION_MERGE_MEMORY -> {
                val store = SecureStore(context)
                val llm = LlmSetup.client(store)
                MainScope().launch {
                    val merged = runCatching { MemoryExtractor(context, llm).mergeInterests() }.getOrDefault(false)
                    DiagLog.event("Debug", "memory merge done=$merged")
                }
            }
            ACTION_FORGET_MEMORY -> {
                val text = intent.getStringExtra("text")?.trim().orEmpty()
                // Too short a text would match, and delete, half the memory
                val count = if (text.length < 8) 0 else MemoryStore.get(context).removeMatching(text)
                DiagLog.event("Debug", "memory forgot $count")
            }
            // run-as needs a debuggable build; the personal one is read this way
            ACTION_DUMP_DIAG -> java.io.File(context.filesDir, "diag.log").takeIf { it.exists() }?.readLines()
                ?.takeLast(intent.getIntExtra("lines", 40))?.forEach { Log.i("Diag", it) }
            ACTION_DUMP_SCREEN -> {
                val service = AccessibilitySvc.instance
                if (service == null) {
                    Log.w("ScreenDump", "accessibility service not running")
                    return
                }
                val screen = ScreenReader.read(service)
                Log.i("ScreenDump", "poor=${screen?.poor} caps=${AccessibilitySvc.hasScreenCapabilities()}")
                screen?.elements?.forEach {
                    Log.i("ScreenDump", "${it.line()} <${it.node.className} ${it.bounds.toShortString()} range=${it.node.rangeInfo != null}>")
                }
                // Boxes without a name: everything else the page tells about them
                screen?.elements?.filter { it.checkable && it.label.isBlank() }?.take(4)?.forEach { e ->
                    val n = e.node
                    Log.i("ScreenDump", "unnamed [${e.id}] state=${if (android.os.Build.VERSION.SDK_INT >= 30) n.stateDescription else null} " +
                        "hint=${n.hintText} tip=${if (android.os.Build.VERSION.SDK_INT >= 28) n.tooltipText else null} id=${n.viewIdResourceName} " +
                        "children=${n.childCount} labeledBy=${n.labeledBy?.text} extras=${n.extras.keySet().associateWith { k -> n.extras.get(k).toString().take(60) }}")
                    n.parent?.let { p ->
                        Log.i("ScreenDump", "  parent ${p.className} text=${p.text} desc=${p.contentDescription} children=" +
                            (0 until minOf(p.childCount, 6)).map { i -> p.getChild(i)?.let { c -> "${c.className}:${c.text}/${c.contentDescription}/${c.isVisibleToUser}" } })
                    }
                }
                // --es find "TL": every text on the page with it, scrolled away or not, to check an answer against
                intent.getStringExtra("find")?.let { wanted ->
                    fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
                        if (n == null || depth > 60) return
                        listOfNotNull(n.text, n.contentDescription).firstOrNull { wanted in it }
                            ?.let { Log.i("ScreenDump", "found <${n.className}> $it") }
                        for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
                    }
                    walk(service.rootInActiveWindow, 0)
                }
                // --es type "text": into the first field of the page
                intent.getStringExtra("type")?.let { text ->
                    val field = screen?.elements?.firstOrNull { it.web && it.editable }?.node
                    val args = android.os.Bundle().apply { putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
                    Log.i("ScreenDump", "type: ${field?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)}")
                }
                // --es click "label": the plain accessibility click, to see whether an app or a page obeys it
                intent.getStringExtra("click")?.let { label ->
                    val target = screen?.elements?.firstOrNull { label in it.label }
                    Log.i("ScreenDump", "click $label: ${target?.node?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)}")
                }
            }
        }
    }

    private fun showSample(context: Context, state: String) {
        if (state == "agent") {
            showAgentSample()
            return
        }
        val phase = when (state) {
            "listening", "start" -> VoiceActivity.Phase.LISTENING
            "thinking" -> VoiceActivity.Phase.THINKING
            "speaking" -> VoiceActivity.Phase.SPEAKING
            else -> {
                AssistantForegroundService.sessionActive = false
                VoiceActivity.set(VoiceActivity.Phase.IDLE)
                OverlayService.hide(context)
                return
            }
        }
        AssistantForegroundService.sessionActive = true
        OverlayService.newSession(context, "Dinliyorum...")
        if (state != "start") {
            OverlayService.seedHistory(
                context,
                listOf(true to "Yarın hava nasıl olacak?", false to "Yarın parçalı bulutlu, en yüksek on dört derece. Yağmur beklenmiyor.")
            )
            OverlayService.showUserMessage(context, "Peki akşam dışarı çıkarken mont almalı mıyım?")
        }
        when (state) {
            "thinking" -> OverlayService.showStatus(context, "Hava durumuna bakıyorum...")
            "speaking" -> OverlayService.showMessage(context, "Al derim. Akşam sıcaklık altı dereceye iniyor ve hafif rüzgâr var, ince bir mont yeter.")
        }
        VoiceActivity.set(phase)
        if (state == "listening" || state == "start") MainScope().launch {
            repeat(150) {
                VoiceActivity.reportPeak((0..9000).random())
                delay(80)
            }
        }
    }

    private fun showAgentSample() {
        val service = AccessibilitySvc.instance ?: return
        MainScope().launch {
            val overlay = AgentOverlay(service)
            try {
                overlay.attach()
                VoiceActivity.set(VoiceActivity.Phase.THINKING)
                delay(6_000)
                overlay.tell("“Ekran ve parlaklık” öğesine dokunuyorum")
                overlay.tap(android.graphics.Rect(40, 500, 680, 620))
                delay(6_000)
                overlay.unseen { ScreenCapture.take(service) }
                VoiceActivity.set(VoiceActivity.Phase.LISTENING)
                overlay.tell("Yazı boyutunu bir kademe büyüttüm. Böyle iyi mi, biraz daha büyüteyim mi?")
                delay(7_000)
            } finally {
                VoiceActivity.set(VoiceActivity.Phase.IDLE)
                overlay.detach()
            }
        }
    }

    companion object {
        const val ACTION_MERGE_MEMORY = "com.deepassist.MERGE_MEMORY"
        const val ACTION_FORGET_MEMORY = "com.deepassist.FORGET_MEMORY"
        const val ACTION_DEBUG_UI = "com.deepassist.DEBUG_UI"
        const val ACTION_DEBUG_HEAR = "com.deepassist.DEBUG_HEAR"
        const val ACTION_DUMP_DIAG = "com.deepassist.DUMP_DIAG"
        const val ACTION_DUMP_SCREEN = "com.deepassist.DUMP_SCREEN"
        const val ACTION_DEBUG_STT = "com.deepassist.DEBUG_STT"
        const val ACTION_DEBUG_TTS = "com.deepassist.DEBUG_TTS"
        private const val TAG = "DebugReceiver"
    }
}
