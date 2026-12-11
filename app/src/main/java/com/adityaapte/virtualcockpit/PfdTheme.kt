package com.adityaapte.virtualcockpit

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * PFD colours per theme. Semantics never change between modes: cyan = pilot-set, magenta = nav/CDI/trend,
 * green = valid, amber = caution, red = flags; the symbol (aircraft, roll pointer) is the brightest warm tone.
 */
@Immutable
data class PfdPalette(
    val skyTop: Color, val skyMid: Color, val skyHorizon: Color, val skyHaze: Color,
    val gndHorizon: Color, val gndMid: Color, val gndBottom: Color, val horizonGlow: Color,
    val ink: Color, val void: Color, val symbol: Color, val rollPointer: Color,
    val tapeBg: Color, val tapeLine: Color, val glassSheen: Color, val pointerBg: Color,
    val muted: Color, val textSoft: Color, val scaleLabel: Color, val rangeLabel: Color,
    val green: Color, val greenText: Color, val magenta: Color, val amber: Color, val red: Color, val cyan: Color,
    val frame: Color, val bezelHi: Color, val bezelLo: Color,
    val flagBg: Color, val attFailBg: Color, val selBg: Color, val qnhBg: Color,
    val srcBgFallback: Color, val srcBgGps: Color, val srcBgNeutral: Color,
    val roseBg: Color, val roseRing: Color, val terrainRed: Color, val terrainAmber: Color,
)

object PfdPalettes {
    /** The approved PFD colours, plus the new gradient stops / bezel. */
    val GlassDark = PfdPalette(
        skyTop = Color(0xFF1B4F8F), skyMid = Color(0xFF2E6CB2), skyHorizon = Color(0xFF4A8BD0), skyHaze = Color(0xFF79AEE3),
        gndHorizon = Color(0xFF6F4B2A), gndMid = Color(0xFF5A3C21), gndBottom = Color(0xFF3F2A17), horizonGlow = Color(0x55FFFFFF),
        ink = Color(0xFFFFFFFF), void = Color(0xFF000000), symbol = Color(0xFFFFC21A), rollPointer = Color(0xFFFFD23F),
        tapeBg = Color(0xA8000000), tapeLine = Color(0x30FFFFFF), glassSheen = Color(0x14FFFFFF), pointerBg = Color(0xFF000000),
        muted = Color(0xFF9FB0C4), textSoft = Color(0xFFDFE6EE), scaleLabel = Color(0xFFC9D4E2), rangeLabel = Color(0xFF9AA4B2),
        green = Color(0xFF45E07C), greenText = Color(0xFF8FF0B1), magenta = Color(0xFFFF5AD9), amber = Color(0xFFFFB52E),
        red = Color(0xFFFF4A4A), cyan = Color(0xFF3FD6FF),
        frame = Color(0xFF05070A), bezelHi = Color(0x40C9D4E2), bezelLo = Color(0x14C9D4E2),
        flagBg = Color(0xB0000000), attFailBg = Color(0xFF0A0D12), selBg = Color(0xE6000000), qnhBg = Color(0xFF0A1A24),
        srcBgFallback = Color(0xFF2A1E05), srcBgGps = Color(0xFF0B2A1A), srcBgNeutral = Color(0xFF11161E),
        roseBg = Color(0xFF0B0F15), roseRing = Color(0x40FFFFFF), terrainRed = Color(0x99E0201B), terrainAmber = Color(0x88E6B800),
    )

    /** Dark-adapted: dim desaturated sky/ground, warm amber ink, nothing brighter than it needs to be. */
    val NightNvg = PfdPalette(
        skyTop = Color(0xFF0B0608), skyMid = Color(0xFF160B0A), skyHorizon = Color(0xFF26130D), skyHaze = Color(0xFF3A1D12),
        gndHorizon = Color(0xFF2A160A), gndMid = Color(0xFF1C0F07), gndBottom = Color(0xFF0C0603), horizonGlow = Color(0x33FFA347),
        ink = Color(0xFFE8A27C), void = Color(0xFF000000), symbol = Color(0xFFFFB347), rollPointer = Color(0xFFFFC266),
        tapeBg = Color(0xC0000000), tapeLine = Color(0x40E8A27C), glassSheen = Color(0x0AE8A27C), pointerBg = Color(0xFF000000),
        muted = Color(0xFF9A5E46), textSoft = Color(0xFFD0906C), scaleLabel = Color(0xFFB87A5C), rangeLabel = Color(0xFF9A5E46),
        green = Color(0xFFC2B856), greenText = Color(0xFFD4C978), magenta = Color(0xFFE8708C), amber = Color(0xFFFF8A1F),
        red = Color(0xFFFF3B2F), cyan = Color(0xFFFFA347),
        frame = Color(0xFF000000), bezelHi = Color(0x30E8A27C), bezelLo = Color(0x10E8A27C),
        flagBg = Color(0xC0000000), attFailBg = Color(0xFF050202), selBg = Color(0xE6000000), qnhBg = Color(0xFF140805),
        srcBgFallback = Color(0xFF241005), srcBgGps = Color(0xFF16140A), srcBgNeutral = Color(0xFF0E0605),
        roseBg = Color(0xFF070302), roseRing = Color(0x40E8A27C), terrainRed = Color(0x99C0201B), terrainAmber = Color(0x88B87A00),
    )

