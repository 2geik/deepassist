package com.deepassist.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The app's icons: one round-ended line weight, like the five voice bars of the logo. */
object AppIcons {

    val Chats by lazy {
        line("Chats", "M5.5 4.5h13a2.5 2.5 0 0 1 2.5 2.5v7.5a2.5 2.5 0 0 1 -2.5 2.5h-6.5l-4.5 3.5v-3.5h-2a2.5 2.5 0 0 1 -2.5 -2.5v-7.5a2.5 2.5 0 0 1 2.5 -2.5z")
    }
    val Memory by lazy {
        line("Memory", "M7.5 3.5h9a2 2 0 0 1 2 2v15l-6.5 -4.6l-6.5 4.6v-15a2 2 0 0 1 2 -2z")
    }
    val Settings by lazy {
        line(
            "Settings",
            "M3.5 7.5h8.5", "M17 7.5h3.5", circle(14.5f, 7.5f, 2.5f),
            "M3.5 16.5h3.5", "M12 16.5h8.5", circle(9.5f, 16.5f, 2.5f)
        )
    }
    val Back by lazy { line("Back", "M20 12h-15.5", "M11 5.5l-6.5 6.5l6.5 6.5") }
    val Forward by lazy { line("Forward", "M9 5.5l6.5 6.5l-6.5 6.5") }
    val Down by lazy { line("Down", "M5.5 9l6.5 6.5l6.5 -6.5") }
    val Close by lazy { line("Close", "M6.5 6.5l11 11", "M17.5 6.5l-11 11") }
    val Check by lazy { line("Check", "M5 12.5l4.7 4.7l9.3 -10") }
    val Alert by lazy { line("Alert", circle(12f, 12f, 8.7f), "M12 7.8v5", "M12 16.1v0.1") }
    val Trash by lazy {
        line(
            "Trash",
            "M4.5 6.8h15", "M9.3 6.5v-1.5a1.3 1.3 0 0 1 1.3 -1.3h2.8a1.3 1.3 0 0 1 1.3 1.3v1.5",
            "M6.4 7l0.8 11.6a1.8 1.8 0 0 0 1.8 1.7h6a1.8 1.8 0 0 0 1.8 -1.7l0.8 -11.6",
            "M10.2 11v5", "M13.8 11v5"
        )
    }
    val Stop by lazy {
        ImageVector.Builder("Stop", 24.dp, 24.dp, 24f, 24f).addPath(
            pathData = addPathNodes("M8.5 6.5h7a2 2 0 0 1 2 2v7a2 2 0 0 1 -2 2h-7a2 2 0 0 1 -2 -2v-7a2 2 0 0 1 2 -2z"),
            fill = SolidColor(Color.Black)
        ).build()
    }

    private fun circle(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"

    private fun line(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach {
                addPath(
                    pathData = addPathNodes(it),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                )
            }
        }.build()
}
