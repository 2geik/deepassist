package com.deepassist.agent

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.deepassist.service.AssistantForegroundService
import com.deepassist.service.VoiceActivity
import com.deepassist.ui.AgentPill
import com.deepassist.ui.theme.DeepAssistTheme
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Everything the assistant shows while it is in another app: the light at the screen's edges
 * ([EdgeGlow]), what it touches ([TouchMarks]) and the shrunken panel at the side ([AgentPill]).
 *
 * For people only: [ScreenReader] skips these windows and [unseen] takes them off for a
 * screenshot, so the model always gets the bare screen. The agent works the same without them.
 *
 * The windows stay up, at one size, for the whole run: adding, removing or resizing one
 * counts as UI activity and slows down [PanelControl.awaitQuiet].
 */
class AgentOverlay(private val service: AccessibilityService) {

    private val windows = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private val caption = MutableStateFlow(StepCaption.START)

    private var stage: FrameLayout? = null
    private var glow: EdgeGlow? = null
    private var marks: TouchMarks? = null
    private var pill: Pill? = null

    suspend fun attach(firstCaption: String = StepCaption.START) = withContext(Dispatchers.Main) {
        if (stage != null) return@withContext
        caption.value = firstCaption
        val light = EdgeGlow(service).apply { alpha = 0f }
        val touches = TouchMarks(service)
        val root = FrameLayout(service).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(light)
            addView(touches)
        }
        if (add(root, stageParams())) {
            stage = root
            glow = light
            marks = touches
            light.animate().alpha(1f).setDuration(600)
        }
        val side = Pill()
        if (add(side.view, side.params)) pill = side else side.end()
    }

    /** Also runs when the agent was cancelled; otherwise the windows would stay behind. */
    suspend fun detach() = withContext(NonCancellable + Dispatchers.Main) {
        val leaving = listOfNotNull<View>(stage, pill?.view)
        val side = pill
        glow?.animate()?.alpha(0f)?.setDuration(FADE_OUT_MS)
        marks?.clear()
        side?.leaving?.value = true
        stage = null
        glow = null
        marks = null
        pill = null
        leaving.firstOrNull()?.postDelayed({
            leaving.forEach { runCatching { windows.removeViewImmediate(it) } }
            side?.end()
        }, FADE_OUT_MS)
        Unit
    }

    /** Tells whoever watches what is being done, said or asked. */
    fun tell(text: String) {
        if (text.isNotBlank()) caption.value = text
    }

    suspend fun tap(bounds: Rect) = withContext(Dispatchers.Main) { marks?.tap(bounds) ?: Unit }

    suspend fun swipe(line: SwipeLine) = withContext(Dispatchers.Main) { marks?.swipe(line) ?: Unit }

    /** Runs [block] (a screenshot) while nothing of ours is on screen. */
    suspend fun <T> unseen(block: suspend () -> T): T {
        withContext(Dispatchers.Main) {
            marks?.clear()
            val views = listOfNotNull<View>(stage, pill?.view)
            views.forEach {
                it.animate().cancel()
                it.alpha = 0f
            }
            views.forEach { drawn(it) }
            // Drawn is not yet on the display: give the compositor two frames
            if (views.isNotEmpty()) delay(40)
        }
        try {
            return block()
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                listOfNotNull<View>(stage, pill?.view).forEach { it.animate().alpha(1f).setDuration(350) }
            }
        }
    }

    /**
     * Runs [gesture] so that it reaches the app even where the pill lies over it: a gesture
     * lands on whatever is on top, ours included.
     */
    suspend fun <T> letThrough(path: RectF, gesture: suspend () -> T): T {
        val side = pill?.takeIf { it.touchable && RectF.intersects(path, it.onScreen()) } ?: return gesture()
        withContext(Dispatchers.Main) { side.takeTouches(false) }
        delay(80) // the window manager hears of it a frame later
        try {
            return gesture()
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { side.takeTouches(true) }
        }
    }

    private suspend fun drawn(view: View) {
        if (Build.VERSION.SDK_INT < 29 || !view.isAttachedToWindow || !view.isHardwareAccelerated) return
        withTimeoutOrNull(200L) {
            suspendCancellableCoroutine { cont ->
                view.viewTreeObserver.registerFrameCommitCallback { if (cont.isActive) cont.resume(Unit) }
                view.invalidate()
            }
        }
    }

    private fun add(view: View, params: LayoutParams): Boolean =
        runCatching { windows.addView(view, params) }
            .onFailure { Log.w(TAG, "overlay not shown: ${it.javaClass.simpleName}") }
            .isSuccess

    private fun stageParams() = LayoutParams(
        LayoutParams.MATCH_PARENT,
        LayoutParams.MATCH_PARENT,
        LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        title = "deepAssist light"
        if (Build.VERSION.SDK_INT >= 30) {
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    /** The window of the shrunken panel. Bigger than the pill, but only the pill itself takes touches. */
    private inner class Pill {
        val leaving = mutableStateOf(false)
        private val owner = WindowOwner()
        @Volatile private var bounds = Rect()
        private var takes = true

        /** Android 13+ can limit touches to the pill; before that it is there to look at only. */
        val touchable = Build.VERSION.SDK_INT >= 33

        val params = LayoutParams(
            (WIDTH_DP * density).toInt(),
            (HEIGHT_DP * density).toInt(),
            LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                if (touchable) 0 else LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            title = "deepAssist pill"
            gravity = Gravity.TOP or Gravity.END
            // Below the toolbar of the app being used, above most of what it lists
            y = (service.resources.displayMetrics.heightPixels * 0.15f).toInt()
        }

        val view = ComposeView(service).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                DeepAssistTheme {
                    val text by caption.collectAsState()
                    val phase by VoiceActivity.phase.collectAsState()
                    val level by VoiceActivity.level.collectAsState()
                    AgentPill(
                        caption = text,
                        phase = phase,
                        level = level,
                        leaving = leaving.value,
                        onStop = { AssistantForegroundService.endSession(service) },
                        onBounds = {
                            bounds = Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt())
                            applyRegion()
                        }
                    )
                }
            }
        }

        init {
            owner.start()
        }

        fun onScreen(): RectF {
            val at = IntArray(2).also { view.getLocationOnScreen(it) }
            return RectF(bounds).apply { offset(at[0].toFloat(), at[1].toFloat()) }
        }

        fun takeTouches(on: Boolean) {
            takes = on
            applyRegion()
        }

        private fun applyRegion() {
            if (Build.VERSION.SDK_INT < 33) return
            view.rootSurfaceControl?.setTouchableRegion(if (takes) Region(bounds) else Region())
        }

        fun end() = owner.end()
    }

    /** Compose needs an owner for its lifecycle; a window of a service has none. */
    private class WindowOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

        fun start() {
            saved.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun end() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private companion object {
        const val TAG = "AgentOverlay"
        const val FADE_OUT_MS = 240L
        const val WIDTH_DP = 320
        const val HEIGHT_DP = 200
    }
}
