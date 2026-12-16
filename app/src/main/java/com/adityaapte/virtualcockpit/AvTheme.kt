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
import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.layout.heightIn

// ───────────────────────────── Design system ─────────────────────────────
// One palette per theme mode. Colour carries meaning, so use each token only for that meaning:
//   cyan = pilot-set / selectable, magenta = active route / GPS nav, green = valid / normal,
//   amber = caution / degraded / demo, red = failed / invalid / warning.

/** Cabin lighting the UI is tuned for. Persisted in [UI_PREFS] as "theme_mode". */
enum class AvThemeMode(val label: String) {
    GLASS_DARK("GLASS"),   // default: obsidian glass cockpit
    NIGHT_NVG("NIGHT"),    // dark-adapted red/amber, low glare
    DAYLIGHT("DAY"),       // sunlight-readable cabin mode
}

/** Semantic colour tokens. Surface tiers go bg < surface < panel < raised < overlay. */
@Immutable
data class AvColors(
    val bg: Color,
    val surface: Color,
    val panel: Color,
    val raised: Color,
    val overlay: Color,        // translucent glass over maps / 3D
    val border: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val cyan: Color,
    val magenta: Color,
    val green: Color,
    val amber: Color,
    val red: Color,
    val onAccent: Color,       // text on a filled accent (selected key)
    val isLight: Boolean,
)

object AvPalettes {
    /** Unchanged from the approved mockup so the default look does not regress. */
    val GlassDark = AvColors(
        bg = Color(0xFF05070A), surface = Color(0xFF07090D), panel = Color(0xFF090C11),
        raised = Color(0xFF10151C), overlay = Color(0xCC090C11),
        border = Color(0xFF1C2430), borderSubtle = Color(0xFF131A23),
        textPrimary = Color(0xFFE6EDF3), textSecondary = Color(0xFF8A96A3), textMuted = Color(0xFF5C6773),
        cyan = Color(0xFF3FD6FF), magenta = Color(0xFFFF5AD9), green = Color(0xFF45E07C),
        amber = Color(0xFFFFB52E), red = Color(0xFFFF4A4A),
        onAccent = Color(0xFF000000), isLight = false,
    )

    /** Pitch-black surfaces, warm low-luminance primaries: keeps night vision. */
    val NightNvg = AvColors(
        bg = Color(0xFF000000), surface = Color(0xFF030101), panel = Color(0xFF070302),
        raised = Color(0xFF110705), overlay = Color(0xD9070302),
        border = Color(0xFF2E1510), borderSubtle = Color(0xFF1C0C09),
        textPrimary = Color(0xFFE8A27C), textSecondary = Color(0xFF9A5E46), textMuted = Color(0xFF66392A),
        cyan = Color(0xFFFFA347), magenta = Color(0xFFE8708C), green = Color(0xFFC2B856),
        amber = Color(0xFFFF8A1F), red = Color(0xFFFF3B2F),
        onAccent = Color(0xFF000000), isLight = false,
    )

    /** High-contrast ink on light surfaces; accents darkened to stay legible in sun. */
    val Daylight = AvColors(
        bg = Color(0xFFEEF1F5), surface = Color(0xFFF5F7FA), panel = Color(0xFFFFFFFF),
        raised = Color(0xFFE2E7EE), overlay = Color(0xE6FFFFFF),
        border = Color(0xFFA9B4C2), borderSubtle = Color(0xFFCCD4DE),
        textPrimary = Color(0xFF0A111C), textSecondary = Color(0xFF3A4656), textMuted = Color(0xFF627083),
        cyan = Color(0xFF0060A8), magenta = Color(0xFFA3128E), green = Color(0xFF0A7A34),
        amber = Color(0xFFA85F00), red = Color(0xFFC40F2B),
        onAccent = Color(0xFFFFFFFF), isLight = true,
    )

    fun of(mode: AvThemeMode): AvColors =
        if (AvThemeState.glassDeck) com.adityaapte.virtualcockpit.ui.reimagined.theme.GlassBridge.av(mode) else legacy(mode)

    /** The classic (pre-GLASS DECK) palette for a mode. */
    fun legacy(mode: AvThemeMode): AvColors = when (mode) {
        AvThemeMode.GLASS_DARK -> GlassDark
        AvThemeMode.NIGHT_NVG -> NightNvg
        AvThemeMode.DAYLIGHT -> Daylight
    }

}

/** App-wide theme mode. Snapshot state, so every composable reading a token recomposes on change. */
object AvThemeState {
    private const val KEY = "theme_mode"
    var mode by mutableStateOf(AvThemeMode.GLASS_DARK)
        private set

    /** True while the GLASS DECK root is composed: Av.* / AvType / PfdTheme derive from the glass theme. */
    var glassDeck by mutableStateOf(false)

