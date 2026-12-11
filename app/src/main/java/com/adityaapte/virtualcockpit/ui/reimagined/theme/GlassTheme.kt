package com.adityaapte.virtualcockpit.ui.reimagined.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.AvThemeMode
import com.adityaapte.virtualcockpit.AvThemeState
import com.adityaapte.virtualcockpit.R
import com.adityaapte.virtualcockpit.UI_PREFS

// ─────────────────────────── GLASS DECK design tokens (SPEC §2) ───────────────────────────

/** Colour tokens for one GLASS DECK theme (SPEC §2.2). */
@Immutable
data class GlassTokens(
    val canvasTop: Color, val canvasBottom: Color,
    val glass: Color, val glassStrong: Color, val glassRaised: Color,
    val specular: Color, val specularTop: Color,
    val ink: Color, val inkDim: Color, val inkFaint: Color,
    val guidance: Color, val guidanceGlow: Color,
    val caution: Color, val valid: Color, val alert: Color,
    val skyTop: Color, val skyHorizon: Color, val terrainTint: Color, val water: Color,
    val track: List<Color>,
    val isLight: Boolean,
)

/** The three GLASS DECK themes, each persisted through the legacy [AvThemeMode] key "theme_mode". */
enum class GlassTheme(val label: String, val legacy: AvThemeMode) {
    STRATOSPHERE("Stratosphere", AvThemeMode.GLASS_DARK),
    CERAMIC("Daylight Ceramic", AvThemeMode.DAYLIGHT),
    WARM_NIGHT("Warm Night", AvThemeMode.NIGHT_NVG);

    companion object {
        fun of(mode: AvThemeMode): GlassTheme = entries.first { it.legacy == mode }
        /** The active theme (reads snapshot state, so callers recompose on change). */
        val current: GlassTheme get() = of(AvThemeState.mode)
    }
}

object GlassThemes {
    val Stratosphere = GlassTokens(
        canvasTop = Color(0xFF060A12), canvasBottom = Color(0xFF0D1526),
        glass = Color(0xBD0F1726), glassStrong = Color(0xE60B111D), glassRaised = Color(0xCC172236),
        specular = Color(0x1AFFFFFF), specularTop = Color(0x33FFFFFF),
        ink = Color(0xFFF5F7FA), inkDim = Color(0xA3F5F7FA), inkFaint = Color(0x52F5F7FA),
        guidance = Color(0xFF38BDF8), guidanceGlow = Color(0x6638BDF8),
        caution = Color(0xFFF59E0B), valid = Color(0xFF10B981), alert = Color(0xFFF43F5E),
        skyTop = Color(0xFF0B1B3F), skyHorizon = Color(0xFFF08A4B), terrainTint = Color(0xFF16233A), water = Color(0xFF070D1A),
        track = listOf(Color(0xFF10B981), Color(0xFF38BDF8), Color(0xFF8B5CF6)), isLight = false,
    )
    val Ceramic = GlassTokens(
        canvasTop = Color(0xFFF4F6F9), canvasBottom = Color(0xFFE6EAF0),
        glass = Color(0xC7FFFFFF), glassStrong = Color(0xEBFFFFFF), glassRaised = Color(0xE0F8FAFC),
        specular = Color(0x140B1220), specularTop = Color(0x66FFFFFF),
        ink = Color(0xFF0B1220), inkDim = Color(0x990B1220), inkFaint = Color(0x520B1220),
        guidance = Color(0xFF0284C7), guidanceGlow = Color(0x330284C7),
        caution = Color(0xFFB45309), valid = Color(0xFF047857), alert = Color(0xFFBE123C),
        skyTop = Color(0xFF7CB7E8), skyHorizon = Color(0xFFE8F1FA), terrainTint = Color(0xFFDCE3EC), water = Color(0xFFC8D9EA),
        track = listOf(Color(0xFF047857), Color(0xFF0284C7), Color(0xFF6D28D9)), isLight = true,
    )
    /** No blue hues anywhere: night vision. */
    val WarmNight = GlassTokens(
        canvasTop = Color(0xFF030202), canvasBottom = Color(0xFF0A0504),
        glass = Color(0xC7140806), glassStrong = Color(0xEB0E0605), glassRaised = Color(0xCC1C0C08),
        specular = Color(0x1FFF6B2B), specularTop = Color(0x33FF6B2B),
        ink = Color(0xFFFF8A4C), inkDim = Color(0x99E04826), inkFaint = Color(0x55E04826),
        guidance = Color(0xFFFF6B2B), guidanceGlow = Color(0x55FF6B2B),
        caution = Color(0xFFE04826), valid = Color(0xFFC2410C), alert = Color(0xFFFF3B1F),
        skyTop = Color(0xFF050100), skyHorizon = Color(0xFF2A0C04), terrainTint = Color(0xFF120604), water = Color(0xFF060201),
        track = listOf(Color(0xFF7C2D12), Color(0xFFE04826), Color(0xFFFF8A4C)), isLight = false,
    )

    fun of(t: GlassTheme): GlassTokens = when (t) {
        GlassTheme.STRATOSPHERE -> Stratosphere
        GlassTheme.CERAMIC -> Ceramic
        GlassTheme.WARM_NIGHT -> WarmNight
    }
}

/** Live tokens for the active theme. */
object G {
    val t: GlassTokens get() = GlassThemes.of(GlassTheme.current)
}

