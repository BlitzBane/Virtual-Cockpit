package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Avionics palette from the approved mockup. Colour carries meaning, so use it only for that meaning. */
object Av {
    val bg = Color(0xFF05070A)
    val panel = Color(0xFF090C11)
    val raised = Color(0xFF10151C)
    val line = Color(0xFF1C2430)
    val text = Color(0xFFE6EDF3)
    val dim = Color(0xFF8A96A3)

    val cyan = Color(0xFF3FD6FF)     // selectable / pilot-set values (QNH, CRS, source labels)
    val magenta = Color(0xFFFF5AD9)  // active route / GPS navigation
    val green = Color(0xFF45E07C)    // valid, active, normal
    val amber = Color(0xFFFFB52E)    // caution / degraded / demo
    val red = Color(0xFFFF4A4A)      // failed / invalid

    val mono = FontFamily.Monospace
}

/** True on phone-width screens (cover screen, S23-class phones): controls and text shrink there. */
@Composable
fun isCompact(): Boolean = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 600

/** Small annunciator tile: coloured text in a hairline box. */
@Composable
fun AnnTile(text: String, color: Color, modifier: Modifier = Modifier, filled: Boolean = false) {
    Box(
        modifier = modifier
            .border(1.dp, if (filled) color else color.copy(alpha = 0.55f), RoundedCornerShape(3.dp))
            .background(if (filled) color else Color.Transparent, RoundedCornerShape(3.dp))
            .padding(horizontal = if (isCompact()) 4.dp else 6.dp, vertical = if (isCompact()) 1.dp else 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (filled) Color.Black else color,
            fontSize = if (isCompact()) 10.sp else 11.sp,
            fontFamily = Av.mono,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

/** Touch target with at least 48 x 44 dp, as used for softkeys and setting chips. */
@Composable
fun AvButton(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    color: Color = Av.cyan,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val compact = isCompact()
    val fg = when {
        !enabled -> Av.dim
        selected -> Color.Black
        else -> color
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = if (compact) 40.dp else 48.dp, minHeight = if (compact) 36.dp else 44.dp)
            .background(if (selected) color else Av.raised, RoundedCornerShape(6.dp))
            .border(1.dp, if (selected) color else Av.line, RoundedCornerShape(6.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 5.dp else 8.dp)
    ) {
        Text(label, color = fg, fontSize = if (compact) 12.sp else 13.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
