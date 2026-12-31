package com.deepassist.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.RoundedCorner
import android.view.View
import android.view.WindowManager
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * A faint orange light falling in from the edges of the screen while the agent uses the
 * phone. Two small pictures of the light are painted once and only blended afterwards,
 * so it costs next to nothing next to the voice and the app being used.
 */
class EdgeGlow(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val target = RectF()
    private var layers: List<Bitmap> = emptyList()
    private val moving = ValueAnimator.areAnimatorsEnabled()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0) return
        layers = listOf(paintLight(w, h, turn = 0f), paintLight(w, h, turn = PI.toFloat()))
        target.set(0f, 0f, w.toFloat(), h.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        if (layers.isEmpty()) return
        val seconds = if (moving) SystemClock.uptimeMillis() % LOOP_MS / 1000f else 0f
        val breath = 0.8f + 0.2f * sin(seconds * TURN / BREATH_S)
        val share = 0.5f + 0.5f * sin(seconds * TURN / DRIFT_S)
        layers.forEachIndexed { i, light ->
            paint.alpha = (255 * breath * if (i == 0) share else 1f - share).toInt()
            canvas.drawBitmap(light, null, target, paint)
        }
        if (moving) postInvalidateDelayed(FRAME_MS)
    }

    /** The light at 1/[SCALE] size; [turn] moves where around the screen it reaches further in. */
    private fun paintLight(w: Int, h: Int, turn: Float): Bitmap {
        val sw = (w / SCALE).coerceAtLeast(1)
        val sh = (h / SCALE).coerceAtLeast(1)
        val corner = cornerRadius() / SCALE
        val reach = REACH_DP * density / SCALE
        val pixels = IntArray(sw * sh)
        for (y in 0 until sh) for (x in 0 until sw) {
            val dx = min(x + 0.5f, sw - x - 0.5f)
            val dy = min(y + 0.5f, sh - y - 0.5f)
            // Distance to the screen's edge, following its round corners
            val inside = if (dx < corner && dy < corner) corner - hypot(corner - dx, corner - dy) else min(dx, dy)
            val around = atan2(y - sh / 2f, x - sw / 2f)
            val here = reach * (0.75f + 0.25f * sin(around * 2 + turn))
            val light = (1f - inside.coerceAtLeast(0f) / here).coerceIn(0f, 1f)
            pixels[y * sw + x] = Color.argb((255 * STRENGTH * light * light).toInt(), RED, GREEN, BLUE)
        }
        return Bitmap.createBitmap(pixels, sw, sh, Bitmap.Config.ARGB_8888)
    }

    private fun cornerRadius(): Float {
        val real = if (Build.VERSION.SDK_INT >= 31) runCatching {
            context.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets
                .getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius
        }.getOrNull() else null
        return real?.toFloat() ?: (FALLBACK_CORNER_DP * density)
    }

    private companion object {
        const val SCALE = 6
        const val REACH_DP = 44f
        const val STRENGTH = 0.44f
        const val FALLBACK_CORNER_DP = 28f

        // The theme's ember, a little more orange: a faint light loses colour
        const val RED = 240
        const val GREEN = 118
        const val BLUE = 58

        const val TURN = (2 * PI).toFloat()
        const val BREATH_S = 3.2f
        const val DRIFT_S = 8f

        /** Whole turns of both waves, so the clock can wrap around unseen. */
        const val LOOP_MS = 16_000L
        const val FRAME_MS = 33L
    }
}
