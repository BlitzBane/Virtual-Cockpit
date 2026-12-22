package com.adityaapte.virtualcockpit.ui.reimagined.hud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.navmath.AltitudeSource
import com.adityaapte.virtualcockpit.flightdata.AttitudeSource
import com.adityaapte.virtualcockpit.navmath.HeadingSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.ui.reimagined.theme.*
import kotlin.math.roundToInt

/** Formatting shared by the HUD and chips (pure, tested). */
object HudFormat {
    fun alt(ft: Double?): String = ft?.let { if (it >= 18_000) "FL%03d".format((it / 100).roundToInt()) else "%,d".format(it.roundToInt()) } ?: "----"
    fun spd(kt: Double?): String = kt?.roundToInt()?.toString() ?: "---"
    fun hdg(deg: Double?): String = deg?.let { "%03d°".format(((it.roundToInt() % 360) + 360) % 360) } ?: "---°"
    fun vs(fpm: Double?): String = fpm?.let { (if (it >= 0) "+" else "−") + "%,d".format(kotlin.math.abs((it / 10).roundToInt() * 10)) } ?: "----"
}

/**
 * Borderless optical HUD (SPEC §5.2) drawn over the 3D world: heading arc, pitch ladder (0.018·H px
 * per degree), roll scale, flight-path marker, speed / altitude ribbons with readout drums, VSI,
 * crimson ✕ flags when a source is missing, and source tags. DECLUTTER keeps only the horizon,
 * flight-path marker, speed / altitude / heading readouts and failure flags; FULL adds the rest. Tap targets: altitude → QNH,
 * heading → FMS, source tag → Instruments.
 */
