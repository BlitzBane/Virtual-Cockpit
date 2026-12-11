package com.adityaapte.virtualcockpit

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/*
 * Page surfaces shared by Plan, Relive, Settings and Offline maps. Everything reads the live theme
 * (Av.*), so a card looks right in GLASS DARK, NIGHT NVG and DAYLIGHT without per-page colours.
 */

/** Grouped card: optional small-caps header (+ helper line and trailing slot), then content. */
@Composable
fun AvCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    accent: Color = Color.Unspecified,
    highlighted: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(AvRadius.md)
    val acc = if (accent == Color.Unspecified) Av.green else accent
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (highlighted) Av.raised else Av.panel)
            .border(1.dp, if (highlighted) acc.copy(alpha = 0.7f) else Av.lineSubtle, shape)
            .padding(horizontal = AvSpace.lg, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (title != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AvSpace.sm)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, color = acc, style = AvType.section, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    subtitle?.let { Text(it, color = Av.dim, style = AvType.caption) }
                }
                trailing?.invoke()
            }
        }
        content()
    }
}

/** Segmented control: one 48 dp row, equal segments, the selected one filled with the accent. */
@Composable
fun <T> AvSegmented(
    options: List<Pair<T, String>>,
    selected: T,
    modifier: Modifier = Modifier,
    accent: Color = Color.Unspecified,
    onSelect: (T) -> Unit,
) {
    val acc = if (accent == Color.Unspecified) Av.cyan else accent
    val shape = RoundedCornerShape(AvRadius.sm)
    Row(
        modifier
            .fillMaxWidth()
            .height(AvTouch)
            .clip(shape)
            .background(Av.surface)
            .border(1.dp, Av.line, shape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        options.forEach { (value, label) ->
            val on = value == selected
            val bg by animateColorAsState(if (on) acc else Color.Transparent, tween(160), label = "seg")
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(AvRadius.sm - 2.dp))
                    .background(bg)
                    .semantics { this.selected = on }
                    .clickable(role = Role.Tab) { onSelect(value) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label, color = if (on) Av.onAccent else Av.dim, style = AvType.labelSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center
                )
            }
        }
    }
}

/** A setting line: title + helper text on the left, a control (switch, button, value) on the right. */
@Composable
fun AvSettingRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(AvRadius.sm))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AvSpace.md)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = Av.text, style = AvType.bodyLarge)
            subtitle?.let { Text(it, color = Av.dim, style = AvType.caption) }
        }
        trailing?.invoke()
    }
}

/** Material3 switch in avionics colours (accent track when on, hairline outline when off). */
@Composable
fun AvSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, accent: Color = Color.Unspecified) {
    val acc = if (accent == Color.Unspecified) Av.cyan else accent
    Switch(
        checked = checked, onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Av.onAccent, checkedTrackColor = acc, checkedBorderColor = acc,
            uncheckedThumbColor = Av.dim, uncheckedTrackColor = Av.surface, uncheckedBorderColor = Av.line,
        )
    )
}

/** Status pill: a dot and a short word (READY, 3/7, FAILED). */
@Composable
fun AvPill(text: String, color: Color, modifier: Modifier = Modifier, filled: Boolean = false) {
    val shape = RoundedCornerShape(AvRadius.pill)
    Row(
        modifier
            .clip(shape)
            .background(if (filled) color else color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = if (filled) 1f else 0.45f), shape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(if (filled) Av.onAccent else color))
        Text(text, color = if (filled) Av.onAccent else color, style = AvType.labelSmall, maxLines = 1)
    }
}

/** Compact numeric badge: small caption over a tabular value (e.g. "DIST / 1,104 NM"). */
@Composable
fun AvBadge(label: String, value: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    val shape = RoundedCornerShape(AvRadius.sm)
    Column(
        modifier
            .clip(shape)
            .background(Av.surface)
            .border(1.dp, Av.lineSubtle, shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Text(label, color = Av.muted, style = AvType.telemetrySmall, maxLines = 1)
        Text(value, color = if (color == Color.Unspecified) Av.text else color, style = AvType.telemetryMedium, maxLines = 1)
    }
}

/** Large stat tile for grids (Relive stats, flight summaries). */
@Composable
fun AvStatTile(label: String, value: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    val shape = RoundedCornerShape(AvRadius.md)
    Column(
        modifier
            .clip(shape)
            .background(Av.panel)
            .border(1.dp, Av.lineSubtle, shape)
            .padding(horizontal = AvSpace.md, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(label.uppercase(), color = Av.muted, style = AvType.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, color = if (color == Color.Unspecified) Av.text else color, style = AvType.telemetryLarge.copy(fontSize = AvType.heading2), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Friendly empty state: glyph in a ring, headline, guidance, optional actions. */
@Composable
fun AvEmptyState(glyph: String, title: String, body: String, modifier: Modifier = Modifier, actions: (@Composable () -> Unit)? = null) {
    Column(
        modifier.fillMaxWidth().padding(vertical = AvSpace.lg, horizontal = AvSpace.sm),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AvSpace.sm)
    ) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(Av.surface).border(1.dp, Av.line, CircleShape),
            contentAlignment = Alignment.Center
        ) { Text(glyph, color = Av.cyan, style = AvType.telemetryLarge) }
        Text(title, color = Av.text, style = AvType.label, textAlign = TextAlign.Center)
        Text(body, color = Av.dim, style = AvType.body, textAlign = TextAlign.Center)
        actions?.let { Row(horizontalArrangement = Arrangement.spacedBy(AvSpace.sm)) { it() } }
    }
}

/** Hairline divider inside cards. */
@Composable
fun AvDivider(modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(1.dp).background(Av.lineSubtle))