/** Shapes (SPEC §2.4). */
object GlassShapes {
    val chip = RoundedCornerShape(10.dp)
    val card = RoundedCornerShape(22.dp)
    val sheet = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
    val sheetSide = RoundedCornerShape(30.dp)
    val pill = RoundedCornerShape(999.dp)
    val hudBox = RoundedCornerShape(14.dp)
}

/** Touch geometry (SPEC §2.5). */
object GlassTouch {
    val min = 48.dp; val pillHeight = 64.dp; val pillLensWidth = 84.dp
    val creaseClearance = 8.dp; val edgeInset = 16.dp
}

/** Elevation levels E0..E4 (SPEC §2.6): shadow depth for the glass layers. */
enum class GlassElevation(val shadow: Dp) { E0(0.dp), E1(4.dp), E2(10.dp), E3(18.dp), E4(28.dp) }

// ─────────────────────────── Type (SPEC §2.3) ───────────────────────────

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, w: FontWeight) =
    Font(res, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))

object GlassFonts {
    /** Numerals: B612 Mono (Airbus cockpit face). */
    val mono = FontFamily(Font(R.font.b612_mono_regular, FontWeight.Normal), Font(R.font.b612_mono_bold, FontWeight.Bold))
    /** Body / labels: Inter (variable). */
    val sans = FontFamily(
        variable(R.font.inter_variable, FontWeight.Normal), variable(R.font.inter_variable, FontWeight.Medium),
        variable(R.font.inter_variable, FontWeight.SemiBold), variable(R.font.inter_variable, FontWeight.Bold),
    )
    /** Display headings: Sora (variable, geometric). */
    val display = FontFamily(
        variable(R.font.sora_variable, FontWeight.Normal), variable(R.font.sora_variable, FontWeight.SemiBold),
        variable(R.font.sora_variable, FontWeight.Bold),
    )
}

object GlassType {
    private const val NUM = "tnum, lnum"
    val heroNumeral = TextStyle(fontFamily = GlassFonts.mono, fontWeight = FontWeight.Bold, fontSize = 56.sp, lineHeight = 60.sp, fontFeatureSettings = NUM)
    val bigNumeral = TextStyle(fontFamily = GlassFonts.mono, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 38.sp, fontFeatureSettings = NUM)
    val numeral = TextStyle(fontFamily = GlassFonts.mono, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 24.sp, fontFeatureSettings = NUM)
    val microNumeral = TextStyle(fontFamily = GlassFonts.mono, fontSize = 12.sp, lineHeight = 14.sp, fontFeatureSettings = NUM)
    val display = TextStyle(fontFamily = GlassFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 44.sp, lineHeight = 50.sp)
    val headline = TextStyle(fontFamily = GlassFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp)
    val title = TextStyle(fontFamily = GlassFonts.sans, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp)
    val body = TextStyle(fontFamily = GlassFonts.sans, fontSize = 15.sp, lineHeight = 21.sp)
    val label = TextStyle(fontFamily = GlassFonts.sans, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 1.sp)
    val capsule = TextStyle(fontFamily = GlassFonts.sans, fontWeight = FontWeight.Bold, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 1.2.sp)
}

// ─────────────────────────── Glass surface (SPEC §2.6) ───────────────────────────

/**
 * Frosted-glass surface. A true backdrop blur of the live GL / MapLibre world needs a capture of a
 * SurfaceView, which Android cannot RenderEffect-blur without a new dependency, so:
 *  - API 31+: translucent glass fill + specular top-lit gradient rim + soft shadow (E-level).
 *  - API 29-30: denser [GlassTokens.glassStrong] tinted scrim (no translucency tricks) for legibility.
 */
fun Modifier.glass(
    shape: Shape = GlassShapes.card,
    level: GlassElevation = GlassElevation.E2,
    strong: Boolean = false,
    tokens: GlassTokens = G.t,
): Modifier {
    val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val fill = when {
        strong || !modern -> tokens.glassStrong
        level >= GlassElevation.E3 -> tokens.glassRaised
        else -> tokens.glass
    }
    val rim = Brush.verticalGradient(listOf(tokens.specularTop, tokens.specular, tokens.specular.copy(alpha = 0.04f)))
    return this
        .then(if (level.shadow > 0.dp) Modifier.shadow(level.shadow, shape, clip = false, ambientColor = Color.Black, spotColor = Color.Black) else Modifier)
        .background(fill, shape)
        .border(1.dp, rim, shape)
}

/** Canvas gradient for areas with no world behind them. */
fun canvasBrush(t: GlassTokens = G.t) = Brush.verticalGradient(listOf(t.canvasTop, t.canvasBottom))

// ─────────────────────────── Cockpit dimmer (Warm Night) ───────────────────────────

/** Warm Night dimmer 0.15..1.0 (default 0.6), persisted as "night_dimmer". */
object NightDimmer {
    private const val KEY = "night_dimmer"
    var level by mutableFloatStateOf(0.6f)
        private set

    fun load(ctx: Context) {
        level = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getFloat(KEY, 0.6f).coerceIn(0.15f, 1f)
    }

    fun set(ctx: Context, v: Float) {
        level = v.coerceIn(0.15f, 1f)
        ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putFloat(KEY, level).apply()
    }

    /** Black overlay alpha drawn over the whole deck (only in Warm Night). */
    val overlayAlpha: Float get() = if (GlassTheme.current == GlassTheme.WARM_NIGHT) (1f - level) * 0.85f else 0f
}
