package com.deepassist.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deepassist.service.ChatSession
import com.deepassist.service.VoiceActivity
import com.deepassist.ui.theme.LocalExtraColors
import com.deepassist.ui.theme.WarmPalette

/** How the panel is leaving, if it is. */
enum class PanelExit {
    /** On screen. */
    NONE,

    /** The conversation is over: it sinks away. */
    DROP,

    /** The agent takes over the phone: it shrinks towards the [AgentPill] at the side. */
    TO_PILL
}

private const val SHORT_LABEL = 14

/** The panel's leaving animation; the activity finishes after it. */
const val PANEL_EXIT_MS = 240

/**
 * The conversation: a card floating above the app behind it. It starts as nothing but the
 * [VoiceDock] and grows with what is said. Swipe the handle up to fill the screen.
 */
@Composable
fun SessionPanel(
    entries: List<ChatSession.Entry>,
    phase: VoiceActivity.Phase,
    level: Float,
    expanded: Boolean,
    exit: PanelExit,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onOutsideTap: () -> Unit,
    onEnd: () -> Unit
) {
    val transcript = entries.filter { it.kind == ChatSession.Kind.USER || it.kind == ChatSession.Kind.ASSISTANT }
    val step = entries.lastOrNull()
        ?.takeIf { it.kind == ChatSession.Kind.STATUS || it.kind == ChatSession.Kind.LISTENING }
        ?.text
        ?.trimEnd('.', '…', ' ')
    val label = step ?: phaseLabel(phase)

    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val shown by animateFloatAsState(
        targetValue = if (entered && exit == PanelExit.NONE) 1f else 0f,
        animationSpec = if (exit == PanelExit.NONE) spring(dampingRatio = 0.86f, stiffness = 380f)
        else tween(PANEL_EXIT_MS, easing = FastOutSlowInEasing),
        label = "shown"
    )
    val margin by animateDpAsState(if (expanded) 0.dp else 10.dp, label = "margin")
    val corner by animateDpAsState(if (expanded) 0.dp else 34.dp, label = "corner")

    Box(
        Modifier
            .fillMaxSize()
            // A dusk at the foot of the screen lifts the card off a busy app; a little of it at
            // the top keeps the white status bar icons readable over a light one
            .drawBehind {
                val dusk = shown.coerceIn(0f, 1f)
                drawRect(
                    Brush.verticalGradient(
                        0f to WarmPalette.Ink.copy(alpha = 0.5f * dusk),
                        0.09f to Color.Transparent,
                        0.35f to Color.Transparent,
                        1f to WarmPalette.Ink.copy(alpha = 0.42f * dusk)
                    )
                )
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = "Paneli küçült"
            ) { onOutsideTap() }
    ) {
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .then(if (expanded) Modifier else Modifier.navigationBarsPadding())
                .padding(horizontal = margin)
                .padding(bottom = margin)
                .graphicsLayer {
                    val p = shown.coerceAtLeast(0f)
                    alpha = (p * 1.6f).coerceAtMost(1f)
                    if (exit == PanelExit.TO_PILL) {
                        transformOrigin = TransformOrigin(1f, 0f)
                        scaleX = 0.16f + 0.84f * p
                        scaleY = 0.16f + 0.84f * p
                        translationY = -(1f - p) * size.height * 0.6f
                    } else {
                        translationY = (1f - p) * (size.height * 0.5f).coerceAtMost(160.dp.toPx())
                        scaleX = 0.94f + 0.06f * p
                        scaleY = 0.94f + 0.06f * p
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                }
                .fillMaxWidth()
                .then(if (expanded) Modifier.fillMaxHeight() else Modifier)
                // Taps on the card itself must not count as "outside"
                .pointerInput(Unit) { detectTapGestures { } },
            shape = RoundedCornerShape(corner),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shadowElevation = 20.dp
        ) {
            Column(
                Modifier
                    .then(if (expanded) Modifier.statusBarsPadding().navigationBarsPadding() else Modifier)
                    .animateContentSize(spring(dampingRatio = 0.9f, stiffness = 420f))
                    .padding(8.dp)
            ) {
                AnimatedVisibility(visible = expanded, enter = fadeIn(), exit = fadeOut()) {
                    ExpandedTopBar(onCollapse = onCollapse)
                }
                if (!expanded && transcript.isNotEmpty()) DragHandle(onExpand = onExpand)
                if (transcript.isNotEmpty() || expanded) {
                    Transcript(
                        items = transcript,
                        modifier = if (expanded) {
                            Modifier.weight(1f)
                        } else {
                            Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.46f).dp)
                        }
                    )
                }
                VoiceDock(label = label, phase = phase, level = level, onEnd = onEnd)
            }
        }
    }
}

