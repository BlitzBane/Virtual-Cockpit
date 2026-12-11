package com.adityaapte.virtualcockpit

import androidx.compose.ui.graphics.Color

/**
 * Named colours for glass overlays, scrims, wells and data series. Everything except the modal
 * scrims follows the active theme, so every page (GNSS raw, NERDS, FMS, charts, map overlays)
 * reads correctly in GLASS_DARK, NIGHT_NVG and DAYLIGHT.
 * Data-series colours keep their identity per mode (yellow stays "yellow-ish") but are
 * dimmed/warmed for NVG and deepened for contrast on DAYLIGHT's light surfaces.
 */
object AvViz {
    private val mode get() = AvThemeState.mode
    private val c get() = AvPalettes.of(mode)
    private fun pick(glass: Long, nvg: Long, day: Long) = Color(
        when (mode) { AvThemeMode.GLASS_DARK -> glass; AvThemeMode.NIGHT_NVG -> nvg; AvThemeMode.DAYLIGHT -> day }
    )

    // Glass over maps / 3D / panes: tinted from the theme's panel colour.
    val glass80: Color get() = c.panel.copy(alpha = 0.80f)
    val glass90: Color get() = c.panel.copy(alpha = 0.90f)
    val glass70: Color get() = c.panel.copy(alpha = 0.70f)
    val glass60: Color get() = c.panel.copy(alpha = 0.60f)
    val glass40: Color get() = c.panel.copy(alpha = 0.40f)
    val glassSheet: Color get() = c.raised.copy(alpha = 0.94f)
    val instrumentWell: Color get() = c.surface

    // Hairlines / grid / ghost text: tinted from the theme's ink.
    val hairline5: Color get() = c.textPrimary.copy(alpha = 0.05f)
    val hairline8: Color get() = c.textPrimary.copy(alpha = 0.08f)
    val hairline10: Color get() = c.textPrimary.copy(alpha = 0.10f)
    val hairline12: Color get() = c.textPrimary.copy(alpha = 0.12f)
    val hairline15: Color get() = c.textPrimary.copy(alpha = 0.15f)
    val gridLine25: Color get() = c.textPrimary.copy(alpha = 0.25f)
    val textGhost30: Color get() = c.textPrimary.copy(alpha = 0.30f)
    val textGlass93: Color get() = c.textPrimary.copy(alpha = 0.93f)

    // Modal scrims dim whatever is underneath; black works in every mode.
    val scrim38 = Color(0x61000000)
    val scrim67 = Color(0xAA000000)
    val scrim70 = Color(0xB3000000)
    val scrim90 = Color(0xE6000000)

    // Data series (constellations, flight phases, turbulence, signal strength).
    val seriesYellow: Color get() = pick(0xFFFFC21A, 0xFFD9A441, 0xFF9A6B00)
    val seriesRed: Color get() = pick(0xFFFF5A5A, 0xFFE0503A, 0xFFC0262D)
    val seriesViolet: Color get() = pick(0xFFB388FF, 0xFFB0707A, 0xFF5B3FB0)
    val seriesOrange: Color get() = pick(0xFFFF8A3D, 0xFFE87A30, 0xFFB5520A)
    val seriesDeepGreen: Color get() = pick(0xFF2E7D32, 0xFF7A7A30, 0xFF1E6B25)
    val seriesSlate: Color get() = pick(0xFF8A96A8, 0xFF8A5A46, 0xFF4F5B6B)
    val alertRed: Color get() = pick(0xFFE53935, 0xFFE0402F, 0xFFC0182A)
    val alertAmber: Color get() = pick(0xFFFFB300, 0xFFE89020, 0xFFA86A00)
    val terrainBrown: Color get() = pick(0xFF6D5A3A, 0xFF4A2E1C, 0xFF9C8466)
    val cautionWash: Color get() = c.amber.copy(alpha = 0.13f)

    // Wells behind charts / replay / VSD.
    val replaySky: Color get() = pick(0xFF08182A, 0xFF0A0403, 0xFFE4EDF7)
    val profileWell: Color get() = pick(0xFF071019, 0xFF050202, 0xFFEEF3F8)

    // GNSS raw screen: now on theme tokens (was a fixed "terminal green" look).
    val rawGreen: Color get() = c.green
    val rawText: Color get() = c.textPrimary
    val rawBg: Color get() = c.bg
    val rawSkyBg: Color get() = c.surface
    val rawRing: Color get() = c.border
    val rawYellow: Color get() = seriesYellow
    val rawOrange: Color get() = seriesOrange
    val rawRed: Color get() = c.red

    // Charts and the QNH dial.
    val chartBannerBg: Color get() = c.amber.copy(alpha = 0.10f).compositeOverSafe(c.panel)
    val chartNightPaper: Color get() = pick(0xFF0B0D10, 0xFF050202, 0xFF0B0D10)
    val dialKey: Color get() = c.raised
    val dialKeyEdge: Color get() = c.border
}

/** Alpha-composite a translucent colour over an opaque background (no Compose dependency on Canvas). */
private fun Color.compositeOverSafe(bg: Color): Color {
    val a = alpha
    return Color(red * a + bg.red * (1 - a), green * a + bg.green * (1 - a), blue * a + bg.blue * (1 - a), 1f)
}
