package com.deepassist.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.deepassist.BuildConfig
import com.deepassist.MainActivity
import com.deepassist.R
import com.deepassist.SessionActivity
import com.deepassist.data.ChatHistoryStore
import com.deepassist.data.ConversationManager
import com.deepassist.data.MemoryExtractor
import com.deepassist.data.SecureStore
import com.deepassist.data.ToolCall
import com.deepassist.data.ToolResult
import com.deepassist.data.WhatsNew
import com.deepassist.llm.LlmClient
import com.deepassist.llm.LlmSetup
import com.deepassist.llm.StreamEvent
import com.deepassist.llm.SystemPrompt
import com.deepassist.llm.ToolParser
import com.deepassist.speech.AndroidTts
import com.deepassist.speech.Earcons
import com.deepassist.speech.EchoFilter
import com.deepassist.speech.AndroidStt
import com.deepassist.speech.ExpectedWords
import com.deepassist.speech.LocalStt
import com.deepassist.speech.Mic
import com.deepassist.speech.Microphone
import com.deepassist.speech.EmaTts
import com.deepassist.speech.SpeechText
import com.deepassist.speech.SttResult
import com.deepassist.speech.TinyAsr
import com.deepassist.speech.WrittenAnswer
import com.deepassist.agent.AgentBargeIn
import com.deepassist.agent.ScreenAgent
import com.deepassist.camera.LastPhoto
import com.deepassist.tools.EndConversationTool
import com.deepassist.tools.ScreenUnlock
import com.deepassist.tools.Tool
import com.deepassist.tools.ToolRegistry
import com.deepassist.util.CreditWatch
import com.deepassist.util.DiagLog
import com.deepassist.util.Net
import com.deepassist.util.Haptics
import com.deepassist.util.PermissionsHelper
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Central orchestrator — cascaded STT (Meta realtime) → LLM (Muse Ember, DeepSeek as backup) → TTS (EMA Lightning on the phone).
 *
 * Flow (per turn):
 *   transcribe() → LLM streamChat() → (tool calls? execute,
 *   feed results back, repeat) → speak the final answer → reopen mic for
 *   a follow-up command.
 */
class AssistantForegroundService : Service() {

    // An exception escaping a coroutine must not kill the process: a crash also
    // knocks out the accessibility service, and Android doesn't rebind it by itself
    private val crashGuard = CoroutineExceptionHandler { _, e ->
        Log.e(TAG, "uncaught coroutine error", e)
        DiagLog.event("Service", "coroutine error ${DiagLog.describe(e)}")
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + crashGuard)

    private lateinit var secureStore: SecureStore
    private lateinit var conversation: ConversationManager
    private lateinit var toolRegistry: ToolRegistry

    private lateinit var llm: LlmClient
    private lateinit var memoryExtractor: MemoryExtractor
    // TTS: EMA Lightning on the phone (Turkish), Android TTS for other languages and as fallback
    private lateinit var emaTts: EmaTts
    private lateinit var androidTts: AndroidTts
    private lateinit var earcons: Earcons

    // STT: TinyASR on the phone, Android's SpeechRecognizer as fallback
    private lateinit var tinyAsr: TinyAsr
    private lateinit var localStt: LocalStt
    private lateinit var androidStt: AndroidStt

    // A fallback, once taken, holds for the rest of the session so the voice and the
    // recognizer don't switch back and forth; across sessions for FALLBACK_HOLD_MS
    @Volatile private var sttOnAndroid = false
    @Volatile private var ttsOnDevice = false
    @Volatile private var sttDownUntil = 0L
    @Volatile private var emaDownUntil = 0L

    /** Paid accounts that reported running out of credit and are still to be told out loud. */
    private val creditPending: MutableSet<CreditWatch.Account> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    /** The "listening ended" chime of the current listen already played. */
    @Volatile private var listenEndPlayed = false

    @Volatile private var currentSessionJob: Job? = null
    @Volatile private var currentChatId: String? = null
    private lateinit var chatHistory: ChatHistoryStore

    @Volatile private var audioFocusGranted = false
    @Volatile private var audioFocusListener: AudioManager.OnAudioFocusChangeListener? = null

    private val listening = AtomicBoolean(false)
    private val processing = AtomicBoolean(false)

    @Volatile private var pendingQuestion: CancellableContinuation<String?>? = null
    @Volatile private var pendingListenJob: Job? = null
    @Volatile private var lastFgsType = -1
    @Volatile private var phraseJob: Job? = null
    @Volatile private var waitingJob: Job? = null
    @Volatile private var waitingPaused = false
    private var screenOffReceiver: BroadcastReceiver? = null
    @Volatile private var hadError = false
    @Volatile private var modelReleaseJob: Job? = null

    // The final answer is being spoken; the user may cut it short and talk instead
    @Volatile private var answerSpeaking = false
    // The voice now playing was cut on purpose: no on-device retry of it
    @Volatile private var answerInterrupted = false
    @Volatile private var agentBargeIn: AgentBargeIn? = null
    // What the user said over the last answer: the next request, without listening again
    @Volatile private var bargedInText: String? = null
    // The next request follows an answer the user cut short: the model is told so
    @Volatile private var lastAnswerCutShort = false

    // Bumped per trigger so a cancelled session's cleanup can't clobber its successor
    private val sessionGeneration = AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DiagLog.event("Service", "onCreate")
        CreditWatch.listener = { account ->
            if (creditPending.add(account)) DiagLog.event("Session", "credit out: $account")
        }
        // The phone's DNS can take 30 s: resolve the API hosts before they are needed
        secureStore = SecureStore(this)
        Net.prefetch(*Net.API_HOSTS, *LlmSetup.hosts(secureStore))
        createNotificationChannel()
        notifyStartupStatus()

        conversation = ConversationManager()
        llm = LlmSetup.client(secureStore)
        memoryExtractor = MemoryExtractor(this, llm)
        emaTts = EmaTts(applicationContext, java.io.File(cacheDir, "tts_phrases_ema"))
        androidTts = AndroidTts(this)
        earcons = Earcons(this)
        tinyAsr = TinyAsr(applicationContext).apply { phrases = { ExpectedWords.load(applicationContext) } }
        localStt = LocalStt(tinyAsr) { (if (BuildConfig.TEST_HOOKS) debugMicrophone?.invoke() else null) ?: Mic.open() }
        androidStt = AndroidStt(this)
        toolRegistry = ToolRegistry({ question -> askUser(question) }, llm)
        Tool.playEarcon = { earcons.play(it) }
        Tool.say = { text -> awaitPhrase(); speak(text) }
        Tool.bargeIn = { AgentBargeIn(serviceScope, agentBargeInHooks).also { agentBargeIn = it } }
        Tool.sayQuick = { text -> androidTts.speak(text, volume = CUE_VOLUME) }
        toolRegistry.initialize(this)
        chatHistory = ChatHistoryStore.get(this)

        // Media control tools need to release audio focus before dispatching
        // media key events so the events route to the actual music app.
        Tool.releaseAudioFocusForMediaControl = {
            abandonAudioFocus()
        }