    fun load(ctx: Context) {
        val name = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        mode = AvThemeMode.entries.firstOrNull { it.name == name } ?: AvThemeMode.GLASS_DARK
    }

    fun set(ctx: Context, m: AvThemeMode) {
        mode = m
        ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putString(KEY, m.name).apply()
    }
}

val LocalAvColors = staticCompositionLocalOf { AvPalettes.GlassDark }

/** Palette for keys and chips. Follows the active theme everywhere (every page is themed). */
@Composable
fun avKeyColors(): AvColors = AvPalettes.of(AvThemeState.mode)

/** Corner radii. */
object AvRadius { val xs = 4.dp; val sm = 8.dp; val md = 12.dp; val lg = 16.dp; val pill = 999.dp }

/** Spacing scale. */
object AvSpace { val xxs = 2.dp; val xs = 4.dp; val sm = 8.dp; val md = 12.dp; val lg = 16.dp; val xl = 24.dp }

/** Minimum touch target (Material / turbulence-friendly). */
val AvTouch = 48.dp

/**
 * Type scale. UI chrome is a clean sans; anything that ticks live uses monospace with
 * tabular numerals ("tnum") so digits never jitter as values change.
 */
object AvType {
    private val glass get() = AvThemeState.glassDeck
    private val sans: FontFamily get() = if (glass) com.adityaapte.virtualcockpit.ui.reimagined.theme.GlassFonts.sans else FontFamily.SansSerif
    private val mono: FontFamily get() = if (glass) com.adityaapte.virtualcockpit.ui.reimagined.theme.GlassFonts.mono else FontFamily.Monospace
    private const val TNUM = "tnum"

    val display: TextStyle get() = TextStyle(fontFamily = sans, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = 0.5.sp)
    val title: TextStyle get() = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = 1.sp)
    val section: TextStyle get() = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 1.sp)
    val body: TextStyle get() = TextStyle(fontFamily = sans, fontSize = 13.sp, lineHeight = 18.sp)
    val bodyLarge: TextStyle get() = TextStyle(fontFamily = sans, fontSize = 14.sp, lineHeight = 20.sp)
    val label: TextStyle get() = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 16.sp, fontFeatureSettings = TNUM)
    val labelSmall: TextStyle get() = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 11.sp, lineHeight = 14.sp, fontFeatureSettings = TNUM)
    val caption: TextStyle get() = TextStyle(fontFamily = sans, fontSize = 12.sp, lineHeight = 16.sp)
    val telemetryLarge: TextStyle get() = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 26.sp, fontFeatureSettings = TNUM)
    val telemetryMedium: TextStyle get() = TextStyle(fontFamily = mono, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 20.sp, fontFeatureSettings = TNUM)
    val telemetrySmall: TextStyle get() = TextStyle(fontFamily = mono, fontSize = 11.sp, lineHeight = 14.sp, fontFeatureSettings = TNUM)

    /** Raw sizes for the dense instrument readouts that pick size by screen class. */
    val xs = 9.sp; val sm = 10.sp; val md = 11.sp; val base = 12.sp; val lg = 13.sp; val xl = 14.sp
    val xl2 = 15.sp; val xxl = 16.sp; val heading3 = 17.sp; val heading2 = 18.sp; val heading1 = 19.sp
    val titleSize = 20.sp; val telemetryXl = 22.sp; val displayS = 28.sp; val displayL = 30.sp
}

private fun colorScheme(c: AvColors): ColorScheme {
    val base = if (c.isLight) lightColorScheme() else darkColorScheme()
    return base.copy(
        primary = c.cyan, onPrimary = c.onAccent, secondary = c.magenta, onSecondary = c.onAccent,
        tertiary = c.green, error = c.red, onError = c.onAccent,
        background = c.bg, onBackground = c.textPrimary, surface = c.panel, onSurface = c.textPrimary,
        surfaceVariant = c.raised, onSurfaceVariant = c.textSecondary, outline = c.border, outlineVariant = c.borderSubtle,
    )
}

private fun materialTypography() = Typography(
    displaySmall = AvType.display, titleLarge = AvType.title, titleMedium = AvType.section,
    bodyLarge = AvType.bodyLarge, bodyMedium = AvType.body, bodySmall = AvType.caption,
    labelLarge = AvType.label, labelMedium = AvType.labelSmall, labelSmall = AvType.telemetrySmall,
)

/** Root theme: Material3 scheme + typography + avionics tokens for the given mode. */
@Composable
fun AvTheme(mode: AvThemeMode = AvThemeState.mode, content: @Composable () -> Unit) {
    val colors = AvPalettes.of(mode)
    CompositionLocalProvider(LocalAvColors provides colors) {
        MaterialTheme(colorScheme = colorScheme(colors), typography = materialTypography(), content = content)
    }
}

/**
 * Theme tokens used across the app. They read the live theme, so every page follows the selected
 * mode (GLASS_DARK / NIGHT_NVG / DAYLIGHT). Composables reading them recompose on a mode change.
 */
