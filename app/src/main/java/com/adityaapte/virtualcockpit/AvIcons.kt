package com.adityaapte.virtualcockpit

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Line-art aviation icons for the four top-level sections (24 x 24 grid, 1.8 stroke).
 * Drawn in black and tinted at the call site, so they follow the theme.
 */
object AvIcons {
    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()

    private fun ImageVector.Builder.stroke(d: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round, pathBuilder = d)

    private fun ImageVector.Builder.fill(d: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
        path(fill = SolidColor(Color.Black), pathBuilder = d)

    /** PLAN: two waypoints joined by a route leg. */
    val Plan: ImageVector = icon("plan") {
        stroke { moveTo(5f, 18f); curveTo(9f, 18f, 8f, 10f, 12f, 10f); curveTo(16f, 10f, 15f, 6f, 19f, 6f) }
        stroke { moveTo(5f, 15.5f); lineTo(7.5f, 18f); lineTo(5f, 20.5f); lineTo(2.5f, 18f); close() }
        fill { moveTo(19f, 3.5f); lineTo(21.5f, 6f); lineTo(19f, 8.5f); lineTo(16.5f, 6f); close() }
    }

    /** FLY: attitude indicator — horizon line, wings and pitch marks in a bezel. */
    val Fly: ImageVector = icon("fly") {
        stroke { moveTo(12f, 3f); arcToRelative(9f, 9f, 0f, true, true, -0.01f, 0f) }
        stroke { moveTo(3.5f, 13.5f); lineTo(20.5f, 10.5f) }
        stroke { moveTo(6.5f, 12f); lineTo(10f, 12f); lineTo(12f, 14f); lineTo(14f, 12f); lineTo(17.5f, 12f) }
        stroke { moveTo(10f, 7.5f); lineTo(14f, 7.5f) }
    }

    /** RELIVE: logbook replay — circular arrow around a play triangle. */
    val Relive: ImageVector = icon("relive") {
        stroke { moveTo(4f, 12f); arcTo(8f, 8f, 0f, true, true, 6.3f, 17.7f) }
        stroke { moveTo(4f, 7.5f); lineTo(4f, 12f); lineTo(8.5f, 12f) }
        fill { moveTo(10.5f, 8.8f); lineTo(15.5f, 12f); lineTo(10.5f, 15.2f); close() }
    }

    /** SETTINGS: avionics trim knobs — three sliders. */
    val Settings: ImageVector = icon("settings") {
        stroke { moveTo(4f, 6f); lineTo(20f, 6f) }
        stroke { moveTo(4f, 12f); lineTo(20f, 12f) }
        stroke { moveTo(4f, 18f); lineTo(20f, 18f) }
        fill { moveTo(9f, 3.8f); arcToRelative(2.2f, 2.2f, 0f, true, true, -0.01f, 0f); close() }
        fill { moveTo(15f, 9.8f); arcToRelative(2.2f, 2.2f, 0f, true, true, -0.01f, 0f); close() }
        fill { moveTo(7f, 15.8f); arcToRelative(2.2f, 2.2f, 0f, true, true, -0.01f, 0f); close() }
    }
}
