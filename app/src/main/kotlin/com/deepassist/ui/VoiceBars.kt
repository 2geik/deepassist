package com.deepassist.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deepassist.service.VoiceActivity
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.currentCoroutineContext

/**
 * The assistant's face: the five bars of the app icon, everywhere the assistant is.
 * At rest they have the icon's shape and barely breathe; they follow the microphone
 * while listening, roll in a slow wave while thinking and move freely while speaking.
 */
@Composable
fun VoiceBars(
    phase: VoiceActivity.Phase,
    level: Float,
    modifier: Modifier = Modifier,
    height: Dp = 32.dp,
    color: Color = MaterialTheme.colorScheme.primary
) {
    val bars = remember { BarHeights() }
    val currentPhase by rememberUpdatedState(phase)
    val currentLevel by rememberUpdatedState(level)
    val frame = remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        // "Remove animations" in the phone's settings: the resting shape is enough
        if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        while (true) {
            withFrameNanos { now ->
                bars.advance(now, currentPhase, currentLevel)
                frame.longValue = now
            }
        }
    }

    // Bar and gap are as wide as in the icon: 7 and 5 units of a 44 unit tall logo
    val unit = height / 44
    Canvas(modifier.size(width = unit * 55, height = height)) {
        frame.longValue // redraw on every step
        val bar = size.width * 7 / 55
        val gap = size.width * 5 / 55
        for (i in 0 until BarHeights.COUNT) {
            val h = (size.height * bars.values[i]).coerceIn(bar, size.height)
            drawRoundRect(
                color = color,
                topLeft = Offset(i * (bar + gap), (size.height - h) / 2),
                size = Size(bar, h),
                cornerRadius = CornerRadius(bar / 2)
            )
        }
    }
}

/** Where each bar is now; eased towards the current phase, so changes flow into each other. */
private class BarHeights {
    val values = ICON.copyOf()
    private val heard = FloatArray(HISTORY)
    private var last = 0L
    private var time = 0f

    fun advance(now: Long, phase: VoiceActivity.Phase, level: Float) {
        val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.1f)
        last = now
        time += dt
        // The loudness runs outwards from the middle bar like a ripple
        for (i in HISTORY - 1 downTo 1) heard[i] = heard[i - 1]
        heard[0] = level
        val ease = 1f - exp(-dt * if (phase == VoiceActivity.Phase.LISTENING) 22f else 9f)
        for (i in 0 until COUNT) {
            values[i] += (target(i, phase) - values[i]) * ease
        }
    }

    private fun target(i: Int, phase: VoiceActivity.Phase): Float {
        val turn = (2 * PI).toFloat()
        val fromMiddle = abs(i - COUNT / 2)
        return when (phase) {
            VoiceActivity.Phase.IDLE -> ICON[i] * (0.94f + 0.06f * sin(time * turn / 4.2f - i * 0.5f))
            VoiceActivity.Phase.LISTENING -> {
                val voice = heard[fromMiddle * RIPPLE_FRAMES]
                0.27f + 0.06f * sin(time * turn / 1.6f - i * 0.8f) + 0.73f * voice * (1f - 0.2f * fromMiddle)
            }
            VoiceActivity.Phase.THINKING -> 0.24f + 0.46f * wave(time / 1.5f - i * 0.13f)
            VoiceActivity.Phase.SPEAKING ->
                0.26f + (1f - 0.17f * fromMiddle) * 0.7f *
                    abs(sin(time * 5.1f + i * 1.3f) * 0.65f + sin(time * 8.3f + i * 2.1f) * 0.35f)
        }
    }

    /** 0..1, resting at the bottom between two crests. */
    private fun wave(turns: Float): Float {
        val s = (1f + sin(turns * 2 * PI.toFloat())) / 2
        return s * s
    }

    companion object {
        const val COUNT = 5
        private const val RIPPLE_FRAMES = 3
        private const val HISTORY = RIPPLE_FRAMES * (COUNT / 2) + 1

        /** Bar heights of the app icon (ic_launcher_foreground). */
        private val ICON = floatArrayOf(0.45f, 0.73f, 1f, 0.68f, 0.5f)
    }
}
