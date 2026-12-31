package com.deepassist.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deepassist.service.VoiceActivity
import com.deepassist.ui.theme.LocalExtraColors

/** Left edge of everything on the app's screens. */
val ScreenPadding: Dp = 20.dp

/** Page title with an optional back arrow and trailing actions. */
@Composable
fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {}
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = if (onBack != null) 6.dp else ScreenPadding,
                end = 8.dp,
                top = if (onBack != null) 6.dp else 18.dp,
                bottom = if (onBack != null) 6.dp else 10.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = "Geri") }
            Spacer(Modifier.width(2.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = if (onBack != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                maxLines = if (onBack != null) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
        actions()
    }
}

/** Heading above a group of rows. */
@Composable
fun GroupTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = modifier
            .padding(start = ScreenPadding, end = ScreenPadding, top = 26.dp, bottom = 6.dp)
            .semantics { heading() }
    )
}

/** A sheet of paper holding rows that belong together. */
@Composable
fun GroupSheet(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = color
    ) {
        Column(Modifier.padding(vertical = 6.dp), content = content)
    }
}

/**
 * The app icon grown to a button: five bars on terracotta. Touch it anywhere to talk.
 * While a session runs the bars show what the assistant is doing.
 */
@Composable
fun TalkButton(phase: VoiceActivity.Phase, level: Float, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val extra = LocalExtraColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.975f else 1f, spring(stiffness = 700f), label = "press")
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(36.dp))
            .voiceGlow(extra.voice, extra.voiceGlow)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Asistanla konuş" }
            .padding(start = 24.dp, end = 24.dp, top = 34.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp)
    ) {
        VoiceBars(
            phase = phase,
            level = level,
            height = 92.dp,
            color = extra.onVoice,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Text(
            "Konuşmak için dokun",
            style = MaterialTheme.typography.headlineSmall,
            color = extra.onVoice,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
    }
}

/** Terracotta lit from behind the bars, as if the voice gave off light. */
fun Modifier.voiceGlow(base: Color, glow: Color, center: Offset? = null): Modifier = drawBehind {
    drawRect(base)
    val at = center ?: Offset(size.width / 2, size.height * 0.42f)
    drawRect(
        Brush.radialGradient(
            listOf(glow.copy(alpha = 0.75f), glow.copy(alpha = 0.28f), glow.copy(alpha = 0f)),
            center = at,
            radius = size.maxDimension * 0.62f
        )
    )
}

/** One line under the talk button: ready, or what is missing and where to fix it. */
@Composable
fun ReadinessNote(problems: List<String>, onFix: () -> Unit, modifier: Modifier = Modifier) {
    if (problems.isEmpty()) {
        Text(
            "Güç tuşuna iki kez basınca da açılır.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(horizontal = ScreenPadding + 4.dp, vertical = 14.dp)
        )
        return
    }
    GroupSheet(modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Text(
                if (problems.size == 1) "Bir eksik var" else "${problems.size} eksik var",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.size(6.dp))
            problems.forEach { problem ->
                Row(Modifier.padding(vertical = 3.dp)) {
                    Box(
                        Modifier
                            .padding(top = 8.dp)
                            .size(6.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(problem, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Spacer(Modifier.size(12.dp))
            PrimaryButton("Eksikleri tamamla", onClick = onFix)
        }
    }
}

/** The one main action of a screen. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: @Composable (() -> Unit)? = null
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(26.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(14.dp))
        }
        Text(text, style = MaterialTheme.typography.titleLarge)
    }
}

/** Invitation shown when a list is empty. */
@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenPadding, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