    /** Sunlight: brighter, more saturated sky/ground and more opaque tape backing for contrast. */
    val Daylight = PfdPalette(
        skyTop = Color(0xFF0F56B8), skyMid = Color(0xFF2475D6), skyHorizon = Color(0xFF4C9BEF), skyHaze = Color(0xFF8CC3F7),
        gndHorizon = Color(0xFF85501F), gndMid = Color(0xFF6A3E17), gndBottom = Color(0xFF41260D), horizonGlow = Color(0x66FFFFFF),
        ink = Color(0xFFFFFFFF), void = Color(0xFF000000), symbol = Color(0xFFFFCC00), rollPointer = Color(0xFFFFDD33),
        tapeBg = Color(0xD9000000), tapeLine = Color(0x60FFFFFF), glassSheen = Color(0x1AFFFFFF), pointerBg = Color(0xFF000000),
        muted = Color(0xFFC0CCD8), textSoft = Color(0xFFF0F4F8), scaleLabel = Color(0xFFE0E8F0), rangeLabel = Color(0xFFC0CCD8),
        green = Color(0xFF3CF07A), greenText = Color(0xFF9CF7BE), magenta = Color(0xFFFF4FE0), amber = Color(0xFFFFB000),
        red = Color(0xFFFF3B3B), cyan = Color(0xFF33E0FF),
        frame = Color(0xFF0A0F16), bezelHi = Color(0x60E0E8F0), bezelLo = Color(0x20E0E8F0),
        flagBg = Color(0xC8000000), attFailBg = Color(0xFF0C1016), selBg = Color(0xF0000000), qnhBg = Color(0xFF06202E),
        srcBgFallback = Color(0xFF332405), srcBgGps = Color(0xFF0B331F), srcBgNeutral = Color(0xFF151B24),
        roseBg = Color(0xFF0C1118), roseRing = Color(0x60FFFFFF), terrainRed = Color(0xAAE0201B), terrainAmber = Color(0x99E6B800),
    )

    fun of(mode: AvThemeMode): PfdPalette =
        if (AvThemeState.glassDeck) com.adityaapte.virtualcockpit.ui.reimagined.theme.GlassBridge.pfd(mode) else legacy(mode)

    /** The classic (pre-GLASS DECK) PFD palette. */
    fun legacy(mode: AvThemeMode): PfdPalette = when (mode) {
        AvThemeMode.GLASS_DARK -> GlassDark
        AvThemeMode.NIGHT_NVG -> NightNvg
        AvThemeMode.DAYLIGHT -> Daylight
    }
}

/**
 * Speed trend for the GS/IAS tape: 10-second look-ahead from the smoothed ground speed's rate of change.
 * Derived only from measured speed; null until two samples exist or when speed is missing.
 */
internal object PfdTrend {
    private var lastKt: Double? = null
    private var lastNs = 0L
    private var accelKtPerS = 0.0
    var speedTrendKt: Double? = null
        private set

    fun update(gsKt: Double?, nowNs: Long) {
        if (gsKt == null) { lastKt = null; speedTrendKt = null; accelKtPerS = 0.0; return }
        val prev = lastKt
        val dt = (nowNs - lastNs) / 1e9
        if (prev != null && dt in 0.005..2.0) {
            val a = (gsKt - prev) / dt
            // Low-pass (≈2 s time constant) so the vector glides instead of flickering.
            val k = (dt / 2.0).coerceIn(0.0, 1.0)
            accelKtPerS += (a - accelKtPerS) * k
            speedTrendKt = accelKtPerS * 10.0
        } else if (prev == null || dt > 2.0) {
            accelKtPerS = 0.0; speedTrendKt = null
        }
        lastKt = gsKt; lastNs = nowNs
    }
}
