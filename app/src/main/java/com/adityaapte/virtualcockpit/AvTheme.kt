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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.stateDescription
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
            .defaultMinSize(minWidth = if (compact) 36.dp else 44.dp, minHeight = if (compact) 32.dp else 38.dp)
            .background(if (selected) color else Av.raised, RoundedCornerShape(6.dp))
            .border(1.dp, if (selected) color else Av.line, RoundedCornerShape(6.dp))
            // Switched-off keys say so to accessibility services too (not only greyed text).
            .semantics(mergeDescendants = true) { if (!enabled) { disabled(); stateDescription = "switched off" } }
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = if (compact) 7.dp else 10.dp, vertical = if (compact) 4.dp else 6.dp)
    ) {
        Text(label, color = fg, fontSize = if (compact) 12.sp else 13.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}


/** Small tool chip for page toolbars (zoom, FIT, DAY/NIGHT): keeps the page focused on its content. */
@Composable
fun AvChip(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    color: Color = Av.cyan,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val fg = when { !enabled -> Av.dim; selected -> Color.Black; else -> color }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = 32.dp, minHeight = 28.dp)
            .background(if (selected) color else Av.raised, RoundedCornerShape(5.dp))
            .border(1.dp, if (selected) color else Av.line, RoundedCornerShape(5.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(label, color = fg, fontSize = 11.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** One-line header that expands to show secondary text (notes, sources, assumptions). */
@Composable
fun Accordion(title: String, color: Color = Av.dim, startOpen: Boolean = false, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(title) { androidx.compose.runtime.mutableStateOf(startOpen) }
    androidx.compose.foundation.layout.Column(modifier) {
        androidx.compose.foundation.layout.Row(
            Modifier.clickable { open = !open }.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text((if (open) "▾ " else "▸ ") + title, color = color, fontSize = 11.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (open) androidx.compose.foundation.layout.Box(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp)) { content() }
    }
}
