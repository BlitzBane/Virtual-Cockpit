package com.adityaapte.virtualcockpit.ui.reimagined.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.adityaapte.virtualcockpit.AvColors
import com.adityaapte.virtualcockpit.AvThemeMode
import com.adityaapte.virtualcockpit.PfdPalette
import com.adityaapte.virtualcockpit.PfdPalettes

/**
 * Thin colour bridge: while the GLASS DECK root is active (AvThemeState.glassDeck), every legacy
 * pane that reads Av.* / PfdTheme gets colours derived from the active glass theme, so FMS, Nearest,
 * Charts, Nerds, GNSS Raw, Settings... sit cohesively inside glass sheets. Meaning is preserved:
 * cyan/magenta -> guidance, green -> valid, amber -> caution, red -> alert, text -> ink.
 * The classic root never sets the flag, so its colours are untouched.
 */
object GlassBridge {
    private val avCache = HashMap<GlassTheme, AvColors>()
    private val pfdCache = HashMap<GlassTheme, PfdPalette>()

    fun av(mode: AvThemeMode): AvColors = GlassTheme.of(mode).let { th -> avCache.getOrPut(th) { buildAv(GlassThemes.of(th)) } }
    fun pfd(mode: AvThemeMode): PfdPalette = GlassTheme.of(mode).let { th -> pfdCache.getOrPut(th) { buildPfd(th, GlassThemes.of(th)) } }

    internal fun buildAv(t: GlassTokens): AvColors {
        // Panes are hosted inside a glass sheet: their own opaque backgrounds become the glass itself.
        val base = t.canvasBottom
        return AvColors(
            bg = Color.Transparent,
            surface = Color.Transparent,
            panel = t.glassRaised.copy(alpha = 0.55f).compositeOver(base).copy(alpha = 0.6f),
            raised = t.glassRaised,
            overlay = t.glassStrong,
            border = t.specularTop,
            borderSubtle = t.specular,
            textPrimary = t.ink,
            textSecondary = t.inkDim,
            textMuted = t.inkFaint,
            cyan = t.guidance,
            // Active route stays distinct from pilot-set cyan: the far end of the track gradient.
            magenta = t.track.last(),
            green = t.valid,
            amber = t.caution,
            red = t.alert,
            onAccent = if (t.isLight) Color.White else t.canvasTop,
            isLight = t.isLight,
        )
    }

    private fun buildPfd(th: GlassTheme, t: GlassTokens): PfdPalette {
        val legacy = PfdPalettes.legacy(th.legacy)
        return legacy.copy(
            green = t.valid, magenta = t.track.last(), amber = t.caution, red = t.alert, cyan = t.guidance,
            tapeBg = t.glassStrong.copy(alpha = 0.72f), glassSheen = t.specular, bezelHi = t.specularTop, bezelLo = t.specular,
            frame = t.canvasTop, roseBg = t.glassStrong, qnhBg = t.glassRaised,
            // Ceramic keeps white PFD ink on its blue sky; Warm Night keeps its amber ink.
            ink = if (th == GlassTheme.CERAMIC) legacy.ink else t.ink,
        )
    }
}