fun phaseLabel(phase: VoiceActivity.Phase): String = when (phase) {
    VoiceActivity.Phase.LISTENING -> "Dinliyorum"
    VoiceActivity.Phase.THINKING -> "Düşünüyorum"
    VoiceActivity.Phase.SPEAKING -> "Konuşuyorum"
    VoiceActivity.Phase.IDLE -> ""
}

/**
 * What the assistant is doing right now, told by colour before words: terracotta while the
 * microphone is open, a light tint while it speaks, plain sand while it thinks.
 */
@Composable
private fun VoiceDock(label: String, phase: VoiceActivity.Phase, level: Float, onEnd: () -> Unit) {
    val extra = LocalExtraColors.current
    val scheme = MaterialTheme.colorScheme
    val listening = phase == VoiceActivity.Phase.LISTENING
    val container by animateColorAsState(
        when (phase) {
            VoiceActivity.Phase.LISTENING -> extra.voice
            VoiceActivity.Phase.SPEAKING -> scheme.primaryContainer
            else -> scheme.surfaceContainerHigh
        }, tween(260), label = "dock"
    )
    val light by animateColorAsState(
        if (listening) extra.voiceGlow else container.copy(alpha = 0f), tween(260), label = "light"
    )
    val content by animateColorAsState(
        when (phase) {
            VoiceActivity.Phase.LISTENING -> extra.onVoice
            VoiceActivity.Phase.SPEAKING -> scheme.onPrimaryContainer
            else -> scheme.onSurface
        }, tween(260), label = "content"
    )
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(27.dp))
            .voiceGlow(container, light)
            .heightIn(min = 64.dp)
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        VoiceBars(phase = phase, level = level, height = 34.dp, color = if (listening) extra.onVoice else scheme.primary)
        Spacer(Modifier.width(16.dp))
        Text(
            text = label,
            // A single word can be big; a whole step ("Hava durumuna bakıyorum") needs its two lines
            style = if (label.length <= SHORT_LABEL) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            color = content,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        IconButton(
            onClick = onEnd,
            modifier = Modifier
                .size(48.dp)
                .background(content.copy(alpha = 0.12f), CircleShape)
        ) {
            Icon(AppIcons.Close, contentDescription = "Asistanı kapat", tint = content)
        }
    }
}

@Composable
private fun ExpandedTopBar(onCollapse: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Sohbet", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = onCollapse) { Icon(AppIcons.Down, contentDescription = "Paneli küçült") }
    }
}

@Composable
private fun DragHandle(onExpand: () -> Unit) {
    val threshold = with(LocalDensity.current) { 40.dp.toPx() }
    val drag = remember { mutableFloatStateOf(0f) }
    Box(
        Modifier
            .fillMaxWidth()
            .height(24.dp)
            .semantics {
                contentDescription = "Paneli büyüt"
                onClick { onExpand(); true }
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { drag.floatValue = 0f },
                    onDragEnd = { if (drag.floatValue < -threshold) onExpand() }
                ) { _, dy -> drag.floatValue += dy }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(width = 36.dp, height = 5.dp)
                .background(MaterialTheme.colorScheme.outline, CircleShape)
        )
    }
}

@Composable
private fun Transcript(items: List<ChatSession.Entry>, modifier: Modifier) {
    val listState = rememberLazyListState()
    // A growing answer keeps its first line in view, until the user scrolls to read on
    val lines by rememberUpdatedState(items)
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) held = true }
    }
    LaunchedEffect(items.size) {
        held = false
        snapshotFlow { lines.lastOrNull()?.text }.collect {
            if (lines.isNotEmpty() && !held) listState.animateScrollToItem(lines.size - 1)
        }
    }
    val currentTurn = items.indexOfLast { it.kind == ChatSession.Kind.USER }
    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .fadingEdges(listState, top = 28.dp),
        state = listState,
        contentPadding = PaddingValues(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(items) { i, entry ->
            if (entry.kind == ChatSession.Kind.USER) {
                UserBubble(entry.text, Modifier.animateItem(), partial = entry.partial)
            } else {
                AnswerText(entry.text, Modifier.animateItem(), past = i < currentTurn)
            }
        }
    }
}
