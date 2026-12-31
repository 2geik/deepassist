package com.deepassist.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deepassist.service.VoiceActivity
import com.deepassist.ui.theme.LocalExtraColors
import kotlinx.coroutines.delay

/**
 * The session panel while the agent uses the phone: shrunk to the five bars at the right
 * edge. It opens towards the middle to say what is being done or asked, then folds up again;
 * a touch opens it with a button that stops the agent.
 */
@Composable
fun AgentPill(
    caption: String,
    phase: VoiceActivity.Phase,
    level: Float,
    leaving: Boolean,
    onStop: () -> Unit,
    onBounds: (Rect) -> Unit
) {
    val extra = LocalExtraColors.current
    // Speech and questions stay readable for as long as they last
    val talking = phase == VoiceActivity.Phase.SPEAKING || phase == VoiceActivity.Phase.LISTENING
    var open by remember { mutableStateOf(false) }
    var touched by remember { mutableIntStateOf(0) }
    LaunchedEffect(caption, touched, talking) {
        open = true
        if (talking) return@LaunchedEffect
        delay(if (touched > 0) OPEN_AFTER_TOUCH_MS else OPEN_MS)
        open = false
        touched = 0
    }
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val shown by animateFloatAsState(
        if (entered && !leaving) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 420f), label = "pill"
    )

    Box(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 14.dp), contentAlignment = Alignment.TopEnd) {
        Surface(
            modifier = Modifier
                .onGloballyPositioned { onBounds(it.boundsInWindow()) }
                .graphicsLayer {
                    scaleX = shown.coerceAtLeast(0f)
                    scaleY = shown.coerceAtLeast(0f)
                    alpha = (shown * 2f).coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(1f, 0.5f)
                },
            shape = RoundedCornerShape(30.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shadowElevation = 10.dp
        ) {
            Row(
                Modifier
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = "Ne yaptığını göster"
                    ) { touched++ }
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AnimatedVisibility(
                    visible = open,
                    enter = fadeIn() + expandHorizontally(spring(dampingRatio = 0.85f, stiffness = 420f), expandFrom = Alignment.End),
                    exit = fadeOut() + shrinkHorizontally(spring(stiffness = 500f), shrinkTowards = Alignment.End)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            caption,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = if (talking) 5 else 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(start = 14.dp, top = 4.dp, bottom = 4.dp)
                                .widthIn(max = 168.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        IconButton(
                            onClick = onStop,
                            modifier = Modifier
                                .size(44.dp)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                        ) {
                            Icon(AppIcons.Stop, contentDescription = "Durdur", tint = MaterialTheme.colorScheme.onSurface)
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                }
                Box(
                    Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .voiceGlow(extra.voice, extra.voiceGlow),
                    contentAlignment = Alignment.Center
                ) {
                    VoiceBars(phase = phase, level = level, height = 24.dp, color = extra.onVoice)
                }
            }
        }
    }
}

private const val OPEN_MS = 3_200L
private const val OPEN_AFTER_TOUCH_MS = 6_000L
