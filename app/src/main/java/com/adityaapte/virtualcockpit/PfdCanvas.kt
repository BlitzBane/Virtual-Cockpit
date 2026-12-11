package com.adityaapte.virtualcockpit

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import com.adityaapte.virtualcockpit.flightdata.AttitudeSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.navmath.AltitudeMode
import com.adityaapte.virtualcockpit.navmath.AltitudeSource
import com.adityaapte.virtualcockpit.navmath.HeadingSource
import com.adityaapte.virtualcockpit.navmath.baroAltitudeM
import com.adityaapte.virtualcockpit.navmath.crossTrackNm
import com.adityaapte.virtualcockpit.navmath.desiredTrackDeg
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.trueToMagnetic
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * Primary flight display drawn on one canvas, following the approved Virtual Cockpit 2 mockup:
 * attitude with clipped ladder, GS tape, altitude tape with its source box, non-linear VSI,
 * heading arc with a magenta course group, red-X flags for every invalid source, and corner data.
 *
 * Every value names its source and nothing is drawn from a source that is not valid.
 */
@Composable
fun PfdCanvas(
    nav: NavData,
    modifier: Modifier = Modifier,
    inset: HsiInset? = null,
    onQnhTap: () -> Unit = {}
) {
    val hits = remember { PfdHits() }
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            // Tabular numerals: every digit has the same advance, so ticking readouts never jitter.
            fontFeatureSettings = "tnum"
        }
    }
    // 1 Hz GNSS values are interpolated at display rate while a fix is current (Aditya: not choppy).
    val smoother = remember { NavSmoother() }
    val tick = rememberFrameTick(nav.gpsValid)

    Canvas(
        modifier.clipToBounds().pointerInput(Unit) {
            detectTapGestures { p ->
                val q = p - hits.origin
                if (hits.qnh?.contains(q) == true) onQnhTap()
                else if (hits.hsi?.contains(q) == true) hits.onHsiTap?.invoke()
            }
        }
    ) {
        hits.onHsiTap = inset?.onRangeTap
        tick.value // re-draw every frame while active; composition is untouched
        val n = smoother.sample(nav)
        PfdTrend.update(n.groundSpeedKt, System.nanoTime())
        drawPfd(n, routeInfo(n), paint, hits, inset)
    }
}

/**
 * Moving map drawn inside the HSI rose (heading/track up, looking ahead like an arc map): route,
 * nearby airports and the Flight Pack's terrain in TAWS colours. Plain canvas drawing from data
 * already on the phone: no map tiles, no GL, cheap on battery. Tap the rose to change the range.
 */
class HsiInset(
    val rangeNm: Int,
    /** ident, lat, lon */
    val airports: List<Triple<String, Double, Double>>,
    /** lat, lon, elevation ft */
    val terrain: List<Triple<Double, Double, Int>>,
    val onRangeTap: () -> Unit,
)

private class PfdHits {
    var qnh: Rect? = null
    var hsi: Rect? = null
    var onHsiTap: (() -> Unit)? = null
    var origin: Offset = Offset.Zero
}

private class RouteInfo(
    val ident: String,
    val active: Boolean,
    val distNm: Double?,
    val eteMin: Double?,
    val dtkMag: Double?,
    val xtkNm: Double?
)

private fun routeInfo(nav: NavData): RouteInfo? {
    // Airway routes: the CDI follows the leg being flown and the target is that leg's fix.
    val to = nav.directTo.legTo ?: return null
    val lat = nav.lat
    val lon = nav.lon
    val from = nav.directTo.legFrom
    val active = nav.directTo.isActive && nav.navSource == NavSource.GPS && from != null
    val pos = if (nav.gpsValid && lat != null && lon != null) lat to lon else null
    val dist = pos?.let { distanceNm(it.first, it.second, to.lat, to.lon) }
    val gs = nav.groundSpeedKt
    val ete = if (dist != null && gs != null && gs > 40.0) dist / gs * 60.0 else null
    var dtk: Double? = null
    var xtk: Double? = null
    if (active && pos != null && from != null) {
        val decl = nav.declinationDeg ?: 0.0
        dtk = trueToMagnetic(
            desiredTrackDeg(pos.first, pos.second, from.lat, from.lon, to.lat, to.lon), decl
        )
        xtk = crossTrackNm(pos.first, pos.second, from.lat, from.lon, to.lat, to.lon)
    }
    return RouteInfo(to.ident, active, dist, ete, dtk, xtk)
}

// ---- palette (mockup) ----
// Colours come from the active theme's PFD palette (PfdPalettes in PfdTheme.kt); read per frame.
private val P get() = PfdPalettes.of(AvThemeState.mode)
private val SkyTop get() = P.skyTop
private val SkyHorizon get() = P.skyHorizon
private val GndHorizon get() = P.gndHorizon
private val GndBottom get() = P.gndBottom
private val White get() = P.ink
private val Ink get() = P.ink
private val Void get() = P.void
private val Yellow get() = P.symbol
private val RollYellow get() = P.rollPointer
private val TapeBg get() = P.tapeBg
private val TapeLine get() = P.tapeLine
private val Muted get() = P.muted
private val Green get() = P.green
private val GreenText get() = P.greenText
private val Magenta get() = P.magenta
private val Amber get() = P.amber
private val Red get() = P.red
private val Cyan get() = P.cyan
private val Dark get() = P.frame