@Composable
fun OpticalHudOverlay(
    navRaw: NavData,
    modifier: Modifier = Modifier,
    declutter: Boolean = false,
    onAltTap: () -> Unit = {},
    onHeadingTap: () -> Unit = {},
    onSourceTap: () -> Unit = {},
    /** Space below the source line: the command pill's height when the HUD runs under it, small in a split pane. */
    bottomClear: androidx.compose.ui.unit.Dp = 96.dp,
) {
    // Tapes and readouts at display rate between 1 Hz fixes (as on the standard PFD).
    val smoother = remember { com.adityaapte.virtualcockpit.NavSmoother() }
    val tick = com.adityaapte.virtualcockpit.rememberFrameTick(navRaw.gpsValid, 33L)
    tick.value
    val nav = if (navRaw.gpsValid) smoother.sample(navRaw) else navRaw
    val t = G.t
    val tm = rememberTextMeasurer()
    val ink = t.ink
    val glow = t.guidance
    val attOk = nav.attitudeSource != AttitudeSource.NONE && nav.pitchDeg != null && nav.rollDeg != null
    val hdgOk = nav.headingSource != HeadingSource.NONE && nav.displayHeadingMagDeg != null
    val altOk = nav.altitudeSource != AltitudeSource.NONE && nav.indicatedAltitudeFt != null
    val held = altOk && nav.altitudeHeld
    val gs = nav.groundSpeedKt
    val numStyle = GlassType.numeral.copy(color = ink)
    val microStyle = GlassType.microNumeral.copy(color = t.inkDim)
    // Clipped to its own pane: the full-width horizon crossed into the map pane (Fold test build 271).
    Box(modifier.fillMaxSize().clipToBounds()) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width; val h = size.height
            val c = Offset(w / 2, h * 0.48f)
            val stroke = 1.6.dp.toPx()
            // The ladder and horizon live in the band between the heading readout and the source line, so a
            // rung label never sits under the HDG box, the pills or the credit (Fold screenshot, build 271).
            val bandTop = HUD_HDG_BOX_BOTTOM.toPx()
            val bandBottom = h - (bottomClear + if (declutter) 0.dp else HUD_SOURCE_LINE).toPx()
            // ── Attitude: pitch ladder + horizon, rotated by roll ──
            if (attOk) clipRect(0f, bandTop, w, bandBottom.coerceAtLeast(bandTop + 1f)) {
                val pxPerDeg = 0.018f * h
                val pitch = nav.pitchDeg!!.toFloat(); val roll = nav.rollDeg!!.toFloat()
                val horizonRot = com.adityaapte.virtualcockpit.navmath.PfdGeometry.horizonRotationDeg(roll.toDouble()).toFloat()
                rotate(horizonRot, c) {
                    translate(0f, pitch * pxPerDeg) {
                        // Horizon line across the whole view (as on a real HUD), gap for the flight path marker,
                        // with a dark under-stroke so it reads over bright haze (short ends vanished on the
                        // narrow cover screen in DECLUTTER, build 264).
                        val reach = maxOf(w, h)
                        for ((x0, x1) in listOf(c.x - reach to c.x - w * 0.06f, c.x + w * 0.06f to c.x + reach)) {
                            drawLine(Color.Black.copy(alpha = 0.45f), Offset(x0, c.y), Offset(x1, c.y), stroke * 3f)
                            drawLine(ink.copy(alpha = 0.95f), Offset(x0, c.y), Offset(x1, c.y), stroke * 1.2f)
                        }
                        if (!declutter) for (deg in listOf(-20, -10, -5, 5, 10, 20)) {
                            val y = c.y - deg * pxPerDeg
                            val half = if (deg % 10 == 0) w * 0.08f else w * 0.04f
                            // Negative (nose-down) rungs dashed, as on Boeing and Airbus HUDs.
                            val fx = if (deg < 0) androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 7f)) else null
                            drawLine(ink.copy(alpha = 0.6f), Offset(c.x - half, y), Offset(c.x - half * 0.35f, y), stroke * 0.8f, pathEffect = fx)
                            drawLine(ink.copy(alpha = 0.6f), Offset(c.x + half * 0.35f, y), Offset(c.x + half, y), stroke * 0.8f, pathEffect = fx)
                            if (deg % 10 == 0) hudText(tm, "${kotlin.math.abs(deg)}", Offset(c.x + half + 6f, y - 14f), microStyle)
                        }
                    }
                }
                // Roll scale + pointer (FULL only)
                val r = h * 0.30f
                if (!declutter) for (a in listOf(-60, -45, -30, -20, -10, 0, 10, 20, 30, 45, 60)) rotate(a.toFloat(), c) {
                    drawLine(ink.copy(alpha = 0.6f), Offset(c.x, c.y - r), Offset(c.x, c.y - r - if (a % 30 == 0) 14f else 8f), stroke)
                }
                // Sky pointer, same convention as the PFD (737 / A320).
                if (!declutter) rotate(com.adityaapte.virtualcockpit.navmath.PfdGeometry.bankPointerRotationDeg(roll.toDouble()).toFloat(), c) {
                    val p = Path().apply { moveTo(c.x, c.y - r + 2f); lineTo(c.x - 9f, c.y - r + 16f); lineTo(c.x + 9f, c.y - r + 16f); close() }
                    drawPath(p, glow)
                }
                // Flight-path marker: where the aircraft is going. Below the nose by (pitch - flight path
                // angle), right of it by the drift; on the boresight when pitch is GPS-derived.
                val trueHdg = nav.magHeadingDeg?.let { it + (nav.declinationDeg ?: 0.0) }
                val drift = if (nav.headingSource == HeadingSource.TRACK) null else com.adityaapte.virtualcockpit.navmath.PfdGeometry.driftDeg(nav.trackDeg, trueHdg)
                val (fdx, fdy) = com.adityaapte.virtualcockpit.navmath.PfdGeometry.fpmOffsetDeg(pitch.toDouble(), nav.vsiFpm, gs, drift)
                val fp = Offset(c.x + fdx.toFloat() * pxPerDeg, c.y + fdy.toFloat() * pxPerDeg)
                drawCircle(Color.Black.copy(alpha = 0.4f), 9.dp.toPx() / 2, fp, style = Stroke(stroke * 2.5f))
                drawCircle(glow, 9.dp.toPx() / 2, fp, style = Stroke(stroke))
                drawLine(glow, Offset(fp.x - 22f, fp.y), Offset(fp.x - 6f, fp.y), stroke)
                drawLine(glow, Offset(fp.x + 6f, fp.y), Offset(fp.x + 22f, fp.y), stroke)
                drawLine(glow, Offset(fp.x, fp.y - 6f), Offset(fp.x, fp.y - 14f), stroke)
            }
            if (!attOk) flag(this, c, "ATT", t.alert, tm)
            // ── Heading arc (top) ──
            // Tape at the very top (10 dp), clear above the HDG box at 46 dp; half-width kept clear of the 48 dp HUD
            // chip in the corner (the bug hid under the old HUD|PFD switch, Fold test build 274).
            val hy = 10.dp.toPx()
            val tapeHalf = minOf(w * 0.25f, w / 2 - 72.dp.toPx()).coerceAtLeast(60.dp.toPx())
            if (hdgOk) {
                if (!declutter) {
                val hd = nav.displayHeadingMagDeg!!
                val span = 60.0; val pxPer = tapeHalf / 30f
                var d = (kotlin.math.floor((hd - span / 2) / 5) * 5)
                while (d <= hd + span / 2) {
                    val x = c.x + ((d - hd).toFloat() * pxPer)
                    val major = ((d % 10) + 10) % 10 == 0.0
                    drawLine(ink.copy(alpha = 0.7f), Offset(x, hy), Offset(x, hy + if (major) 14f else 7f), stroke)
                    if (((d % 30) + 30) % 30 == 0.0 && kotlin.math.abs(x - c.x) > HUD_HDG_LABEL_GAP.toPx()) {
                        val v = (((d.roundToInt() % 360) + 360) % 360) / 10
                        hudText(tm, when (v) { 0 -> "N"; 9 -> "E"; 18 -> "S"; 27 -> "W"; else -> v.toString() }, Offset(x - 8f, hy + 16f), microStyle)
                    }
                    d += 5
                }
                }
                // Track diamond (where the aircraft is going) and the magenta bearing to the active fix, on the
                // tape in both modes; pinned to the tape end when off scale.
                val hd = nav.displayHeadingMagDeg!!
                val pxPerDeg = tapeHalf / 30f
                fun xFor(deg: Double): Float {
                    val dd = (((deg - hd) % 360.0) + 540.0) % 360.0 - 180.0
                    return c.x + dd.coerceIn(-30.0, 30.0).toFloat() * pxPerDeg
                }
                val decl = nav.declinationDeg ?: 0.0
                val trk = nav.validTrackDeg?.takeIf { (gs ?: 0.0) >= 5.0 }
                if (trk != null) {
                    val x = xFor(trk - decl); val y = hy + 5.dp.toPx(); val r = 5.dp.toPx()
                    val dia = Path().apply { moveTo(x, y - r); lineTo(x + r, y); lineTo(x, y + r); lineTo(x - r, y); close() }
                    drawPath(dia, Color.Black.copy(alpha = 0.45f), style = Stroke(stroke * 2.5f))
                    drawPath(dia, glow, style = Stroke(stroke))
                }
                val fix = nav.directTo.legTo
                val la = nav.lat; val lo = nav.lon
                if (fix != null && fix.ident != "POS" && la != null && lo != null) {
                    val brg = com.adityaapte.virtualcockpit.navmath.initialBearingDeg(la, lo, fix.lat, fix.lon) - decl
                    val x = xFor(brg); val b = 6.dp.toPx()
                    val bug = Path().apply { moveTo(x - b, hy - b); lineTo(x + b, hy - b); lineTo(x + b, hy); lineTo(x + b * 0.4f, hy);
                        lineTo(x, hy + b * 0.6f); lineTo(x - b * 0.4f, hy); lineTo(x - b, hy); close() }
                    drawPath(bug, HUD_MAGENTA)
                }
            } else flag(this, Offset(c.x, hy + 20f), "HDG", t.alert, tm)
            // ── Ribbons ──
            if (!declutter) ribbon(this, Offset(w * 0.08f, c.y), h * 0.5f, gs, 10.0, ink, tm, microStyle)
            // The altitude numbers sit right of the tape: in a narrow pane they ran off the edge (cover landscape split,
            // Fold test build 349). Keep room for five digits before the VSI needle.
            val altLabelW = tm.measure("45000", microStyle, softWrap = false, maxLines = 1).size.width
            val altX = minOf(w * 0.92f, w * 0.975f - 10f - 4.dp.toPx() - altLabelW - 10f)
            if (altOk) { if (!declutter) ribbon(this, Offset(altX, c.y), h * 0.5f, nav.indicatedAltitudeFt, 100.0, if (held) t.caution else ink, tm, microStyle) }
            else flag(this, Offset(w * 0.88f, c.y), "ALT", t.alert, tm)
            // ── VSI needle (right of alt) ──
            if (!declutter) nav.vsiFpm?.let { vs ->
                val x = w * 0.975f; val len = h * 0.18f
                val k = (vs / 2000.0).coerceIn(-1.0, 1.0).toFloat()
                drawLine(t.inkFaint, Offset(x, c.y - len), Offset(x, c.y + len), stroke)
                drawLine(glow, Offset(x - 10f, c.y), Offset(x, c.y - k * len), stroke * 1.4f)
            }
        }
        // Readout drums with tap targets (48 dp+)
        Readout(HudFormat.spd(gs), "GS KT", Modifier.align(Alignment.CenterStart).padding(start = 8.dp), numStyle)
        // A held GPS altitude (no fix in a pressurised cabin) is amber and tagged HOLD, never shown as live.
        // After landing a QNH still set for the departure reads "QNH 1015 DEP" in amber until it is reset.
        Readout(if (altOk) HudFormat.alt(nav.indicatedAltitudeFt) else "✕", if (held) "ALT HOLD" else "QNH ${nav.qnhHpa.roundToInt()}" + if (nav.qnhStale) " DEP" else "",
            Modifier.align(Alignment.CenterEnd).padding(end = 22.dp)
                .clickable(remember { MutableInteractionSource() }, null, onClick = onAltTap)
                .semantics { contentDescription = "Altitude, set QNH" }, when { !altOk -> numStyle.copy(color = t.alert); held -> numStyle.copy(color = t.caution); else -> numStyle },
            labelColor = if (nav.qnhStale && !held) t.caution else null)
        Readout(if (hdgOk) HudFormat.hdg(nav.displayHeadingMagDeg) else "✕", if (nav.headingSource == HeadingSource.TRACK) "TRK" else "HDG",
            Modifier.align(Alignment.TopCenter).padding(top = 46.dp)
                .clickable(remember { MutableInteractionSource() }, null, onClick = onHeadingTap)
                .semantics { contentDescription = "Heading, open FMS" }, if (hdgOk) numStyle else numStyle.copy(color = t.alert))
        if (!declutter) Text(
            "ATT ${nav.attitudeSource.name} · ALT ${if (held) "GPS HOLD" else nav.altitudeSource.name} · HDG ${nav.headingSource.name} · VS ${HudFormat.vs(nav.vsiFpm)}",
            style = GlassType.capsule, color = t.inkDim,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomClear)
                .glass(GlassShapes.chip, GlassElevation.E1).heightIn(min = 32.dp)
                .clickable(remember { MutableInteractionSource() }, null, onClick = onSourceTap)
                .semantics { contentDescription = "Sources, open instruments" }
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun Readout(value: String, label: String, modifier: Modifier, style: TextStyle, labelColor: Color? = null) {
    Column(modifier.glass(GlassShapes.hudBox, GlassElevation.E1).defaultMinSize(minWidth = 76.dp, minHeight = 48.dp)
        .padding(horizontal = 10.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = style)
        Text(label, style = GlassType.capsule.copy(fontSize = 9.sp), color = labelColor ?: G.t.inkDim)
    }
}