        // Power button (screen off) definitively ends any running session.
        // Registered on the service so it works even when SessionActivity
        // couldn't launch (e.g. lock-screen restrictions on HyperOS).
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF && currentSessionJob?.isActive == true) {
                    // Only a session the user could see was ended on purpose. Ending a
                    // headless one must not swallow the second press of a new trigger.
                    if (SessionActivity.isShowing()) lastScreenOffEndAt = SystemClock.elapsedRealtime()
                    DiagLog.event("Session", "ended by screen off")
                    endCurrentSession()
                }
            }
        }
        screenOffReceiver = receiver
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        }

        AccessibilitySvc.onPowerKeyDetected = { handleTrigger() }
        AccessibilitySvc.onStateChanged = { updateNotification(computeStatusText()) }
        // A stalled accessibility service only shows once the grace period is over
        serviceScope.launch {
            delay(AccessibilitySvc.CONNECT_GRACE_MS + 2_000L)
            updateNotification(computeStatusText())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DiagLog.event("Service", "start ${intent?.action?.substringAfterLast('.') ?: "sticky"}")
        when (intent?.action) {
            ACTION_VOICE_TRIGGER, ACTION_POWER_TRIGGER, ACTION_TAP_TRIGGER ->
                handleTrigger(intent?.getStringExtra(EXTRA_RESUME_CHAT_ID))
            // Debug builds only: adb types the first request instead of the microphone
            ACTION_DEBUG_PROMPT -> if (BuildConfig.TEST_HOOKS) {
                handleTrigger(debugPrompt = intent?.getStringExtra(EXTRA_DEBUG_TEXT))
            }
            ACTION_END_SESSION -> endCurrentSession()
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> notifyStartupStatus()
        }
        return START_STICKY
    }

    // ==================================================================
    // Trigger — session entry point
    // ==================================================================

    private fun handleTrigger(resumeChatId: String? = null, debugPrompt: String? = null) {
        // An open ask_user question: the trigger means "I'm answering now"
        if (pendingQuestion != null && !listening.get()) {
            Log.i(TAG, "trigger: answering pending question")
            DiagLog.event("Session", "trigger answers pending question")
            SessionActivity.relaunchSuppressed = false
            pendingListenJob = serviceScope.launch { listenForPendingAnswer() }
            return
        }

        // While an answer is being read out, the trigger (assist long-press) means
        // "stop, I want to say something": the same conversation listens again
        if (interruptAnswer()) return

        // A trigger must always produce a listening assistant. The user can't see a
        // stuck or half-finished session, so restart it instead of ignoring the gesture.
        val previous = currentSessionJob
        if (previous?.isActive == true || listening.get()) {
            Log.i(TAG, "trigger while busy: restarting session")
            endCurrentSession()
        }
        val generation = sessionGeneration.incrementAndGet()
        modelReleaseJob?.cancel()
        tinyAsr.warmUp() // a no-op while it is still loaded
        listening.set(true)
        processing.set(true)
        uiHandedOff = false
        sessionActive = true
        Log.i(TAG, "session $generation starting")
        DiagLog.event("Session", "$generation start")

        currentSessionJob = serviceScope.launch {
            // Let the cancelled session release the microphone and TTS first
            previous?.let { withTimeoutOrNull(PREVIOUS_SESSION_JOIN_MS) { it.join() } }
            val wakeLock = acquireWakeLock()
            val sessionStartedAt = System.currentTimeMillis()
            var sessionChatId: String? = null
            try {
                // Her tetikleme yepyeni bir sohbettir; oturum içindeki takip
                // komutları ise bağlamı korur
                conversation.clear()
                currentChatId = resumeChatId
                lastAnswerCutShort = false
                bargedInText = null
                sttOnAndroid = false
                ttsOnDevice = false
                Net.prefetch(*Net.API_HOSTS, *LlmSetup.hosts(secureStore))
                emaTts.warmUp() // a no-op once loaded
                val resumeRecord = resumeChatId?.let { chatHistory.load(it) }
                val resumeTranscript = resumeRecord?.let { rec ->
                    rec.messages.takeLast(30).joinToString("\n") {
                        (if (it.role == "user") "Kullanıcı: " else "Asistan: ") + it.text
                    }.take(4000)
                }
                conversation.setSystemPrompt(
                    SystemPrompt.build(this@AssistantForegroundService, resumeTranscript)
                )

                if (PermissionsHelper.hasOverlay(this@AssistantForegroundService)) {
                    OverlayService.newSession(this@AssistantForegroundService, "Dinliyorum...")
                }
                if (resumeRecord != null) {
                    val historyMessages = resumeRecord.messages.map { (it.role == "user") to it.text }
                    OverlayService.seedHistory(this@AssistantForegroundService, historyMessages)
                }
                // With the panel on screen the app counts as in use, so Android grants the
                // microphone type even when the service itself was restarted in the background
                awaitPanel()
                startForegroundCompat(buildNotification(computeStatusText()))
                requestAudioFocus()
                warnIfPowerTriggerBroken()

                if (!secureStore.hasLlmKey()) {
                    // Nothing can answer: say where the key goes rather than listen in vain
                    overlayAssistant(NO_KEY)
                    speak(NO_KEY, cache = true)
                    return@launch
                }

                var turn = 0
                var sessionEnded = false
                var askedToRepeat = false
                while (isActive && turn < MAX_CONVERSATION_TURNS && !sessionEnded) {
                    turn++
                    runCatching { wakeLock?.acquire(180_000L) }
                    val barged = bargedInText
                    bargedInText = null
                    val text = if (turn == 1 && !debugPrompt.isNullOrBlank()) {
                        debugPrompt
                    } else if (barged != null) {
                        // Said over the last answer: already heard, no new listen
                        barged
                    } else {
                        startListeningFeedback("Dinliyorum...")
                        transcribe { partial -> overlayUserPartial(partial) }.also { listenEnded(it) }
                    }

                    if (text.isNullOrBlank()) {
                        stopWaitingTone()
                        if (turn == 1) {
                            if (!askedToRepeat) {
                                // "Tekrar dener misin?" must really listen again: once
                                askedToRepeat = true
                                val again = "Seni anlayamadım, tekrar dener misin?"
                                overlayAssistant(again)
                                speak(again, cache = true)
                                turn-- // still the first request
                                continue
                            }
                            val hint = "Seni yine duyamadım, birazdan tekrar dene."
                            overlayAssistant(hint)
                            speakAsync(hint, cache = true)
                        } else {
                            // Follow-up window stayed silent — close quietly
                            OverlayService.hide(this@AssistantForegroundService)
                        }
                        sessionEnded = true
                        break
                    }

                    overlayUser(text)
                    val chatId = currentChatId ?: chatHistory.create(text).id
                    currentChatId = chatId
                    sessionChatId = chatId
                    runCatching { chatHistory.append(chatId, "user", text) }

                    if (isEndPhrase(text)) {
                        finishConversation("Görüşürüz!")
                        sessionEnded = true
                        break
                    }
                    if (processUserPrompt(text)) {
                        sessionEnded = true
                        break // conversation over (farewell or error)
                    }
                    // The answer came from a backup: say which account ran out of credit
                    speakCreditWarnings()
                    // A bare "teşekkürler" closes the conversation once the reply is spoken,
                    // whether or not the model chose to call end_conversation
                    if (isThanksOnly(text)) {
                        finishConversation(null)
                        sessionEnded = true
                        break
                    }
                    // A tool opened another app (chat, video, dialer) that now owns the
                    // screen and audio — don't reopen the mic or pull the panel over it
                    if (uiHandedOff) {
                        Log.i(TAG, "session $generation handed off to another app — closing")
                        sessionEnded = true
                        break
                    }
                    // Once per release, after the first finished request: what's new
                    if (!lastAnswerCutShort && bargedInText == null && WhatsNew.shouldSpeak(this@AssistantForegroundService)) {
                        WhatsNew.markSpoken(this@AssistantForegroundService)
                        DiagLog.event("Session", "spoke what's new")
                        speak(WhatsNew.SPOKEN)
                    }
                    // Answer done → reopen the microphone for a follow-up command
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // e.g. the microphone refused to start — say so instead of going silent
                Log.e(TAG, "session $generation failed", e)
                DiagLog.event("Session", "$generation error ${DiagLog.describe(e)}")
                runCatching { speak("Üzgünüm, bir sorun oluştu. Tekrar dener misin?", cache = true) }
            } finally {
                // A newer session may already own the shared state — leave it alone
                if (sessionGeneration.get() == generation) {
                    abandonAudioFocus()
                    listening.set(false)
                    processing.set(false)
                    sessionActive = false
                    VoiceActivity.set(VoiceActivity.Phase.IDLE)
                    LastPhoto.clear()
                    currentChatId = null
                    if (!hadError) updateNotification(computeStatusText())
                    hadError = false
                    releaseModelsLater()
                }
                wakeLock?.let { runCatching { it.release() } }
                // Learn durable facts from this session in the background, however it ended
                sessionChatId?.let { chatId ->
                    serviceScope.launch {
                        runCatching { memoryExtractor.extract(chatId, sessionStartedAt) }
                            .onFailure { Log.w(TAG, "memory extraction failed", it) }
                    }
                }
                Log.i(TAG, "session $generation finished")
                DiagLog.event("Session", "$generation finished")
            }
        }
    }

    // ==================================================================
    // STT
    // ==================================================================

    /**
     * One listening turn, for requests and for ask_user answers: the recognizer on the
     * phone, or Android's SpeechRecognizer when it fails. After a failure the session
     * stays on Android (no switching back and forth), and so do the next sessions for
     * [FALLBACK_HOLD_MS].
     *
     * @param onPartial live transcript for the panel; null for ask_user answers.
     */
    private suspend fun transcribe(onPartial: ((String) -> Unit)?): String? {
        if (!PermissionsHelper.hasMicrophone(this)) return null
        val partial: (String) -> Unit = { text -> onPartial?.invoke(text) }

        if (sttUsable()) {
            when (val result = localStt.listen(partial, onSpeechEnd = { speechEnded() })) {
                is SttResult.Final -> return result.text
                is SttResult.NoSpeech -> return null
                is SttResult.Unavailable -> {
                    sttOnAndroid = true
                    sttDownUntil = SystemClock.elapsedRealtime() + FALLBACK_HOLD_MS
                    DiagLog.event("Speech", "STT fallback android")
                    // Android's recognizer plays its own start sound: that asks for the words again
                }
            }
        }
        if (!androidStt.isAvailable()) return null
        // Google's recognizer chimes itself; ours on top made a double sound
        listenEndPlayed = true
        return when (val result = androidStt.listen(partial) { speechEnded() }) {
            is SttResult.Final -> result.text
            else -> null
        }
    }

    private fun sttUsable(): Boolean =
        !sttOnAndroid && tinyAsr.usable && SystemClock.elapsedRealtime() >= sttDownUntil &&
            !(BuildConfig.TEST_HOOKS && debugSttMode == SPEECH_MODE_ANDROID)

    private fun emaUsable(): Boolean =
        !ttsOnDevice && SystemClock.elapsedRealtime() >= emaDownUntil &&
            !(BuildConfig.TEST_HOOKS && debugTtsMode == SPEECH_MODE_ANDROID)

    /** Gives the recognizer's memory back once nobody has talked for a while. */
    private fun releaseModelsLater() {
        modelReleaseJob?.cancel()
        modelReleaseJob = serviceScope.launch {
            delay(MODELS_KEEP_MS)
            tinyAsr.release()
            emaTts.release()
            tinyAsr.purgeMemory()
        }
    }

    /**
     * The microphone stopped because the user is done: the "listening ended" chime,
     * and the waiting sound runs until the answer is spoken.
     */
    private fun speechEnded() {
        if (!listenEndPlayed) {
            listenEndPlayed = true
            earcon(open = false)
        }
        VoiceActivity.set(VoiceActivity.Phase.THINKING)
        startWaitingTone()
    }

    /** After a listen: the end chime if the recognizer didn't signal the end itself. */
    private fun listenEnded(text: String?) {
        if (!listenEndPlayed) {
            listenEndPlayed = true
            earcon(open = false)
        }
        if (text.isNullOrBlank()) stopWaitingTone()
    }

    // ==================================================================
    // LLM pipeline
    // ==================================================================

    /** @return true when the conversation ended (farewell or error) — stop the listen loop. */
    private suspend fun processUserPrompt(text: String): Boolean {
        processing.set(true)
        VoiceActivity.set(VoiceActivity.Phase.THINKING)
        startWaitingTone()
        try {
            overlayStatus("Düşünüyorum...")
            // The model wrote the whole answer, but the user heard only part of it
            val forModel = if (lastAnswerCutShort) "(Önceki cevabını sesli okurken sözünü kestim.) $text" else text
            lastAnswerCutShort = false
            conversation.addUserMessage(forModel)

            val turn = streamTurn(
                llm.streamChat(conversation.getMessages(), toolRegistry.getDefinitions()),
                announceTool = true,
                ifEmpty = "Bir cevap üretemedim."
            )
            if (turn.error != null) {
                handleError(turn.error)
                return true
            }
            return if (turn.toolCalls.isNotEmpty()) {
                runAgentLoop(turn.toolCalls, turn.phraseSpoken, turn.reasoning)
            } else {
                false
            }
        } catch (e: CancellationException) {
            throw e // session ended by the user — not an error
        } catch (e: Exception) {
            Log.e(TAG, "prompt failed", e)
            DiagLog.event("Session", "prompt failed ${DiagLog.describe(e)}")
            handleError(e.message ?: "Bilinmeyen hata")
            return true
        } finally {
            stopWaitingTone()
            processing.set(false)
        }
    }

    /** One reply of the model. No [toolCalls] and no [error]: its answer was shown and spoken. */
    private class ModelTurn(
        val toolCalls: List<ToolCall> = emptyList(),
        val reasoning: String? = null,
        /** Something was already said before the tool runs. */
        val phraseSpoken: Boolean = false,
        val error: String? = null
    )

    /**
     * Follows one reply as the model writes it: the text grows in the panel and the voice
     * starts with the first whole sentence. Returns when the answer has been heard, or the
     * user cut it; the model then stops writing too.
     *
     * @param announceTool speak a tool's fixed phrase as soon as its call shows up.
     * @param ifEmpty the answer when the model gave neither words nor a tool call.
     */
    private suspend fun streamTurn(events: Flow<StreamEvent>, announceTool: Boolean, ifEmpty: String): ModelTurn {
        val chatId = currentChatId
        val answer = WrittenAnswer()
        val speech = SpeechText()
        var error: String? = null
        var toolCalls: List<ToolCall> = emptyList()
        var reasoning: String? = null
        var toolSeen = false
        var phraseSpoken = false
        var kept = false
        var firstWordAt = 0L

        // Once: into the model's history and the saved chat
        fun keep() {
            if (kept || toolSeen || answer.written.isEmpty()) return
            kept = true
            conversation.addAssistantMessage(answer.written)
            chatId?.let { id -> runCatching { chatHistory.append(id, "assistant", answer.shown().ifBlank { answer.written }) } }
        }

        try {
            return coroutineScope {
                var voice: Deferred<Spoken>? = null
                lateinit var writing: Job
                fun say(sentences: String) {
                    if (sentences.isBlank()) return
                    speech.add(sentences)
                    if (voice == null) voice = async { speakAnswer(speech) { writing.cancel() } }
                }

                writing = launch(start = CoroutineStart.LAZY) {
                    var lastShownAt = 0L
                    events.collect { event ->
                        when {
                            event.error != null -> error = event.error

                            event.finishReason == "tool_calls" -> {
                                toolSeen = true
                                toolCalls = event.toolCalls.orEmpty().map { it.toToolCall() }
                                reasoning = event.reasoning
                            }

                            event.finishReason == "stop" -> Unit

                            // Early tool-call signal: speak the thinking phrase immediately,
                            // before the tool arguments finish streaming
                            event.toolCalls != null -> {
                                toolSeen = true
                                // Words before a tool call are not the answer
                                overlayDropAnswer()
                                val phrase = event.toolCalls.firstOrNull()?.name
                                    ?.let { toolRegistry.get(it)?.thinkingPhrase }
                                if (announceTool && voice == null && !phrase.isNullOrBlank()) {
                                    phraseSpoken = true
                                    overlayStatus(phrase)
                                    // A tool's fixed phrase: its audio is kept on the phone
                                    speakAsync(phrase, cache = true)
                                }
                            }

                            !event.contentDelta.isNullOrEmpty() && !toolSeen -> {
                                val sentences = answer.add(event.contentDelta)
                                val now = SystemClock.elapsedRealtime()
                                if (firstWordAt == 0L) firstWordAt = now
                                if (now - lastShownAt >= SHOW_EVERY_MS) {
                                    overlayAnswer(answer.shown(), first = lastShownAt == 0L)
                                    lastShownAt = now
                                }
                                sentences?.let { say(it) }
                            }
                        }
                    }
                }
                writing.start()
                writing.join()

                if (!writing.isCancelled) {
                    if (toolSeen) {
                        overlayDropAnswer()
                    } else {
                        if (answer.written.isEmpty() && error == null) answer.add(ifEmpty)
                        if (answer.written.isNotEmpty()) {
                            overlayAnswer(answer.shown().ifBlank { answer.written }, first = true)
                        }
                        // After an error only the sentences that arrived whole are read
                        if (error == null) say(answer.rest())
                    }
                }
                if (firstWordAt != 0L && !toolSeen) {
                    val took = SystemClock.elapsedRealtime() - firstWordAt
                    DiagLog.event("LLM", "answer ${if (writing.isCancelled) "cut" else "written"} in $took ms, ${answer.written.length} chars")
                }
                speech.close()
                overlayFinishAnswer()
                keep()

                val spoken = voice?.await()
                if (spoken != null) {
                    if (toolSeen) phraseSpoken = true
                    if (spoken.cut) {
                        // The user's words are the next request; a tool asked for meanwhile doesn't run
                        noteCut(spoken)
                        return@coroutineScope ModelTurn()
                    }
                }
                if (!toolSeen) stopWaitingTone()
                ModelTurn(toolCalls, reasoning, phraseSpoken, error)
            }
        } finally {
            // The session may end while the model writes: what the user saw stays in the chat
            keep()
        }
    }

    /**
     * Executes tool calls and feeds results back to the LLM. The follow-up
     * completion may request further tools (e.g. search_contacts → make_phone_call),
     * so this loops until a text answer arrives or MAX_TOOL_ROUNDS is hit.
     *
     * @return true when the conversation ended (end_conversation, media started or error).
     */
    private suspend fun runAgentLoop(
        initialToolCalls: List<ToolCall>,
        firstPhraseSpoken: Boolean,
        initialReasoning: String?
    ): Boolean {
        var toolCalls = initialToolCalls
        // deepseek-flash thinks by default and answers HTTP 400 to a tool follow-up
        // whose tool-call message lacks the reasoning that produced it
        var reasoning = initialReasoning
        var phraseSpoken = firstPhraseSpoken
        var round = 0

        while (round < MAX_TOOL_ROUNDS) {
            round++

            // end_conversation terminates the session instead of round-tripping
            val endCall = toolCalls.firstOrNull { it.function?.name == "end_conversation" }
            if (endCall != null) {
                val args = ToolParser.parseToolCallArguments(endCall.function?.arguments ?: "")
                finishConversation(EndConversationTool.farewellFrom(args))
                return true
            }

            conversation.addAssistantMessage(null, toolCalls, reasoning)
            val results = executeToolCalls(toolCalls, phraseSpoken)
            conversation.addMessages(ToolParser.buildToolCallMessages(toolCalls, results))

            // The user talked over the screen agent: their words are the next request, and
            // the tool result above tells the model where it stopped
            results.values.firstNotNullOfOrNull { it.interruptedBy }?.let { words ->
                bargedInText = words
                answerInterrupted = false // that cut is over; the next voice may play
                // Opening the app didn't end the session, the user is still talking to us
                uiHandedOff = false
                return false
            }

            // The video the user asked for is playing: get out of its way
            results.values.firstOrNull { it.endsSession }?.let { result ->
                conversation.addAssistantMessage(result.data)
                currentChatId?.let { id -> runCatching { chatHistory.append(id, "assistant", result.data) } }
                DiagLog.event("Session", "media playing, closing")
                OverlayService.hide(this)
                return true
            }

            // Tools whose result is the answer itself skip the extra LLM round
            directAnswer(toolCalls, results)?.let { answer ->
                conversation.addAssistantMessage(answer)
                showAndSpeak(answer)
                return false
            }

            overlayStatus("Cevap hazırlanıyor...")
            val turn = streamTurn(
                llm.streamFollowUp(conversation.getMessages(), toolRegistry.getDefinitions()),
                announceTool = false,
                ifEmpty = "İşlem tamamlandı."
            )
            if (turn.error != null) {
                handleError("Yapay zekâdan cevap alınamadı.")
                return true
            }
            if (turn.toolCalls.isEmpty()) return false
            toolCalls = turn.toolCalls
            reasoning = turn.reasoning
            phraseSpoken = turn.phraseSpoken // each round announces its own first tool
        }
        handleError("İşlem çok fazla adım gerektirdi ve yarıda kesildi.")
        return true
    }

    /**
     * The spoken answer when every call of the round returned [ToolResult.speakDirectly],
     * else null. The history stays valid: assistant(tool_calls) → tool → assistant(text),
     * the same shape as a normal final answer.
     */
    private fun directAnswer(toolCalls: List<ToolCall>, results: Map<String, ToolResult>): String? {
        val callResults = toolCalls.map { call -> call.id?.let { results[it] } ?: return null }
        if (callResults.isEmpty() || callResults.any { !it.speakDirectly }) return null
        return callResults
            .map { r -> if (r.success) r.data else (r.error ?: r.data) }
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { null }
    }

    // ==================================================================
    // Tool execution
    // ==================================================================

    private suspend fun executeToolCalls(
        toolCalls: List<ToolCall>,
        phraseAlreadySpoken: Boolean
    ): Map<String, ToolResult> {
        var spoke = phraseAlreadySpoken
        val results = mutableMapOf<String, ToolResult>()

        for (call in toolCalls) {
            val callId = call.id ?: continue
            val fn = call.function ?: continue
            val tool = toolRegistry.get(fn.name) ?: continue
            val args = ToolParser.parseToolCallArguments(fn.arguments)

            // Dynamic thinking phrase — spoken aloud and shown in overlay/notification
            if (!spoke) {
                tool.dynamicThinkingPhrase(args)?.takeIf { it.isNotBlank() }?.let { phrase ->
                    spoke = true
                    overlayStatus(phrase)
                    // Unchanged by the arguments: the tool's fixed phrase, kept on the phone
                    speakAsync(phrase, cache = phrase == tool.thinkingPhrase)
                }
            }

            // An app opened on the lock screen stays hidden behind it: unlock first,
            // or tell the user to (PIN/pattern) and skip the call if it stays locked
            if (tool.needsUnlockedScreen(args)) {
                waitingPaused = true
                val blocked = try {
                    ScreenUnlock.ensure(this)
                } finally {
                    waitingPaused = false
                }
                if (blocked != null) {
                    results[callId] = ToolResult(false, "", error = blocked, speakDirectly = true)
                    continue
                }
            }

            // Calls/messages take over the screen and audio — let the spoken
            // announcement finish first so it isn't cut off by the dialer/SMS UI.
            if (tool.waitForSpeech) awaitPhrase()

            // Lookups keep the waiting sound; tools that speak, guide or open an app don't
            waitingPaused = !tool.waitingTone
            toolInProgress = true
            val toolStart = SystemClock.elapsedRealtime()
            results[callId] = try {
                withTimeoutOrNull(tool.timeoutMs) { tool.execute(args) }
                    ?: ToolResult(false, "", error = "İşlem zaman aşımına uğradı.").also {
                        Log.w(TAG, "tool ${fn.name} timed out")
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToolResult(false, "", error = e.message ?: "Araç çalıştırma hatası")
            } finally {
                toolInProgress = false
                waitingPaused = false
                lastToolFinishedAt = SystemClock.elapsedRealtime()
                val took = lastToolFinishedAt - toolStart
                if (took >= 1_000L) DiagLog.event("Tool", "${fn.name} $took ms")
            }
            if (tool.successEarcon && results[callId]?.success == true) {
                earcons.play(Earcons.Sound.SUCCESS)
                Haptics.success(this)
            }
        }
        return results
    }

    // ==================================================================
    // ask_user — separate STT for clarification
    // ==================================================================

    private suspend fun askUser(question: String): String? {
        stopWaitingTone()
        val clean = sanitizeForSpeech(question).ifBlank { question.trim() }
        if (PermissionsHelper.hasOverlay(this)) OverlayService.showMessage(this, clean)
        answerInterrupted = false
        awaitPhrase() // don't talk over a still-playing status phrase
        val spoken = speakWithBargeIn(SpeechText.of(clean))
        // Answered while the question was still being read out
        spoken.userText?.let { early ->
            overlayUser(early)
            if (processing.get()) {
                VoiceActivity.set(VoiceActivity.Phase.THINKING)
                startWaitingTone()
            }
            return early
        }

        // Reset the main turn's listening flag so listenForPendingAnswer()
        // can acquire it for the clarification prompt.
        listening.set(false)

        val answer = withTimeoutOrNull(ASK_USER_TIMEOUT_MS) {
            suspendCancellableCoroutine<String?> { cont ->
                pendingQuestion = cont
                cont.invokeOnCancellation { if (pendingQuestion === cont) pendingQuestion = null }
                pendingListenJob = serviceScope.launch { listenForPendingAnswer() }
            }
        }
        pendingQuestion = null
        // The request goes on (tool, model): waiting again until the answer is spoken
        if (processing.get()) {
            VoiceActivity.set(VoiceActivity.Phase.THINKING)
            startWaitingTone()
        }
        return answer
    }

    private suspend fun listenForPendingAnswer() {
        if (!listening.compareAndSet(false, true)) return
        try {
            startListeningFeedback("Cevabını dinliyorum...")
            val text = transcribe(onPartial = null)
            listenEnded(text)
            if (!text.isNullOrBlank()) overlayUser(text)
            val cont = pendingQuestion
            pendingQuestion = null
            if (cont != null && cont.isActive) {
                cont.resume(value = text, onCancellation = null)
            }
        } finally {
            listening.set(false)
        }
    }

    // ==================================================================
    // Speech
    // ==================================================================

    /**
     * Speaks [text] with EMA, or with Android's voice when EMA can't (model not loaded, a
     * runtime error). After such a failure the session stays on Android's voice so the two
     * don't alternate. Text that isn't Turkish is read by Android's voice without that hold.
     * [cache]: a fixed phrase whose audio is kept on the phone after its first playback.
     */
    private suspend fun speak(text: String, cache: Boolean = false) {
        if (text.isNotBlank()) speak(SpeechText.of(text), if (cache) text else null)
    }

    /** Speaks [source], which may still be growing. [phrase]: the fixed phrase it is, if any. */
    private suspend fun speak(source: SpeechText, phrase: String? = null) {
        if (!secureStore.voiceResponseEnabled) return
        VoiceActivity.set(VoiceActivity.Phase.SPEAKING)
        coroutineScope {
            val timedOut = AtomicBoolean(false)
            // A TTS engine can silently drop an utterance or stall;
            // stopping playback unblocks both engines so the session moves on.
            // The time starts over whenever more text arrives.
            val watchdog = launch {
                source.state.collectLatest {
                    val budgetMs = (SPEAK_BASE_MS + it.text.length * SPEAK_PER_CHAR_MS).coerceAtMost(SPEAK_MAX_MS)
                    delay(budgetMs)
                    timedOut.set(true)
                    Log.w(TAG, "speak watchdog fired after ${budgetMs}ms")
                    runCatching { emaTts.stop() }
                    runCatching { androidTts.stop() }
                }
            }
            try {
                val forcedAndroid = BuildConfig.TEST_HOOKS && debugTtsMode == SPEECH_MODE_ANDROID
                val outcome = if (emaUsable() || (phrase != null && !forcedAndroid && emaTts.hasCached(phrase))) {
                    emaTts.speak(source, phrase)
                } else {
                    EmaTts.Outcome.FAILED
                }
                if (outcome == EmaTts.Outcome.NOT_TURKISH && !timedOut.get() && !answerInterrupted) {
                    speakOnAndroid(source) { timedOut.get() }
                } else if (outcome == EmaTts.Outcome.FAILED && !timedOut.get() && !answerInterrupted) {
                    if (!ttsOnDevice && emaUsable()) {
                        ttsOnDevice = true
                        emaDownUntil = SystemClock.elapsedRealtime() + FALLBACK_HOLD_MS
                        DiagLog.event("Speech", "TTS fallback android")
                    }
                    speakOnAndroid(source) { timedOut.get() }
                }
            } finally {
                watchdog.cancel()
                if (VoiceActivity.phase.value == VoiceActivity.Phase.SPEAKING) {
                    VoiceActivity.set(if (processing.get()) VoiceActivity.Phase.THINKING else VoiceActivity.Phase.IDLE)
                }
            }
        }
    }

    /** Android's voice from the start of [source], going on as more arrives until it is stopped. */
    private suspend fun speakOnAndroid(source: SpeechText, timedOut: () -> Boolean) {
        var read = 0
        while (!answerInterrupted && !timedOut()) {
            val text = source.next(read) ?: return
            read += text.length
            if (!androidTts.speak(text)) return
        }
    }

    private fun speakAsync(text: String, cache: Boolean = false) {
        phraseJob = serviceScope.launch { speak(text, cache) }
    }

    /** Lets an in-flight status phrase finish before audible/disruptive steps. */
    private suspend fun awaitPhrase() {
        phraseJob?.join()
        phraseJob = null
    }

    private suspend fun showAndSpeak(text: String) {
        stopWaitingTone()
        val clean = sanitizeForSpeech(text).ifBlank { text }
        overlayAssistant(clean)
        currentChatId?.let { id -> runCatching { chatHistory.append(id, "assistant", clean) } }
        val spoken = speakAnswer(SpeechText.of(clean)) { }
        if (spoken.cut) noteCut(spoken)
    }

    /** Speaks the final answer; [onCut] runs the moment the user starts talking over it. */
    private suspend fun speakAnswer(speech: SpeechText, onCut: () -> Unit): Spoken {
        stopWaitingTone()
        answerInterrupted = false
        answerSpeaking = true
        val spoken = try {
            awaitPhrase()
            speakWithBargeIn(speech, onCut)
        } finally {
            answerSpeaking = false
        }
        if (spoken.cut) onCut() // cut with the assist gesture
        return spoken
    }

    private suspend fun noteCut(spoken: Spoken) {
        lastAnswerCutShort = true
        bargedInText = spoken.userText
        // Don't let the "listening" chime follow the cut-off voice too closely
        if (spoken.userText == null) delay(INTERRUPT_SETTLE_MS)
    }

    private class Spoken(val cut: Boolean, val userText: String?)

    /**
     * Speaks [speech] while the microphone listens for the user talking over it
     * (barge-in), e.g. "birinciyi aç" while YouTube options are still being read
     * out. The recognizer's transcripts are compared with it so the voice
     * coming back through the microphone doesn't count ([EchoFilter]). When the
     * user cuts in, the voice stops and their words become the result.
     */
    private suspend fun speakWithBargeIn(speech: SpeechText, onCut: () -> Unit = {}): Spoken {
        try {
            // Cut (assist gesture) while the status phrase before it still played
            if (answerInterrupted) return Spoken(true, null)
            if (!bargeInUsable()) {
                speak(speech)
                return Spoken(answerInterrupted, null)
            }
            return coroutineScope {
                val bargedIn = AtomicBoolean(false)
                val echo = EchoFilter("")
                // The answer may still be growing: every word given to the voice can come back
                val growing = launch { speech.state.collect { echo.update(it.text) } }
                val listener = async {
                    // Short answers end before anyone could cut in
                    if (!speech.reaches(BARGE_IN_MIN_CHARS)) return@async null
                    echo.update(speech.state.value.text)
                    localStt.listen(
                        onPartial = { partial -> overlayUserPartial(partial) },
                        onSpeechEnd = { speechEnded() },
                        echo = echo,
                        onBargeIn = {
                            bargedIn.set(true)
                            cutVoice("barge-in")
                            onCut()
                            // The user is already talking: no start chime, but the end chime will play
                            listenEndPlayed = false
                            VoiceActivity.set(VoiceActivity.Phase.LISTENING)
                            overlayStatus("Dinliyorum...")
                            Haptics.listenStart(this@AssistantForegroundService)
                        }
                    )
                }
                speak(speech)
                growing.cancel()
                if (!bargedIn.get()) {
                    listener.cancel()
                    return@coroutineScope Spoken(answerInterrupted, null)
                }
                // The voice is already cut: a failed listen must not end the session,
                // the main loop then simply listens again
                val result = try {
                    listener.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "barge-in listen failed", e)
                    DiagLog.event("Speech", "barge-in listen failed ${DiagLog.describe(e)}")
                    null
                }
                if (result != null && result !is SttResult.Final) {
                    DiagLog.event("Speech", "barge-in listen ended ${result.javaClass.simpleName}")
                }
                val heard = (result as? SttResult.Final)?.text?.takeIf { it.isNotBlank() }
                if (heard == null) listenEnded(null)
                Spoken(true, heard)
            }
        } finally {
            // Only this speech may skip the on-device fallback
            answerInterrupted = false
        }
    }

    /** The user talking over the screen agent, see [AgentBargeIn]. */
    private val agentBargeInHooks = object : AgentBargeIn.Hooks {
        override fun usable() = sttUsable() && PermissionsHelper.hasMicrophone(this@AssistantForegroundService)

        // The agent works without a sound of its own, so any music is another app's
        override fun mediaPlaying() =
            (getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.isMusicActive == true

        override suspend fun listen(echo: EchoFilter, onTalking: () -> Unit) = localStt.listen(
            onPartial = { },
            onSpeechEnd = { speechEnded() },
            echo = echo,
            onBargeIn = onTalking
        )

        override fun onTalking() {
            cutVoice("agent barge-in")
            listenEndPlayed = false
            VoiceActivity.set(VoiceActivity.Phase.LISTENING)
            Haptics.listenStart(this@AssistantForegroundService)
        }

        override fun onFalseAlarm() {
            DiagLog.event("Speech", "agent barge-in: nothing understood, going on")
            answerInterrupted = false
            VoiceActivity.set(VoiceActivity.Phase.THINKING)
        }

        override fun now() = SystemClock.elapsedRealtime()
    }

    /** Android's recognizer can't run beside the voice. */
    private fun bargeInUsable(): Boolean =
        secureStore.voiceResponseEnabled &&
            sttUsable() && PermissionsHelper.hasMicrophone(this)

    /**
     * Cuts the answer being read out with the assist gesture. The session then
     * listens as after any answer, keeping the conversation. Returns false when
     * no answer is being spoken.
     */
    private fun interruptAnswer(): Boolean {
        if (!answerSpeaking || currentSessionJob?.isActive != true) return false
        cutVoice("trigger")
        return true
    }

    private fun cutVoice(why: String) {
        answerInterrupted = true
        DiagLog.event("Speech", "voice cut by user ($why)")
        stopVoices()
        // A stop that lands just before the voice starts its response is reset by it:
        // stop again once it has started
        serviceScope.launch {
            repeat(3) {
                delay(250)
                if (answerInterrupted) stopVoices()
            }
        }
    }

    private fun stopVoices() {
        runCatching { emaTts.stop() }
        runCatching { androidTts.stop() }
    }

    // ==================================================================
    // Session lifecycle
    // ==================================================================

    private fun isEndPhrase(text: String): Boolean {
        val t = text.lowercase(Locale("tr", "TR")).trim().trimEnd('.', '!', ',', '?')
        val farewells = listOf(
            "görüşürüz", "görüşmeyi sonlandır", "görüşmeyi bitir", "görüşmeyi kapat",
            "hoşça kal", "hoşçakal", "teşekkürler görüşürüz"
        )
        // Only on their own: "müziği kapat", "feneri kapat", "yarım saat sonra kapat"
        // and "zamanlayıcıyı iptal et" are commands for the model, not goodbyes
        val bareCommands = listOf("iptal", "iptal et", "boşver", "boş ver", "tamam teşekkürler", "kapat")
        return (farewells + bareCommands).any { t == it } ||
            (t.length <= 25 && farewells.any { t.contains(it) })
    }

    /** @param farewell spoken goodbye; null when the reply was already spoken. */
    private suspend fun finishConversation(farewell: String?) {
        stopWaitingTone()
        conversation.clear()
        if (farewell != null) {
            val clean = sanitizeForSpeech(farewell).ifBlank { "Görüşürüz!" }
            overlayAssistant(clean)
            currentChatId?.let { id ->
                runCatching { chatHistory.append(id, "assistant", clean) }
            }
            awaitPhrase()
            speak(clean)
        }
        OverlayService.hide(this)
        updateNotification(computeStatusText())
    }

    private fun isThanksOnly(text: String): Boolean {
        val t = text.lowercase(Locale("tr", "TR")).replace(Regex("[^\\p{L} ]"), " ").replace(Regex("\\s+"), " ").trim()
        return t in setOf(
            "teşekkürler", "teşekkür ederim", "çok teşekkürler", "çok teşekkür ederim", "sağ ol", "sağol",
            "çok sağ ol", "sağ olun", "eyvallah", "tamam teşekkürler", "tamam sağ ol", "teşekkürler sağ ol",
            "eline sağlık", "tamam teşekkür ederim"
        )
    }

    private fun endCurrentSession() {
        agentBargeIn?.stop()
        agentBargeIn = null
        stopWaitingTone()
        abandonAudioFocus()
        currentSessionJob?.cancel()
        currentSessionJob = null
        phraseJob?.cancel()
        phraseJob = null
        pendingQuestion?.let { if (it.isActive) it.cancel() }
        pendingQuestion = null
        // The answer listener runs outside the session job; it must not keep the mic
        pendingListenJob?.cancel()
        pendingListenJob = null
        runCatching { emaTts.stop() }
        runCatching { androidTts.stop() }
        listening.set(false)
        processing.set(false)
        sessionActive = false
        answerSpeaking = false
        bargedInText = null
        LastPhoto.clear()
        conversation.clear()
        currentChatId = null
        OverlayService.hide(this)
        OverlayAnchor.hide()
        updateNotification(computeStatusText())
    }

    // ==================================================================
    // Output / UI
    // ==================================================================

    private fun overlayUser(text: String) {
        if (PermissionsHelper.hasOverlay(this)) OverlayService.showUserMessage(this, text)
    }

    private fun overlayUserPartial(text: String) {
        if (PermissionsHelper.hasOverlay(this)) OverlayService.showUserPartial(this, text)
    }

    private fun overlayAssistant(text: String) {
        if (PermissionsHelper.hasOverlay(this)) OverlayService.showMessage(this, text)
    }

    private fun overlayAnswer(text: String, first: Boolean) {
        if (PermissionsHelper.hasOverlay(this)) OverlayService.showAnswer(this, text, first)
    }

    private fun overlayFinishAnswer() = OverlayService.finishAnswer()

    private fun overlayDropAnswer() = OverlayService.dropAnswer()

    private fun overlayStatus(text: String) {
        if (PermissionsHelper.hasOverlay(this)) OverlayService.showStatus(this, text)
    }

    private fun sanitizeForSpeech(text: String): String = WrittenAnswer.clean(text)

    private suspend fun handleError(message: String) {
        stopWaitingTone()
        hadError = true
        // Error strings come from code and HTTP status lines, cut short to keep content out
        DiagLog.event("Session", "error shown: ${message.take(120)}")
        earcons.play(Earcons.Sound.ERROR)
        Haptics.error(this)
        // No language model has credit left: say that, not a generic error
        val noCredit = LlmSetup.outOfCredit(secureStore)
        if (noCredit) creditPending.clear()
        val detail = if (noCredit) CreditWatch.NO_ANSWER else "Bir sorun oluştu: $message"
        if (PermissionsHelper.hasOverlay(this)) {
            OverlayService.showMessage(this, detail)
        } else {
            updateNotification(detail.take(240))
        }
        // A refused key or a missing model is for the user to mend, so it is said out loud
        val spoken = when {
            noCredit -> CreditWatch.NO_ANSWER
            message.startsWith("Anahtar kabul edilmedi") ->
                "Yapay zekâ anahtarı kabul edilmedi. deepAssist ayarlarından kontrol edilmesi gerekiyor."
            message.startsWith("Model bulunamadı") ->
                "Seçilen yapay zekâ modeli bulunamadı. deepAssist ayarlarından başka bir model seçilmesi gerekiyor."
            else -> "Üzgünüm, bir sorun oluştu."
        }
        speakAsync(spoken, cache = true)
    }

    /**
     * Tells the user, once every [CreditWatch.WARN_EVERY_MS] per account, that a paid account ran
     * out of credit and the assistant is going on with a backup.
     */
    private suspend fun speakCreditWarnings() {
        if (creditPending.isEmpty()) return
        val prefs = getSharedPreferences("credit_warnings", MODE_PRIVATE)
        for (account in creditPending.toList()) {
            creditPending.remove(account)
            val key = "warned_${account.name}"
            if (!CreditWatch.warningDue(prefs.getLong(key, 0L))) continue
            prefs.edit().putLong(key, System.currentTimeMillis()).apply()
            val warning = CreditWatch.warning(account)
            DiagLog.event("Session", "credit warning spoken: $account")
            overlayAssistant(warning)
            speak(warning, cache = true)
        }
    }

    // ==================================================================
    // Audio focus — pause music/podcasts during the session
    // ==================================================================

    private fun requestAudioFocus() {
        if (audioFocusGranted) return
        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val listener = AudioManager.OnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        // Permanent loss (e.g. incoming call) — end the session. While the
                        // screen agent works, the loss is an app it opened starting audio.
                        if (!ScreenAgent.running) endCurrentSession()
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        // Temporary loss (notification sound, navigation prompt)
                        runCatching { emaTts.stop() }
                        runCatching { androidTts.stop() }
                    }
                    else -> Unit
                }
            }
            val result = am.requestAudioFocus(
                listener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            )
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                audioFocusListener = listener // only save on success — no leak
                audioFocusGranted = true
            }
        }
    }

    private fun abandonAudioFocus() {
        val wasGranted = audioFocusGranted
        audioFocusGranted = false
        val listener = audioFocusListener
        audioFocusListener = null
        if (!wasGranted || listener == null) return
        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.abandonAudioFocus(listener)
        }
    }

    // ==================================================================
    // Listening feedback
    // ==================================================================

    private fun startListeningFeedback(text: String) {
        listenEndPlayed = false
        if (PermissionsHelper.hasOverlay(this)) OverlayService.showListening(this, text)
        VoiceActivity.set(VoiceActivity.Phase.LISTENING)
        Haptics.listenStart(this)
        // Android's recognizer (the fallback) plays its own start sound
        if (sttUsable()) earcon(open = true)
    }

    private fun earcon(open: Boolean) {
        earcons.play(if (open) Earcons.Sound.LISTEN_START else Earcons.Sound.LISTEN_END)
    }

    /**
     * A soft note every [WAIT_TONE_INTERVAL_MS] from the end of the request until the
     * answer is spoken, so the user knows the assistant is still working. Silent while
     * anything speaks (status phrase, tool speech) and while a tool other than a
     * lookup runs ([Tool.waitingTone]).
     */
    private fun startWaitingTone() {
        if (waitingJob?.isActive == true) return
        // waitingPaused stays as it is: a tool that asked a question may still be running
        waitingJob = serviceScope.launch {
            delay(WAIT_TONE_FIRST_MS) // after the "listening ended" chime
            while (isActive) {
                if (!waitingPaused && VoiceActivity.phase.value == VoiceActivity.Phase.THINKING) {
                    earcons.play(Earcons.Sound.WAIT, WAIT_TONE_VOLUME)
                }
                delay(WAIT_TONE_INTERVAL_MS)
            }
        }
    }

    private fun stopWaitingTone() {
        waitingJob?.cancel()
        waitingJob = null
    }

    // ==================================================================
    // Notification
    // ==================================================================

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "deepAssist Asistan",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "deepAssist arka plan asistan servisi"
            setShowBadge(false)
        }
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
    }

    private fun notifyStartupStatus() {
        runCatching { MessageListenerService.rebindIfNeeded(this) }
        startForegroundCompat(buildNotification(computeStatusText()))
    }

    private fun computeStatusText(): String {
        val missing = mutableListOf<String>()
        if (!secureStore.hasLlmKey()) missing.add("yapay zekâ anahtarı")
        if (!PermissionsHelper.hasMicrophone(this)) missing.add("mikrofon izni")
        if (!PermissionsHelper.hasOverlay(this)) missing.add("ekran üstü izni")
        if (!PermissionsHelper.isAccessibilityEnabled(this)) {
            missing.add("erişilebilirlik servisi")
        } else if (AccessibilitySvc.isStalled(this)) {
            missing.add("erişilebilirlik servisi durdu, ayarlardan kapatıp açın")
        }
        if (!PermissionsHelper.isNotificationListenerEnabled(this)) missing.add("bildirim erişimi")
        return if (missing.isEmpty()) READY_TEXT else "Eksik: ${missing.joinToString(", ")}"
    }

    /**
     * Never throws. A failed startForeground used to crash onCreate, and every crash
     * also knocks out the accessibility service (power gesture) until it is toggled.
     * Android 14+ uses specialUse: dataSync is capped at 6 h/day on Android 15, and the
     * always-on service crashed daily when the cap ran out. The microphone type is
     * tried first and dropped when Android refuses it from the background.
     */
    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT < 29) {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
                .onFailure { DiagLog.event("Service", "startForeground failed ${DiagLog.describe(it)}") }
            return
        }
        val base = if (Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        val attempts = if (Build.VERSION.SDK_INT >= 30 && PermissionsHelper.hasMicrophone(this)) {
            listOf(base or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, base)
        } else {
            listOf(base)
        }
        for (type in attempts) {
            try {
                startForeground(NOTIFICATION_ID, notification, type)
                if (type != lastFgsType) {
                    lastFgsType = type
                    DiagLog.event("Service", "foreground type=0x${Integer.toHexString(type)}")
                }
                return
            } catch (e: Exception) {
                Log.w(TAG, "startForeground type=0x${Integer.toHexString(type)} failed", e)
                DiagLog.event("Service", "startForeground 0x${Integer.toHexString(type)} failed ${DiagLog.describe(e)}")
            }
        }
    }

    /** Safety net: only time-limited types (dataSync on Android 15) get here. Stop instead of crashing. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        DiagLog.event("Service", "onTimeout type=0x${Integer.toHexString(fgsType)}")
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    /**
     * The power gesture lives in the accessibility service. When it is off or has
     * stalled (Android doesn't rebind a crashed one) only the long-press still works,
     * so tell the user once in a while — the helper has to toggle it in Settings.
     */
    /** Gives a just-launched panel a moment to come up; never waits long. */
    private suspend fun awaitPanel() {
        val deadline = SystemClock.elapsedRealtime() + PANEL_WAIT_MS
        while (!SessionActivity.isShowing() && SystemClock.elapsedRealtime() < deadline) {
            delay(50)
        }
    }

    private suspend fun warnIfPowerTriggerBroken() {
        val broken = !PermissionsHelper.isAccessibilityEnabled(this) || AccessibilitySvc.isStalled(this)
        if (!broken) return
        val prefs = getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_A11Y_WARNED_AT, 0L) < A11Y_WARN_INTERVAL_MS) return
        prefs.edit().putLong(KEY_A11Y_WARNED_AT, now).apply()
        DiagLog.event("Session", "spoke accessibility warning")
        speak(
            "Bilgin olsun, güç tuşuyla açma şu an çalışmıyor. Bir yakının telefonun " +
                "erişilebilirlik ayarlarında deepAssist'i kapatıp tekrar açmalı."
        )
    }

    /**
     * Android requires one while the service runs. It stays the same line all day: what the
     * assistant is doing or saying belongs on the panel, not in the notification shade.
     */
    private fun buildNotification(text: String): Notification {
        val tapIntent = PendingIntent.getForegroundService(
            this, 0,
            Intent(this, AssistantForegroundService::class.java)
                .apply { action = ACTION_TAP_TRIGGER },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val settingsIntent = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (text == READY_TEXT) text else "deepAssist")
            .apply {
                // Android writes the app's name above it anyway
                if (text != READY_TEXT) setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            }
            .setContentIntent(tapIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setColor(getColor(R.color.ic_launcher_background))
            .addAction(
                Notification.Action.Builder(null, "Uygulamayı aç", settingsIntent).build()
            )
            .build()
    }

    private fun updateNotification(text: String) {
        runCatching {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    // ==================================================================
    // Wake lock
    // ==================================================================

    private fun acquireWakeLock(): PowerManager.WakeLock? = runCatching {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "deepassist:trigger").apply {
            setReferenceCounted(false)
            acquire(180_000L)
        }
    }.getOrNull()

    // ==================================================================
    // Lifecycle
    // ==================================================================

    override fun onDestroy() {
        DiagLog.event("Service", "onDestroy")
        CreditWatch.listener = null
        AccessibilitySvc.onPowerKeyDetected = null
        AccessibilitySvc.onStateChanged = null
        screenOffReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenOffReceiver = null
        pendingQuestion?.let { if (it.isActive) it.cancel() }
        pendingQuestion = null
        runCatching { emaTts.stop() }
        runCatching { androidTts.stop() }
        runCatching { androidTts.shutdown() }
        earcons.release()
        serviceScope.cancel()
        tinyAsr.release()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The phone is short of memory: the recognizer is quick to load again
        if (level >= TRIM_MEMORY_BACKGROUND && !sessionActive) {
            tinyAsr.release()
            serviceScope.launch {
                emaTts.release()
                tinyAsr.purgeMemory()
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "assistant"
        private const val NO_KEY = "Yapay zekâ anahtarı girilmemiş, cevap veremiyorum. deepAssist uygulamasında ayarları açıp " +
            "yapay zekâ bölümünden anahtar girilmesi gerekiyor."
        const val NOTIFICATION_ID = 1001

        const val ACTION_VOICE_TRIGGER = "com.deepassist.VOICE_TRIGGER"
        const val ACTION_POWER_TRIGGER = "com.deepassist.POWER_TRIGGER"
        const val ACTION_TAP_TRIGGER = "com.deepassist.TAP_TRIGGER"
        const val ACTION_END_SESSION = "com.deepassist.END_SESSION"
        const val ACTION_STOP = "com.deepassist.STOP"
        const val ACTION_DEBUG_PROMPT = "com.deepassist.DEBUG_PROMPT"
        const val EXTRA_DEBUG_TEXT = "text"
        const val EXTRA_RESUME_CHAT_ID = "resume_chat_id"

        const val SPEECH_MODE_AUTO = "auto"
        const val SPEECH_MODE_ANDROID = "android"

        /** Debug builds: "android" uses Android's recognizer / voice even when ours work. */
        @Volatile
        var debugSttMode = SPEECH_MODE_AUTO

        @Volatile
        var debugTtsMode = SPEECH_MODE_AUTO

        /** Debug builds: recordings heard instead of the microphone; null for the real one. */
        @Volatile
        var debugMicrophone: (() -> Microphone?)? = null

        private const val TAG = "AssistantFgs"

        /** Leave hints this soon after a tool ran are that tool opening an app. */
        private const val TOOL_HANDOFF_WINDOW_MS = 3_000L

        @Volatile
        var toolInProgress = false

        @Volatile
        private var lastToolFinishedAt = 0L

        /** True from a trigger until that session ends — the panel's launch fallback checks it. */
        @Volatile
        var sessionActive = false

        /** The microphone is closed between conversations, and the notification must not claim otherwise. */
        private const val READY_TEXT = "Konuşmak için dokun"

        private const val STATE_PREFS = "deepassist_state"
        private const val KEY_A11Y_WARNED_AT = "a11y_warned_at"
        private const val A11Y_WARN_INTERVAL_MS = 6 * 60 * 60 * 1000L
        private const val PANEL_WAIT_MS = 600L

        /** Framing cues use the fast on-device voice; quieter so they don't startle. */
        private const val CUE_VOLUME = 0.6f

        /** Set by SessionActivity when an app opened by a tool took over the screen. */
        @Volatile
        var uiHandedOff = false

        /** True while a tool runs or just finished — its activity launch isn't the user leaving. */
        fun isToolHandoff(): Boolean =
            toolInProgress || SystemClock.elapsedRealtime() - lastToolFinishedAt < TOOL_HANDOFF_WINDOW_MS

        fun resumeChat(context: Context, chatId: String) {
            runCatching {
                context.startForegroundService(
                    Intent(context, AssistantForegroundService::class.java)
                        .apply {
                            action = ACTION_VOICE_TRIGGER
                            putExtra(EXTRA_RESUME_CHAT_ID, chatId)
                        }
                )
            }
        }

        private const val MAX_TOOL_ROUNDS = 6
        private const val MAX_CONVERSATION_TURNS = 50
        /** Longer than the longest listen: a message may be dictated as an answer. */
        private const val ASK_USER_TIMEOUT_MS = 60_000L

        /** The recognizer stays loaded this long after a session, for the next one. */
        private const val MODELS_KEEP_MS = 2 * 60 * 1000L

        /** After a STT / EMA failure, the next sessions start on Android's for this long. */
        private const val FALLBACK_HOLD_MS = 2 * 60 * 1000L

        private const val PREVIOUS_SESSION_JOIN_MS = 2_000L
        /** A streamed answer is redrawn at most this often. */
        private const val SHOW_EVERY_MS = 80L
        /** Answers shorter than this are not listened over (barge-in). */
        private const val BARGE_IN_MIN_CHARS = 60

        /** Pause between a cut-off answer and the "listening" chime. */
        private const val INTERRUPT_SETTLE_MS = 250L
        private const val WAIT_TONE_FIRST_MS = 700L
        private const val WAIT_TONE_INTERVAL_MS = 2_500L
        private const val WAIT_TONE_VOLUME = 0.5f
        private const val SPEAK_BASE_MS = 8_000L
        private const val SPEAK_PER_CHAR_MS = 90L
        private const val SPEAK_MAX_MS = 300_000L

        /** Timestamp (elapsedRealtime) of the last screen-off-initiated session end.
         *  Used by AccessibilitySvc to avoid immediately restarting a session after
         *  the user pressed power to end it. */
        @Volatile
        var lastScreenOffEndAt: Long = 0L

        fun start(context: Context) {
            runCatching {
                context.startForegroundService(
                    Intent(context, AssistantForegroundService::class.java))
            }
        }

        /** @return false when Android refused to start the service (e.g. from the background). */
        fun trigger(context: Context, action: String): Boolean =
            runCatching {
                context.startForegroundService(
                    Intent(context, AssistantForegroundService::class.java)
                        .apply { this.action = action }
                )
            }.onFailure {
                Log.w(TAG, "trigger $action failed", it)
                DiagLog.event("Trigger", "${action.substringAfterLast('.')} start failed ${DiagLog.describe(it)}")
            }.isSuccess

        fun endSession(context: Context) {
            trigger(context, ACTION_END_SESSION)
        }
    }
}
