package com.deepassist.agent

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Shows what the agent touches: a ring and an outline for a tap, a moving
 * fingertip with a trail for a swipe. Purely visual — touches pass through it,
 * [ScreenReader] skips it and screen readers ignore it.
 *
 * The window stays up for the whole run: adding and removing it on every step
 * would count as UI activity and slow down [PanelControl.awaitQuiet].
 */
class TouchOverlay(private val service: AccessibilityService) {

    private var view: MarkView? = null

    suspend fun attach() = withContext(Dispatchers.Main) {
        if (view != null) return@withContext
        val wm = service.getSystemService(WindowManager::class.java) ?: return@withContext
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            title = "deepAssist touches"
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        val mark = MarkView(service)
        // Only a visual aid: the agent works the same without it
        runCatching { wm.addView(mark, params) }
            .onSuccess { view = mark }
            .onFailure { Log.w(TAG, "overlay not shown: ${it.javaClass.simpleName}") }
        Unit
    }

    /** Also runs when the agent was cancelled; otherwise the window would stay behind. */
    suspend fun detach() = withContext(NonCancellable + Dispatchers.Main) {
        view?.let { v ->
            runCatching { service.getSystemService(WindowManager::class.java)?.removeViewImmediate(v) }
        }
        view = null
    }

    suspend fun tap(bounds: Rect) = show(Mark.Tap(Rect(bounds)))

    suspend fun swipe(line: SwipeLine) = show(Mark.Swipe(line))

    /** Takes the mark off before a screenshot, so the model doesn't see it. */
    suspend fun clear() {
        if (view == null) return
        withContext(Dispatchers.Main) { view?.show(null) }
        delay(60)
    }

    private suspend fun show(mark: Mark) = withContext(Dispatchers.Main) { view?.show(mark) ?: Unit }

    private sealed interface Mark {
        val durationMs: Long

        class Tap(val bounds: Rect) : Mark {
            override val durationMs = 800L
        }

        class Swipe(val line: SwipeLine) : Mark {
            override val durationMs = 900L
        }
    }

    private class MarkView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private var mark: Mark? = null
        private var startedAt = 0L
        private val origin = IntArray(2)
        private val rect = RectF()

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        fun show(next: Mark?) {
            mark = next
            startedAt = SystemClock.uptimeMillis()
            invalidate()
        }

        // Timed by the clock, not an Animator: those end at once when animations are off
        override fun onDraw(canvas: Canvas) {
            val current = mark ?: return
            val t = (SystemClock.uptimeMillis() - startedAt).toFloat() / current.durationMs
            if (t >= 1f) {
                mark = null
                return
            }
            getLocationOnScreen(origin)
            canvas.save()
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            val alpha = if (t < 0.6f) 1f else (1f - t) / 0.4f
            when (current) {
                is Mark.Tap -> drawTap(canvas, current.bounds, t, alpha)
                is Mark.Swipe -> drawSwipe(canvas, current.line, t, alpha)
            }
            canvas.restore()
            postInvalidateOnAnimation()
        }

        private fun drawTap(canvas: Canvas, bounds: Rect, t: Float, alpha: Float) {
            rect.set(bounds)
            outlined(alpha) { canvas.drawRoundRect(rect, 12 * density, 12 * density, stroke) }
            val x = bounds.exactCenterX()
            val y = bounds.exactCenterY()
            outlined(alpha) { canvas.drawCircle(x, y, (20 + 28 * t) * density, stroke) }
            finger(canvas, x, y, alpha)
        }

        private fun drawSwipe(canvas: Canvas, line: SwipeLine, t: Float, alpha: Float) {
            val p = (t / 0.6f).coerceAtMost(1f).let { it * it * (3 - 2 * it) }
            val x = line.fromX + (line.toX - line.fromX) * p
            val y = line.fromY + (line.toY - line.fromY) * p
            outlined(alpha) { canvas.drawLine(line.fromX, line.fromY, x, y, stroke) }
            finger(canvas, x, y, alpha)
        }

        private fun finger(canvas: Canvas, x: Float, y: Float, alpha: Float) {
            fill.color = Color.WHITE
            fill.alpha = (255 * alpha).toInt()
            canvas.drawCircle(x, y, 19 * density, fill)
            fill.color = ACCENT
            fill.alpha = (255 * alpha).toInt()
            canvas.drawCircle(x, y, 16 * density, fill)
        }

        /** White under the accent colour, so it shows on light and dark screens alike. */
        private inline fun outlined(alpha: Float, draw: () -> Unit) {
            stroke.color = Color.WHITE
            stroke.alpha = (255 * alpha).toInt()
            stroke.strokeWidth = 8 * density
            draw()
            stroke.color = ACCENT
            stroke.alpha = (255 * alpha).toInt()
            stroke.strokeWidth = 4 * density
            draw()
        }
    }

    private companion object {
        const val TAG = "TouchOverlay"

        /** Same colour as the numbered boxes in [ScreenCapture]. */
        val ACCENT = Color.rgb(200, 100, 59)
    }
}
