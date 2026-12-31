package com.deepassist.ui

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Lines fade out where a list goes on, instead of being cut through the middle. */
fun Modifier.fadingEdges(state: ScrollableState, top: Dp = 24.dp, bottom: Dp = 0.dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        if (top > 0.dp && state.canScrollBackward) {
            drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, Color.Black), endY = top.toPx()),
                blendMode = BlendMode.DstIn
            )
        }
        if (bottom > 0.dp && state.canScrollForward) {
            drawRect(
                Brush.verticalGradient(
                    listOf(Color.Black, Color.Transparent), startY = size.height - bottom.toPx(), endY = size.height
                ),
                blendMode = BlendMode.DstIn
            )
        }
    }
