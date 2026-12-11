package com.adityaapte.virtualcockpit

import androidx.compose.ui.graphics.Color

/**
 * Fixed, named colours for data visualisation, glass overlays and scrims.
 * These are not theme accents: they encode data series (constellations, flight phases,
 * turbulence, TAWS bands) or translucent glass over maps/3D, so they stay constant across modes.
 * Theme-dependent meaning (valid / caution / warning / pilot-set) belongs in [AvColors].
 */
object AvViz {
    val glass80 = Color(0xCC0B0F14)
    val glass90 = Color(0xE60B0F14)
    val glass70 = Color(0xB30B0F14)
    val glass60 = Color(0x990B0F14)
    val glass40 = Color(0x660B0F14)
    val glassSheet = Color(0xF0121922)
    val instrumentWell = Color(0xFF0B0F14)
    val hairline5 = Color(0x0DFFFFFF)
    val hairline8 = Color(0x14FFFFFF)
    val hairline10 = Color(0x1AFFFFFF)
    val hairline12 = Color(0x1FFFFFFF)
    val hairline15 = Color(0x26FFFFFF)
    val gridLine25 = Color(0x40FFFFFF)
    val textGhost30 = Color(0x4DE6EDF3)
    val textGlass93 = Color(0xEEE6EDF3)
    val scrim38 = Color(0x61000000)
    val scrim67 = Color(0xAA000000)
    val scrim70 = Color(0xB3000000)
    val scrim90 = Color(0xE6000000)
    val seriesYellow = Color(0xFFFFC21A)
    val seriesRed = Color(0xFFFF5A5A)
    val seriesViolet = Color(0xFFB388FF)
    val seriesOrange = Color(0xFFFF8A3D)
    val seriesDeepGreen = Color(0xFF2E7D32)
    val seriesSlate = Color(0xFF8A96A8)
    val alertRed = Color(0xFFE53935)
    val alertAmber = Color(0xFFFFB300)
    val terrainBrown = Color(0xFF6D5A3A)
    val cautionWash = Color(0x22FFB52E)
    val replaySky = Color(0xFF08182A)
    val profileWell = Color(0xFF071019)
    val rawGreen = Color(0xFF00E676)
    val rawText = Color(0xFFE0E0E0)
    val rawBg = Color(0xFF101418)
    val rawSkyBg = Color(0xFF0E1A22)
    val rawRing = Color(0xFF2A3A45)
    val rawYellow = Color(0xFFFFEB3B)
    val rawOrange = Color(0xFFFF9800)
    val rawRed = Color(0xFFFF3D00)
    val chartBannerBg = Color(0xFF120E05)
    val chartNightPaper = Color(0xFF0B0D10)
    val dialKey = Color(0xFF1A212B)
    val dialKeyEdge = Color(0xFF2E3946)
}