private fun flag(s: DrawScope, at: Offset, text: String, color: Color, tm: androidx.compose.ui.text.TextMeasurer) = with(s) {
    val r = 14.dp.toPx()
    drawLine(color, Offset(at.x - r, at.y - r), Offset(at.x + r, at.y + r), 3.dp.toPx())
    drawLine(color, Offset(at.x + r, at.y - r), Offset(at.x - r, at.y + r), 3.dp.toPx())
    hudText(tm, text, Offset(at.x - r, at.y + r + 4f), GlassType.capsule.copy(color = color))
}

/** Bottom of the HDG readout box (46 dp + its height): the ladder band starts here. */
private val HUD_HDG_BOX_BOTTOM = 112.dp
/** Height of the source line plus a gap: the ladder stops above it in FULL. */
private val HUD_SOURCE_LINE = 44.dp
/** Heading tape labels this close to the centre sit under the HDG box: skip them. */
private val HUD_HDG_LABEL_GAP = 58.dp
private val HUD_MAGENTA = Color(0xFFFF4FE0)
/** Half-height of a GS / ALT readout box: tape numbers inside it would peek out from under the box. */
private val HUD_BOX_HALF = 34.dp

private fun ribbon(s: DrawScope, center: Offset, height: Float, value: Double?, step: Double, ink: Color,
                   tm: androidx.compose.ui.text.TextMeasurer, style: TextStyle) = with(s) {
    val v = value ?: return@with
    val ticks = 10; val pxPer = height / (ticks * step).toFloat()
    drawLine(ink.copy(alpha = 0.35f), Offset(center.x, center.y - height / 2), Offset(center.x, center.y + height / 2), 1.dp.toPx())
    var m = kotlin.math.floor((v - ticks / 2 * step) / step) * step
    while (m <= v + ticks / 2 * step) {
        val y = center.y - ((m - v).toFloat() * pxPer)
        if (kotlin.math.abs(y - center.y) > HUD_BOX_HALF.toPx()) {
            drawLine(ink.copy(alpha = 0.55f), Offset(center.x - 6f, y), Offset(center.x + 6f, y), 1.dp.toPx())
            if (((m / step).roundToInt()) % 2 == 0) hudText(tm, m.roundToInt().toString(), Offset(center.x + 10f, y - 14f), style)
        }
        m += step
    }
}

/**
 * Draws text measured without constraints. The measurer overload of drawText derives
 * maxWidth/maxHeight from (canvas size - topLeft), which goes negative when a label sits
 * past the edge inside a rotate/translate and throws "maxWidth must be >= minWidth".
 */
private fun DrawScope.hudText(
    tm: androidx.compose.ui.text.TextMeasurer, text: String, topLeft: Offset, style: TextStyle,
) {
    if (!topLeft.x.isFinite() || !topLeft.y.isFinite()) return
    drawText(tm.measure(text, style, softWrap = false, maxLines = 1), topLeft = topLeft)
}