private enum class Anchor { START, MIDDLE, END }

private fun DrawScope.text(
    paint: Paint, s: String, x: Float, y: Float, size: Float, color: Color,
    anchor: Anchor = Anchor.MIDDLE, bold: Boolean = true, maxWidth: Float = Float.MAX_VALUE
) {
    paint.textSize = size
    paint.color = color.toArgb()
    paint.isFakeBoldText = false
    paint.typeface = if (bold) BOLD else MEDIUM
    paint.textAlign = when (anchor) {
        Anchor.START -> Paint.Align.LEFT
        Anchor.MIDDLE -> Paint.Align.CENTER
        Anchor.END -> Paint.Align.RIGHT
    }
    val w = paint.measureText(s)
    if (w > maxWidth) paint.textSize = size * maxWidth / w
    drawContext.canvas.nativeCanvas.drawText(s, x, y, paint)
}

private val BOLD: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
private val MEDIUM: Typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)

private fun DrawScope.xflag(paint: Paint, x: Float, y: Float, w: Float, h: Float, label: String, u: Float) {
    drawRect(P.flagBg, Offset(x, y), Size(w, h))
    drawLine(Red, Offset(x, y), Offset(x + w, y + h), 3 * u)
    drawLine(Red, Offset(x + w, y), Offset(x, y + h), 3 * u)
    val bw = 48 * u
    val bh = 22 * u
    drawRect(Void, Offset(x + w / 2 - bw / 2, y + h / 2 - bh / 2), Size(bw, bh))
    drawRect(Red, Offset(x + w / 2 - bw / 2, y + h / 2 - bh / 2), Size(bw, bh), style = Stroke(1.5f * u))
    text(paint, label, x + w / 2, y + h / 2 + 6 * u, 15 * u, Red)
}

private fun fmtThousands(v: Int): String = "%,d".format(v)
private fun three(d: Double): String = (((d.roundToInt() % 360) + 360) % 360).let { if (it == 0) 360 else it }
    .toString().padStart(3, '0')

private fun DrawScope.drawPfd(nav: NavData, route: RouteInfo?, paint: Paint, hits: PfdHits, inset: HsiInset?) {
    drawRect(Dark, Offset.Zero, size)
    // Keep the instrument's proportions: a wide tabletop pane gets a centred PFD instead of a
    // stretched one, and a very tall pane does not spread the tapes and arc apart.
    val W = min(size.width, size.height * 1.3f)
    val H = min(size.height, W * 1.8f)
    val ox = (size.width - W) / 2f
    val oy = 0f // top-aligned: the top strip sits right under the annunciators
    hits.origin = Offset(ox, oy)
    clipRect(ox, oy, ox + W, oy + H) {
        translate(ox, oy) {
            drawPfdBox(nav, route, paint, hits, W, H, inset)
            // Glass-instrument bezel: light top edge, dark bottom edge, hairline inner rim.
            val bw = max(1.5f, min(W, H) / 260f)
            drawRoundRect(
                Brush.verticalGradient(listOf(P.bezelHi, P.bezelLo)),
                Offset(bw / 2, bw / 2), Size(W - bw, H - bw),
                androidx.compose.ui.geometry.CornerRadius(4 * bw), style = Stroke(bw)
            )
        }
    }
}

