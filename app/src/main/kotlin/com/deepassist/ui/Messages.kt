package com.deepassist.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.deepassist.ui.theme.AnswerStyle

private val BubbleShape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 7.dp)

/** What the user said. [partial]: still being heard, so only an outline until it is final. */
@Composable
fun UserBubble(text: String, modifier: Modifier = Modifier, partial: Boolean = false) {
    val fill = MaterialTheme.colorScheme.primaryContainer
    Box(modifier.fillMaxWidth().padding(start = 40.dp), contentAlignment = Alignment.CenterEnd) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .then(
                    if (partial) Modifier.border(1.5.dp, fill, BubbleShape) else Modifier.background(fill, BubbleShape)
                )
                .padding(horizontal = 16.dp, vertical = 10.dp)
        )
    }
}

/** What the assistant answered: plain text on the page. [past]: an earlier turn, stepped back. */
@Composable
fun AnswerText(text: String, modifier: Modifier = Modifier, past: Boolean = false) {
    Text(
        text = text,
        style = AnswerStyle,
        color = if (past) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        modifier = modifier.fillMaxWidth().padding(end = 12.dp)
    )
}
