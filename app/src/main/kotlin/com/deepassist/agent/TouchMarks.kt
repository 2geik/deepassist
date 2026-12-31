package com.deepassist.agent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View

/**
 * Shows what the agent touches: a ring and an outline for a tap, a moving
 * fingertip with a trail for a swipe. Drawn by [AgentOverlay].
 */
class TouchMarks(context: Context) : View(context) {

    private sealed interface Mark {
        val durationMs: Long

        /** Short: the tap often opens another screen, and the mark means nothing there. */
        class Tap(val bounds: Rect) : Mark {
            override val durationMs = 480L
        }

        class Swipe(val line: SwipeLine) : Mark {
            override val durationMs = 900L
        }
    }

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

    private fun show(next: Mark?) {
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

    fun tap(bounds: Rect) = show(Mark.Tap(Rect(bounds)))

    fun swipe(line: SwipeLine) = show(Mark.Swipe(line))

    fun clear() = show(null)

    private companion object {
        /** Same colour as the numbered boxes in [ScreenCapture]. */
        val ACCENT = Color.rgb(200, 100, 59)
    }
}