private fun DrawScope.drawPfdBox(nav: NavData, route: RouteInfo?, paint: Paint, hits: PfdHits, W: Float, H: Float, inset: HsiInset? = null) {
    val u = min(W, H * 1.1f) / 400f
    val fs = 13f * u
    val top = 28f * u
    val cx = W * 0.5f
    val cy = top + (H - top) * 0.40f
    val ppd = H * 0.0115f

    drawRect(Dark, Offset.Zero, Size(W, H))

    // ---------------- attitude ----------------
    val pitch = nav.pitchDeg
    val roll = nav.rollDeg
    val attOk = nav.attitudeSource != AttitudeSource.NONE && pitch != null && roll != null
    if (attOk) {
        val p = pitch!!.toFloat().coerceIn(-60f, 60f)
        val r = roll!!.toFloat()
        rotate(-r, Offset(cx, cy)) {
            translate(0f, p * ppd) {
                val big = max(W, H) * 3f
                // Multi-stop sky: deep zenith -> mid -> horizon haze. Ground: warm horizon -> dark earth.
                drawRect(
                    Brush.verticalGradient(
                        0f to SkyTop, 0.62f to P.skyMid, 0.94f to SkyHorizon, 1f to P.skyHaze,
                        startY = cy - H * 1.2f, endY = cy
                    ),
                    Offset(-big, cy - big), Size(3 * big, big)
                )
                drawRect(
                    Brush.verticalGradient(
                        0f to GndHorizon, 0.35f to P.gndMid, 1f to GndBottom,
                        startY = cy, endY = cy + H
                    ),
                    Offset(-big, cy), Size(3 * big, big)
                )
                // Soft glow under a crisp horizon line.
                drawLine(P.horizonGlow, Offset(-big, cy), Offset(big * 2, cy), 7 * u)
                drawLine(Ink, Offset(-big, cy), Offset(big * 2, cy), 2 * u)
            }
        }
        // Ladder, clipped to the centre box so it never runs into the tapes.
        clipRect(cx - W * 0.2f, cy - H * 0.19f, cx + W * 0.2f, cy + H * 0.15f) {
            rotate(-r, Offset(cx, cy)) {
                translate(0f, p * ppd) {
                    var k = -60.0
                    while (k <= 60.0) {
                        if (k != 0.0) {
                            val y = cy - (k * ppd).toFloat()
                            val len = when {
                                k % 10.0 == 0.0 -> W * 0.15f
                                k % 5.0 == 0.0 -> W * 0.085f
                                else -> W * 0.04f
                            }
                            drawLine(Ink, Offset(cx - len / 2, y), Offset(cx + len / 2, y), 1.6f * u)
                            if (k % 10.0 == 0.0) {
                                val s = abs(k).roundToInt().toString()
                                text(paint, s, cx - len / 2 - 6 * u, y + 4.5f * u, fs, Ink, Anchor.END)
                                text(paint, s, cx + len / 2 + 6 * u, y + 4.5f * u, fs, Ink, Anchor.START)
                            }
                        }
                        k += 2.5
                    }
                }
            }
        }
        // Bank scale.
        val br = min(W * 0.34f, H * 0.27f)
        for (a in intArrayOf(-60, -45, -30, -20, -10, 10, 20, 30, 45, 60)) {
            val l1 = if (abs(a) % 30 == 0) 14 * u else 8 * u
            val ra = Math.toRadians((a - 90).toDouble())
            val c = cos(ra).toFloat()
            val s = sin(ra).toFloat()
            drawLine(Ink, Offset(cx + br * c, cy + br * s), Offset(cx + (br + l1) * c, cy + (br + l1) * s), 2 * u)
        }
        drawArc(
            Ink, startAngle = -150f, sweepAngle = 120f, useCenter = false,
            topLeft = Offset(cx - br, cy - br), size = Size(2 * br, 2 * br), style = Stroke(1.6f * u)
        )
        drawPath(Path().apply {
            moveTo(cx, cy - br); lineTo(cx - 7 * u, cy - br - 11 * u); lineTo(cx + 7 * u, cy - br - 11 * u); close()
        }, Ink)
        rotate(-r, Offset(cx, cy)) {
            val ptr = Path().apply {
                moveTo(cx, cy - br + 2 * u); lineTo(cx - 8 * u, cy - br + 14 * u); lineTo(cx + 8 * u, cy - br + 14 * u); close()
            }
            drawPath(ptr, RollYellow)
            drawPath(ptr, Void, style = Stroke(u))
        }
        // Aircraft symbol: black outline under yellow wings.
        // Wings start outside the ladder numbers (bar half-length 0.075 W + gap + digits), so a
        // number crossing the reference line is never hidden under a wing on narrow phones.
        val b = W * 0.075f + 6 * u + paint.apply { textSize = fs }.measureText("00") + 5 * u
        val a = min(W * 0.235f, b + W * 0.1f)
        val wingL = Path().apply { moveTo(cx - a, cy); lineTo(cx - b, cy); lineTo(cx - b, cy + 12 * u) }
        val wingR = Path().apply { moveTo(cx + a, cy); lineTo(cx + b, cy); lineTo(cx + b, cy + 12 * u) }
        drawPath(wingL, Void, style = Stroke(5 * u, join = StrokeJoin.Round))
        drawPath(wingR, Void, style = Stroke(5 * u, join = StrokeJoin.Round))
        drawPath(wingL, Yellow, style = Stroke(3.2f * u, join = StrokeJoin.Round))
        drawPath(wingR, Yellow, style = Stroke(3.2f * u, join = StrokeJoin.Round))
        drawRect(Yellow, Offset(cx - 4.5f * u, cy - 4.5f * u), Size(9 * u, 9 * u))
        drawRect(Void, Offset(cx - 4.5f * u, cy - 4.5f * u), Size(9 * u, 9 * u), style = Stroke(1.5f * u))
    } else {
        drawRect(P.attFailBg, Offset.Zero, Size(W, H))
        xflag(paint, cx - W * 0.22f, cy - H * 0.2f, W * 0.44f, H * 0.36f, "ATT", u)
    }

    // ---------------- top strip ----------------
    drawRect(Dark, Offset.Zero, Size(W, top))
    val gs = nav.groundSpeedKt
    val vs = nav.vsiFpm
    val phase = when {
        gs == null -> "NO FIX"
        gs < 40.0 -> "GROUND"
        vs != null && vs > 400 -> "CLIMB"
        vs != null && vs < -400 -> "DESCENT"
        else -> "CRUISE"
    }
    val live = nav.live
    val fma = live?.last?.navModes?.let { m ->
        listOfNotNull("AP".takeIf { "autopilot" in m }, "APP".takeIf { "approach" in m }, "ALT".takeIf { "althold" in m },
            "VNAV".takeIf { "vnav" in m }, "LNAV".takeIf { "lnav" in m }).joinToString(" ")
    }?.takeIf { it.isNotEmpty() }
    text(paint, fma ?: phase, 10 * u, top - 9 * u, fs * 1.05f,
        if (fma != null) Green else when (phase) { "NO FIX" -> Red; "GROUND" -> Ink; else -> Green }, Anchor.START)
    val hz = nav.gpsRateHz
    // GPS status lives here (dot + rate); sources are on the instruments themselves.
    val mid = buildString {
        val cab = CabinSensors.state.value
        val dr = cab.drSinceS
        if (live != null) append("● ADS-B ${live.callsign ?: live.hex.uppercase()} %.0f s".format(live.ageS) + (if (live.stale) " STALE" else ""))
        else append(if (nav.gpsValid) "● GPS" else if (dr != null) "● ${cab.drSource ?: "DR"} %d:%02d".format(dr / 60, dr % 60) else "● NO GPS")
        if (live == null && nav.gpsValid && hz != null && hz > 0.05) append(" %.0f Hz".format(hz))
        if (cab.interference != null) append(" · ⚠ GNSS")
        if (nav.isDemo) append(" · DEMO")
    }
    val nfnW = 96 * u
    text(paint, mid, cx, top - 9 * u, fs * 0.85f, if (live != null) (if (live.stale) Amber else Green) else if (nav.gpsValid) Green else if (CabinSensors.state.value.drSinceS != null) Amber else Red, Anchor.MIDDLE, bold = false, maxWidth = W - nfnW * 2 - 30 * u)
    // Faint watermark, not a warning box: the safety notice is shown on first launch and in Settings.
    text(paint, "NOT FOR NAVIGATION", W - 8 * u - nfnW / 2, top - 9.5f * u, fs * 0.7f, Muted.copy(alpha = 0.55f), bold = false, maxWidth = nfnW)

    // Attitude source label on the instrument when it is GPS-derived (like the tape source boxes).
    if (attOk && nav.attitudeSource == AttitudeSource.GPS) {
        text(paint, "ATT GPS", W * 0.5f - W * 0.2f, top + 16 * u, fs * 0.8f, Cyan, Anchor.START)
    } else if (attOk && nav.attitudeSource == AttitudeSource.ADSB) {
        // Measured roll (Mode S) vs bank worked out from the turn rate; pitch is always from the flight path.
        text(paint, if (live?.rollMeasured == true) "ATT ADS-B" else "ATT FROM TRACK", W * 0.5f - W * 0.2f, top + 16 * u, fs * 0.8f, Cyan, Anchor.START)
    }

    // ---------------- speed tape (GS) ----------------
    val th = H * 0.46f
    val ty = cy - th / 2
    val tw = max(54 * u, W * 0.15f)
    val tx = 6 * u
    drawRoundRect(TapeBg, Offset(tx, ty), Size(tw, th), androidx.compose.ui.geometry.CornerRadius(4 * u))
    drawRoundRect(TapeLine, Offset(tx, ty), Size(tw, th), androidx.compose.ui.geometry.CornerRadius(4 * u), style = Stroke(u))
    drawRoundRect(Brush.verticalGradient(listOf(P.glassSheen, Color.Transparent), startY = ty, endY = ty + th * 0.25f), Offset(tx + u, ty + u), Size(tw - 2 * u, th * 0.25f), androidx.compose.ui.geometry.CornerRadius(3 * u))
    val liveAir = live != null && !live.stale && !live.onGround
    val ias = if (liveAir) live!!.last.iasKt else null
    val mach = if (liveAir) live!!.last.mach else null
    val spd = ias ?: gs
    text(paint, if (ias != null) "IAS" else "GS", tx + tw / 2, ty - 8 * u, fs * 1.05f, Ink)
    if (mach != null && mach >= 0.4) text(paint, "M .%03d".format((mach * 1000).roundToInt().coerceAtMost(999)), tx + tw / 2, ty + th + 16 * u, fs * 0.95f, Green)
    else text(paint, if (ias != null && gs != null) "GS ${gs.roundToInt()}" else "KT", tx + tw / 2, ty + th + 16 * u, fs * 0.85f, Muted, bold = false)
    if (spd != null) {
        val gs = spd
        val ppk = th / 100f
        clipRect(tx, ty, tx + tw, ty + th) {
            var k = (floor((gs - 60) / 10) * 10).toInt()
            while (k <= gs + 60) {
                if (k >= 0) {
                    val y = cy - ((k - gs) * ppk).toFloat()
                    drawLine(Ink, Offset(tx + tw - 10 * u, y), Offset(tx + tw, y), 1.5f * u)
                    if (k % 20 == 0) text(paint, k.toString(), tx + tw - 14 * u, y + 5 * u, fs * 1.05f, Ink, Anchor.END)
                }
                k += 10
            }
        }
        val bh = 30 * u
        val box = Path().apply {
            moveTo(tx - 2 * u, cy - bh / 2); relativeLineTo(tw - 6 * u, 0f); relativeLineTo(8 * u, bh / 2)
            relativeLineTo(-8 * u, bh / 2); relativeLineTo(-(tw - 6 * u), 0f); close()
        }
        // Speed trend: where the speed will be in 10 s at the current (smoothed) acceleration.
        val trendKt = PfdTrend.speedTrendKt
        if (trendKt != null && abs(trendKt) >= 2.0) {
            val ty2 = (cy - (trendKt.coerceIn(-50.0, 50.0) * ppk).toFloat()).coerceIn(ty, ty + th)
            drawLine(Magenta, Offset(tx + tw - 4 * u, cy), Offset(tx + tw - 4 * u, ty2), 2.4f * u)
            drawLine(Magenta, Offset(tx + tw - 9 * u, ty2), Offset(tx + tw + 1 * u, ty2), 2f * u)
        }
        drawPath(box, P.pointerBg)
        drawPath(box, Ink, style = Stroke(1.4f * u))
        text(paint, gs.roundToInt().toString(), tx + tw - 12 * u, cy + 8 * u, fs * 1.7f, Ink, Anchor.END)
    } else {
        xflag(paint, tx, ty, tw, th, "GPS", u)
    }

    // ---------------- altitude tape ----------------
    val vw = max(22 * u, W * 0.06f)
    val aw = max(62 * u, W * 0.17f)
    val ax = W - 6 * u - vw - aw - 2 * u
    val vx = W - 6 * u - vw
    val src = nav.altitudeSource
    val alt = nav.indicatedAltitudeFt
    drawRoundRect(TapeBg, Offset(ax, ty), Size(aw, th), androidx.compose.ui.geometry.CornerRadius(4 * u))
    drawRoundRect(TapeLine, Offset(ax, ty), Size(aw, th), androidx.compose.ui.geometry.CornerRadius(4 * u), style = Stroke(u))
    drawRoundRect(Brush.verticalGradient(listOf(P.glassSheen, Color.Transparent), startY = ty, endY = ty + th * 0.25f), Offset(ax + u, ty + u), Size(aw - 2 * u, th * 0.25f), androidx.compose.ui.geometry.CornerRadius(3 * u))
    // Source box above the tape.
    val auto = if (nav.altitudeMode == AltitudeMode.AUTO) "AUTO · " else ""
    val srcLabel = auto + when (src) {
        AltitudeSource.GPS -> "GPS MSL"
        AltitudeSource.BARO -> "BARO"
        AltitudeSource.NONE -> "NO ALT"
    }
    val srcGps = src == AltitudeSource.GPS
    // Fallback: a forced source (GPS or BARO) has no value, so the other one is shown, in amber.
    val fallback = (nav.altitudeMode == AltitudeMode.GPS && src == AltitudeSource.BARO) ||
        (nav.altitudeMode == AltitudeMode.BARO && src == AltitudeSource.GPS)
    val shownLabel = if (live != null) "ADS-B BARO" else if (fallback) (if (srcGps) "GPS · NO BARO" else "BARO · NO GPS") else srcLabel
    drawRoundRect(if (fallback) P.srcBgFallback else if (srcGps) P.srcBgGps else P.srcBgNeutral, Offset(ax, ty - 25 * u), Size(aw, 19 * u),
        androidx.compose.ui.geometry.CornerRadius(3 * u))
    drawRoundRect(if (fallback) Amber else if (srcGps) Green else if (src == AltitudeSource.NONE) Red else P.scaleLabel,
        Offset(ax, ty - 25 * u), Size(aw, 19 * u), androidx.compose.ui.geometry.CornerRadius(3 * u), style = Stroke(u))
    text(paint, shownLabel, ax + aw / 2, ty - 11 * u, fs * 0.85f,
        if (fallback) Amber else if (srcGps) GreenText else if (src == AltitudeSource.NONE) Red else Ink, maxWidth = aw - 6 * u)
    if (alt != null && src != AltitudeSource.NONE) {
        val ppf = th / 800f
        clipRect(ax, ty, ax + aw, ty + th) {
            var k = (floor((alt - 500) / 20) * 20).toInt()
            while (k <= alt + 500) {
                val y = cy - ((k - alt) * ppf).toFloat()
                val maj = k % 100 == 0
                drawLine(Ink, Offset(ax, y), Offset(ax + (if (maj) 12 else 6) * u, y), 1.4f * u)
                if (maj) text(paint, fmtThousands(k), ax + 15 * u, y + 5 * u, fs * (if (k % 500 == 0) 1.02f else 0.9f),
                    Ink, Anchor.START)
                k += 20
            }
        }
        val bh = 32 * u
        val box = Path().apply {
            moveTo(ax + aw + 2 * u, cy - bh / 2); relativeLineTo(-(aw - 6 * u), 0f); relativeLineTo(-8 * u, bh / 2)
            relativeLineTo(8 * u, bh / 2); relativeLineTo(aw - 6 * u, 0f); close()
        }
        // Selected altitude (MCP/FCU) of a tracked aircraft: cyan bug on the tape and the value at its top.
        val sel = live?.last?.selectedAltFt?.takeIf { it > 0 }
        if (sel != null) {
            val sy = (cy - ((sel - alt) * ppf).toFloat()).coerceIn(ty + 4 * u, ty + th - 4 * u)
            drawPath(Path().apply {
                moveTo(ax, sy - 9 * u); lineTo(ax + 7 * u, sy - 9 * u); lineTo(ax + 7 * u, sy - 4 * u); lineTo(ax + 3 * u, sy)
                lineTo(ax + 7 * u, sy + 4 * u); lineTo(ax + 7 * u, sy + 9 * u); lineTo(ax, sy + 9 * u); close()
            }, Cyan, style = Stroke(1.6f * u))
            drawRect(P.selBg, Offset(ax + 1, ty + 1), Size(aw - 2, 18 * u))
            text(paint, fmtThousands(((sel / 100).roundToInt()) * 100), ax + aw / 2, ty + 14 * u, fs * 0.95f, Cyan, maxWidth = aw - 4 * u)
        }
        // Altitude trend: 6 s ahead at the current vertical speed (from the VSI value, not invented).
        val vsTrend = nav.vsiFpm
        if (vsTrend != null && abs(vsTrend) >= 100) {
            val dFt = vsTrend / 10.0 // 6 s = fpm / 10
            val ty2 = (cy - (dFt.coerceIn(-400.0, 400.0) * ppf).toFloat()).coerceIn(ty, ty + th)
            drawLine(Magenta, Offset(ax + 4 * u, cy), Offset(ax + 4 * u, ty2), 2.4f * u)
            drawLine(Magenta, Offset(ax - 1 * u, ty2), Offset(ax + 9 * u, ty2), 2f * u)
        }
        drawPath(box, P.pointerBg)
        drawPath(box, Ink, style = Stroke(1.4f * u))
        text(paint, fmtThousands(((alt / 10).roundToInt()) * 10), ax + aw - 4 * u, cy + 8 * u, fs * 1.6f, Ink, Anchor.END)
    } else {
        xflag(paint, ax, ty, aw, th, "ALT", u)
    }
    // Under the tape: QNH (settable, cyan, tappable) for baro; cabin altitude for GPS.
    if (live != null) {
        hits.qnh = null
        val q = live.last.navQnhHpa
        if (q != null) text(paint, if (kotlin.math.abs(q - 1013.25) < 0.6) "STD" else "QNH %.0f".format(q), ax + aw / 2, ty + th + 19 * u,
            fs * 0.95f, Cyan, bold = false)
    } else if (src == AltitudeSource.BARO) {
        val r = Rect(ax, ty + th + 6 * u, ax + aw, ty + th + 27 * u)
        drawRoundRect(P.qnhBg, r.topLeft, r.size, androidx.compose.ui.geometry.CornerRadius(3 * u))
        drawRoundRect(Cyan, r.topLeft, r.size, androidx.compose.ui.geometry.CornerRadius(3 * u), style = Stroke(u))
        text(paint, "QNH %.0f".format(nav.qnhHpa), ax + aw / 2, ty + th + 21 * u, fs * 0.95f, Cyan, maxWidth = aw - 6 * u)
        // Generous touch target around the box.
        hits.qnh = Rect(r.left, r.top - 8 * u, r.right, r.bottom + 14 * u)
    } else {
        hits.qnh = null
        val p = nav.pressureHpa
        if (p != null) {
            val cabinFt = baroAltitudeM(p, 1013.25) * 3.28084
            text(paint, "CABIN " + fmtThousands(((cabinFt / 50).roundToInt()) * 50), ax + aw / 2, ty + th + 19 * u,
                fs * 0.85f, Muted, bold = false)
        }
    }

    // ---------------- VSI ----------------
    val vsOk = vs != null && src != AltitudeSource.NONE
    drawRoundRect(TapeBg, Offset(vx, ty + th * 0.1f), Size(vw, th * 0.8f), androidx.compose.ui.geometry.CornerRadius(4 * u))
    drawRoundRect(TapeLine, Offset(vx, ty + th * 0.1f), Size(vw, th * 0.8f), androidx.compose.ui.geometry.CornerRadius(4 * u), style = Stroke(u))
    fun vy(v: Double): Float {
        val a = min(abs(v), 2000.0)
        val h = th * 0.38f
        val k = if (a <= 1000) a / 1000 * 0.6 else 0.6 + (a - 1000) / 1000 * 0.4
        return (sign(v) * k * h).toFloat()
    }
    for (m in intArrayOf(-2000, -1000, -500, 500, 1000, 2000)) {
        val y = cy - vy(m.toDouble())
        drawLine(Ink, Offset(vx, y), Offset(vx + 6 * u, y), 1.2f * u)
        if (abs(m) >= 1000) text(paint, (abs(m) / 1000).toString(), vx + vw - 3 * u, y + 4 * u, fs * 0.8f,
            P.scaleLabel, Anchor.END)
    }
    if (vsOk) {
        drawLine(Green, Offset(vx + vw, cy), Offset(vx + 3 * u, cy - vy(vs!!)), 3 * u)
        if (abs(vs) > 150) {
            val yy = if (vs > 0) ty + th * 0.1f - 6 * u else ty + th * 0.9f + 15 * u
            text(paint, (((vs / 50).roundToInt()) * 50).toString(), vx + vw / 2, yy, fs * 0.8f, Green)
        }
    } else {
        drawLine(Red, Offset(vx, ty + th * 0.1f), Offset(vx + vw, ty + th * 0.9f), 2 * u)
        drawLine(Red, Offset(vx + vw, ty + th * 0.1f), Offset(vx, ty + th * 0.9f), 2 * u)
    }

    // ---------------- heading arc ----------------
    val R = min(W * 0.37f, H * 0.3f)
    val arcTop = H * 0.75f
    val hc = arcTop + R
    val hdg = nav.displayHeadingMagDeg
    val isTrk = nav.headingSource == HeadingSource.TRACK
    val hdgLabel = if (isTrk) "TRK" else "HDG"
    clipRect(0f, H * 0.715f, W, H) {
        drawCircle(P.roseBg, R, Offset(cx, hc))
        if (inset != null && hdg != null && nav.lat != null && nav.lon != null) {
            hits.hsi = Rect(cx - R, arcTop, cx + R, H)
            drawHsiMap(nav, inset, paint, cx, hc, R - 36 * u, arcTop, H, hdg + (nav.declinationDeg ?: 0.0), u, fs)
        } else hits.hsi = null
        drawCircle(P.roseRing, R, Offset(cx, hc), style = Stroke(1.5f * u))
        drawCircle(P.bezelHi, R + 3 * u, Offset(cx, hc), style = Stroke(1f * u))
        if (hdg != null) {
            for (d in 0 until 360 step 5) {
                val len = (if (d % 30 == 0) 16 else if (d % 10 == 0) 11 else 6) * u
                val ang = Math.toRadians(d - hdg - 90)
                val c = cos(ang).toFloat()
                val s = sin(ang).toFloat()
                drawLine(Ink, Offset(cx + R * c, hc + R * s), Offset(cx + (R - len) * c, hc + (R - len) * s), 1.5f * u)
            }
            // Labels stay upright at every heading: placed on the circle, never rotated.
            val rr = R - 28 * u
            for (d in 0 until 360 step 30) {
                val ang = Math.toRadians(d - hdg - 90)
                val label = when (d) { 0 -> "N"; 90 -> "E"; 180 -> "S"; 270 -> "W"; else -> (d / 10).toString() }
                text(paint, label, cx + rr * cos(ang).toFloat(), hc + rr * sin(ang).toFloat() + 5 * u, fs * 1.15f,
                    if (d % 90 == 0) RollYellow else Ink)
            }
            // Course arrow, deviation bar and dots rotate together as one group.
            val dtk = route?.dtkMag
            val xtk = route?.xtkNm
            if (route != null && route.active && dtk != null && xtk != null) {
                val rc = (((dtk - hdg) % 360) + 360) % 360
                val dot = R * 0.11f
                val y0 = hc - R * 0.62f
                // 2.5 NM per dot: an airliner on airways sits well off the great circle, so a tight
                // scale would sit pegged all flight. XTK is also shown as a number.
                val bar = (-xtk / 2.5).coerceIn(-2.2, 2.2).toFloat() * dot
                rotate(rc.toFloat(), Offset(cx, hc)) {
                    val arrow = Path().apply {
                        moveTo(cx, arcTop + 34 * u); lineTo(cx, y0 - R * 0.2f)
                        moveTo(cx - 7 * u, arcTop + 48 * u); lineTo(cx, arcTop + 34 * u); lineTo(cx + 7 * u, arcTop + 48 * u)
                    }
                    drawPath(arrow, Magenta, style = Stroke(3.2f * u, join = StrokeJoin.Round))
                    for (k in intArrayOf(-2, -1, 1, 2)) {
                        drawCircle(Ink, 3 * u, Offset(cx + k * dot, y0), style = Stroke(1.3f * u))
                    }
                    drawLine(Magenta, Offset(cx + bar, y0 - R * 0.17f), Offset(cx + bar, y0 + R * 0.17f), 3.2f * u)
                }
            }
        }
    }
    if (hdg != null) {
        drawPath(Path().apply {
            moveTo(cx, arcTop + 2 * u); lineTo(cx - 7 * u, arcTop - 8 * u); lineTo(cx + 7 * u, arcTop - 8 * u); close()
        }, Ink)
        val boxCol = if (isTrk) Ink else Amber
        drawRoundRect(P.pointerBg, Offset(cx - 40 * u, arcTop - 36 * u), Size(80 * u, 24 * u), androidx.compose.ui.geometry.CornerRadius(3 * u))
        drawRoundRect(boxCol, Offset(cx - 40 * u, arcTop - 36 * u), Size(80 * u, 24 * u), androidx.compose.ui.geometry.CornerRadius(3 * u), style = Stroke(u))
        text(paint, "$hdgLabel ${three(hdg)}°", cx, arcTop - 18 * u, fs * 1.25f, boxCol)
        if (!isTrk) text(paint, "MAG COMPASS", cx, arcTop - 42 * u, fs * 0.75f, Amber, bold = false)
        val dtk = route?.dtkMag
        val xtk = route?.xtkNm
        if (route != null && route.active && dtk != null && xtk != null) {
            text(paint, "DTK", cx - 46 * u, arcTop - 19 * u, fs * 0.75f, Magenta, Anchor.END, bold = false)
            text(paint, "${three(dtk)}°", cx - 46 * u, arcTop - 6 * u, fs * 1.05f, Magenta, Anchor.END)
            text(paint, "XTK", cx + 46 * u, arcTop - 19 * u, fs * 0.75f, Magenta, Anchor.START, bold = false)
            val x = abs(xtk)
            val xs = (if (x >= 10) "%.0f" else "%.1f").format(x) + if (xtk >= 0) " R" else " L"
            text(paint, xs, cx + 46 * u, arcTop - 6 * u, fs * 1.05f, Magenta, Anchor.START)
        }
    } else {
        xflag(paint, cx - R * 0.5f, H * 0.76f, R, H * 0.2f, "TRK", u)
    }

    // ---------------- corners ----------------
    val cyb = ty + th + 42 * u
    if (route != null) {
        text(paint, "→ ${route.ident}", 10 * u, cyb, fs, if (route.active) Magenta else Muted, Anchor.START)
        val line2 = when {
            route.distNm == null -> "DIST —"
            else -> fmtThousands(route.distNm.roundToInt()) + " NM · " +
                (route.eteMin?.let { "ETE %d:%02d".format((it / 60).toInt(), (it % 60).toInt()) } ?: "ETE —")
        }
        text(paint, line2, 10 * u, cyb + 17 * u, fs * 0.95f, P.textSoft, Anchor.START, bold = false)
    } else {
        text(paint, "NO ROUTE", 10 * u, cyb, fs * 0.9f, Muted, Anchor.START, bold = false)
    }
    text(paint, "GNSS", W - 10 * u, cyb + 4 * u, fs * 0.85f, Muted, Anchor.END, bold = false)
    val gnss = if (nav.gpsValid) {
        val dim = if (nav.mslAltitudeM != null || nav.gpsAltitudeM != null) "3D" else "2D"
        val acc = nav.accuracyM?.let { " · ±${it.roundToInt()} m" } ?: ""
        "$dim · ${nav.satsUsed ?: 0} SV$acc"
    } else "NO FIX"
    text(paint, gnss, W - 10 * u, cyb + 20 * u, fs * 0.95f, if (nav.gpsValid) GreenText else Red, Anchor.END)
}

