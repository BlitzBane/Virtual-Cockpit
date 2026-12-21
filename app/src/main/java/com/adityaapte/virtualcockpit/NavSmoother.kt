package com.adityaapte.virtualcockpit

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import com.adityaapte.virtualcockpit.flightdata.NavData
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Display-rate smoothing of the 1 Hz GNSS values (Aditya, 10 Dec: "not choppy"). Between fixes the
 * position is dead-reckoned along the track at the ground speed, altitude follows the vertical speed and
 * the track follows the turn rate; when a fix arrives, the gap between what is shown and the new
 * prediction is blended out over ~0.4 s instead of jumping. Large jumps (a new fix far away, a source
 * switch, a stale fix) snap. Angles blend the short way round (359 -> 0).
 *
 * Only display values change (lat/lon, speed, track, altitude, VSI, HSI heading, and the GPS attitude from
 * [com.adityaapte.virtualcockpit.flightdata.DisplayAttitude]); recorder and logic keep the raw data.
 */
class NavSmoother {
    private class Scalar(val tau: Double, val snap: Double, val angle: Boolean = false) {
        var v0 = Double.NaN; var rate = 0.0; var t0 = 0L
        var err = 0.0; var errT = 0L
        var shown = Double.NaN

        fun update(v: Double?, r: Double, tMs: Long, maxDtS: Double): Double? {
            if (v == null) { v0 = Double.NaN; shown = Double.NaN; return null }
            if (v != v0) {
                var e = if (shown.isNaN()) 0.0 else diff(shown, v)
                if (abs(e) > snap) e = 0.0
                v0 = v; t0 = tMs; err = e; errT = tMs
            }
            rate = r
            val dt = ((tMs - t0) / 1000.0).coerceIn(0.0, maxDtS)
            val decay = exp(-((tMs - errT) / 1000.0) / tau)
            var out = v0 + rate * dt + err * decay
            if (angle) out = ((out % 360.0) + 360.0) % 360.0
            shown = out
            return out
        }

        private fun diff(a: Double, b: Double): Double =
            if (!angle) a - b else (((a - b) % 360.0 + 540.0) % 360.0) - 180.0
    }

    private val alt = Scalar(0.45, 1000.0)
    private val vsi = Scalar(0.6, 6000.0)
    private val gs = Scalar(0.5, 80.0)
    private val trk = Scalar(0.4, 45.0, angle = true)
    private val hdg = Scalar(0.4, 45.0, angle = true)

    // Position: anchor fix + dead reckoning, error in metres north/east.
    private var fixKey = Long.MIN_VALUE
    private var fLat = 0.0; private var fLon = 0.0; private var fT = 0L
    private var eN = 0.0; private var eE = 0.0; private var eT = 0L
    private var shownLat = Double.NaN; private var shownLon = Double.NaN

    fun sample(nIn: NavData, tMs: Long = SystemClock.elapsedRealtime()): NavData {
        // Attitude: the one shared smoothed GPS attitude, so the PFD, HUD and spot view move together (20 Dec).
        val n = com.adityaapte.virtualcockpit.flightdata.DisplayAttitude.apply(nIn)
        val lat = n.lat; val lon = n.lon
        if (lat == null || lon == null || !n.gpsValid) {
            shownLat = Double.NaN; fixKey = Long.MIN_VALUE
            return n
        }
        val spd = n.speedMps ?: 0.0
        val trkRaw = n.trackDeg
        val turn = (n.turnRateDps ?: 0.0).coerceIn(-6.0, 6.0)
        val trkNow = if (trkRaw != null && spd > 2.0) trk.update(trkRaw, turn, tMs, 1.5) else trk.update(trkRaw, 0.0, tMs, 0.0)

        // New fix: keep showing where we were and blend the difference out.
        val key = n.fixTimeMs ?: java.lang.Double.doubleToLongBits(lat + lon * 1e3)
        val mPerDegLat = 111_320.0
        val mPerDegLon = 111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        if (key != fixKey) {
            val gap = if (fixKey == Long.MIN_VALUE) Long.MAX_VALUE else tMs - fT
            fixKey = key; fLat = lat; fLon = lon; fT = n.fixTimeMs ?: tMs
            if (shownLat.isNaN() || gap > 5_000) { eN = 0.0; eE = 0.0 } else {
                eN = (shownLat - lat) * mPerDegLat; eE = (shownLon - lon) * mPerDegLon
                if (sqrt(eN * eN + eE * eE) > 1500.0) { eN = 0.0; eE = 0.0 }
            }
            eT = tMs
        }
        val dt = ((tMs - fT) / 1000.0).coerceIn(0.0, 1.5)
        val dir = Math.toRadians(trkNow ?: trkRaw ?: 0.0)
        val dist = if (spd > 2.0) spd * dt else 0.0
        val decay = exp(-((tMs - eT) / 1000.0) / 0.4)
        val outLat = fLat + (dist * cos(dir) + eN * decay) / mPerDegLat
        val outLon = fLon + (dist * sin(dir) + eE * decay) / mPerDegLon
        shownLat = outLat; shownLon = outLon

        val vs = vsi.update(n.vsiFpm, 0.0, tMs, 0.0)
        val altFt = alt.update(n.indicatedAltitudeFt, (n.vsiFpm ?: 0.0) / 60.0, tMs, 1.5)
        val gsMps = gs.update(n.speedMps, 0.0, tMs, 0.0)
        val hdgMag = hdg.update(n.displayHeadingMagDeg, if (n.headingSource.name.contains("GPS") || n.headingSource.name.contains("TRACK")) turn else 0.0, tMs, 1.5)
        return n.copy(
            lat = outLat, lon = outLon,
            speedMps = gsMps ?: n.speedMps,
            trackDeg = trkNow ?: n.trackDeg,
            indicatedAltitudeFt = altFt ?: n.indicatedAltitudeFt,
            vsiFpm = vs ?: n.vsiFpm,
            displayHeadingMagDeg = hdgMag ?: n.displayHeadingMagDeg,
        )
    }
}

/**
 * A frame tick (elapsedRealtime ms) for drawing code, capped at ~60 Hz (30 Hz in battery saver), running only while [active]
 * and while composed and visible (no frames are produced when the app is in the background).
 * Read it inside a draw lambda so only the drawing re-runs, not the composition.
 */
@Composable
fun rememberFrameTick(active: Boolean, minFrameMs: Long = 16L): State<Long> {
    val tick = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        var lastSlot = -1L
        while (true) {
            val frameNs = withFrameNanos { it }
            // Battery saver: half rate.
            val step = if (pm.isPowerSaveMode) minFrameMs * 2 else minFrameMs
            // Ticks fall on shared frame-clock slots, so every 30 Hz redraw (diagram, HUD, map camera) lands in
            // the SAME vsync. Fold trace build 248: separate timers drew 47 UI frames/s for nominal 30 Hz content.
            val slot = UiClock.slot(frameNs, step)
            if (slot != lastSlot) { lastSlot = slot; tick.longValue = SystemClock.elapsedRealtime() }
        }
    }
    return tick
}

/** Shared redraw clock: slots are 1/hz of a second of frame time, so 30 Hz and 15 Hz slots share boundaries. */
object UiClock {
    fun hz(ms: Long): Long = when (ms) { 16L -> 60L; 33L -> 30L; 66L -> 15L; else -> (1000L / ms.coerceAtLeast(1L)).coerceAtLeast(1L) }
    fun slot(frameNs: Long, ms: Long): Long = frameNs * hz(ms) / 1_000_000_000L
}