object Av {
    private val c get() = AvPalettes.of(AvThemeState.mode)
    val bg: Color get() = c.bg
    val surface: Color get() = c.surface
    val panel: Color get() = c.panel
    val raised: Color get() = c.raised
    val overlay: Color get() = c.overlay
    val line: Color get() = c.border
    val lineSubtle: Color get() = c.borderSubtle
    val text: Color get() = c.textPrimary
    val dim: Color get() = c.textSecondary
    val muted: Color get() = c.textMuted
    val onAccent: Color get() = c.onAccent

    val cyan: Color get() = c.cyan
    val magenta: Color get() = c.magenta
    val green: Color get() = c.green
    val amber: Color get() = c.amber
    val red: Color get() = c.red

    val mono: FontFamily get() =
        if (AvThemeState.glassDeck) com.adityaapte.virtualcockpit.ui.reimagined.theme.GlassFonts.mono else FontFamily.Monospace
}


/** True on phone-width screens (cover screen, S23-class phones): controls and text shrink there. */
@Composable
fun isCompact(): Boolean = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 600

/** Small annunciator tile: coloured text in a hairline box. */
@Composable
fun AnnTile(text: String, color: Color, modifier: Modifier = Modifier, filled: Boolean = false) {
    Box(
        modifier = modifier
            .border(1.dp, if (filled) color else color.copy(alpha = 0.55f), RoundedCornerShape(AvRadius.xs))
            .background(if (filled) color else Color.Transparent, RoundedCornerShape(AvRadius.xs))
            .padding(horizontal = if (isCompact()) 4.dp else 6.dp, vertical = if (isCompact()) 1.dp else 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (filled) Av.onAccent else color,
            style = AvType.labelSmall.copy(fontSize = if (isCompact()) AvType.sm else AvType.md),
            maxLines = 1
        )
    }
}

/**
 * Softkey / setting key. The touch target is always at least 48 x 48 dp (turbulence-friendly);
 * on phone-width screens the drawn key stays compact and the extra target is transparent padding.
 */
@Composable
fun AvButton(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    color: Color = Color.Unspecified,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val compact = isCompact()
    val k = avKeyColors()
    val color = if (color == Color.Unspecified) k.cyan else color
    val fg = when {
        !enabled -> k.textSecondary
        selected -> k.onAccent
        else -> color
    }
    val shape = RoundedCornerShape(AvRadius.sm)
    // Outer box: the 48 dp touch target (clickable). Inner box: the drawn key.
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = AvTouch, minHeight = AvTouch)
            // Switched-off keys say so to accessibility services too (not only greyed text).
            .semantics(mergeDescendants = true) { if (!enabled) { disabled(); stateDescription = "switched off" } }
            .clickable(enabled = enabled) { onClick() }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .defaultMinSize(minWidth = if (compact) 40.dp else 48.dp, minHeight = if (compact) 36.dp else 42.dp)
                .background(if (selected) color else k.raised, shape)
                .border(1.dp, if (selected) color else k.border, shape)
                .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 4.dp else 6.dp)
        ) {
            Text(label, color = fg, style = AvType.label.copy(fontSize = if (compact) AvType.base else AvType.lg), maxLines = 1)
        }
    }
}


/** Small tool chip for page toolbars (zoom, FIT, DAY/NIGHT): keeps the page focused on its content. */
@Composable
fun AvChip(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    color: Color = Color.Unspecified,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val k = avKeyColors()
    val color = if (color == Color.Unspecified) k.cyan else color
    val fg = when { !enabled -> k.textSecondary; selected -> k.onAccent; else -> color }
    val shape = RoundedCornerShape(AvRadius.xs + 2.dp)
    // 48 dp touch target around a compact drawn chip, so toolbars stay visually dense.
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = AvTouch, minHeight = AvTouch)
            .clickable(enabled = enabled) { onClick() }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .defaultMinSize(minWidth = 36.dp, minHeight = 30.dp)
                .background(if (selected) color else k.raised, shape)
                .border(1.dp, if (selected) color else k.border, shape)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(label, color = fg, style = AvType.labelSmall, maxLines = 1)
        }
    }
}

/** One-line header that expands to show secondary text (notes, sources, assumptions). */
@Composable
fun Accordion(title: String, color: Color = Av.dim, startOpen: Boolean = false, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(title) { androidx.compose.runtime.mutableStateOf(startOpen) }
    androidx.compose.foundation.layout.Column(modifier) {
        androidx.compose.foundation.layout.Row(
            Modifier.heightIn(min = AvTouch).clickable { open = !open }.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text((if (open) "▾ " else "▸ ") + title, color = color, style = AvType.labelSmall,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (open) androidx.compose.foundation.layout.Box(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp)) { content() }
    }
}