/** Draws [HsiInset] inside the rose: ownship at the bottom of the visible cap, map rotated to [upTrueDeg]. */
private fun DrawScope.drawHsiMap(nav: NavData, inset: HsiInset, paint: Paint, cx: Float, hc: Float, rMap: Float,
                                 arcTop: Float, H: Float, upTrueDeg: Double, u: Float, fs: Float) {
    val lat0 = nav.lat ?: return
    val lon0 = nav.lon ?: return
    val oyS = H - 12 * u                                   // ownship, bottom centre of the visible cap
    val pxPerNm = ((oyS - (hc - rMap)) / inset.rangeNm).toFloat()
    val kx = cos(Math.toRadians(lat0))
    val h = Math.toRadians(upTrueDeg)
    val ch = cos(h); val sh = sin(h)
    fun toScreen(lat: Double, lon: Double): Offset {
        val dx = (lon - lon0) * 60.0 * kx
        val dy = (lat - lat0) * 60.0
        val x = dx * ch - dy * sh
        val y = dx * sh + dy * ch
        return Offset(cx + (x * pxPerNm).toFloat(), oyS - (y * pxPerNm).toFloat())
    }
    val clip = Path().apply { addOval(Rect(Offset(cx, hc), rMap)) }
    val maxNm = inset.rangeNm * 1.6
    clipPath(clip) {
        // Terrain (TAWS colours), only airborne.
        val alt = nav.indicatedAltitudeFt
        if (alt != null && TerrainAwareness.airborne(nav)) {
            val dotR = max(2f * u, (2.0 * pxPerNm).toFloat())
            for ((la, lo, ft) in inset.terrain) {
                if (abs(la - lat0) * 60 > maxNm || abs(lo - lon0) * 60 * kx > maxNm) continue
                val c = when (TerrainAwareness.level(ft, alt)) {
                    TerrainAwareness.RED -> P.terrainRed
                    TerrainAwareness.AMBER -> P.terrainAmber
                    else -> continue
                }
                drawCircle(c, dotR, toScreen(la, lo))
            }
        }
        // Route.
        val pts = nav.directTo.points
        if (pts.size >= 2) {
            val path = Path()
            pts.forEachIndexed { i, w -> val o = toScreen(w.lat, w.lon); if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
            drawPath(path, Magenta, style = Stroke(2f * u, join = StrokeJoin.Round))
        }
        // Airports.
        for ((id, la, lo) in inset.airports) {
            if (distanceNm(lat0, lon0, la, lo) > maxNm) continue
            val o = toScreen(la, lo)
            drawCircle(Cyan, 3.2f * u, o, style = Stroke(1.4f * u))
            text(paint, id, o.x, o.y - 6 * u, fs * 0.72f, Cyan, bold = false)
        }
    }
    // Ownship and range.
    drawPath(Path().apply {
        moveTo(cx, oyS - 8 * u); lineTo(cx - 5 * u, oyS + 5 * u); lineTo(cx, oyS + 2 * u); lineTo(cx + 5 * u, oyS + 5 * u); close()
    }, Ink)
    text(paint, "${inset.rangeNm} NM", cx - rMap * 0.55f, H - 6 * u, fs * 0.72f, P.rangeLabel, Anchor.START, bold = false)
}
