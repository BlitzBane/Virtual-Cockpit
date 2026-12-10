package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Flight tracker: one live ADS-B report for one aircraft (readsb / ADS-B Exchange v2 JSON, as served by
 * adsb.lol). Units as broadcast: feet, knots, ft/min, degrees. Every field except position is optional:
 * the extended Mode S fields (roll, IAS, Mach, selected altitude, autopilot modes) exist only where a
 * Mode S radar asks for them (Europe, India, Asia: yes; the US: mostly no).
 */
data class LiveFix(
    val hex: String,
    val callsign: String? = null,
    val reg: String? = null,
    val type: String? = null,
    val desc: String? = null,
    val lat: Double,
    val lon: Double,
    /** Seconds between the position and the moment the response was produced ("seen_pos"). */
    val posAgeS: Double = 0.0,
    /** Monotonic seconds when the response arrived on the phone. */
    val receivedS: Double,
    val altBaroFt: Double? = null,
    val altGeomFt: Double? = null,
    val onGround: Boolean = false,
    val gsKt: Double? = null,
    val trackDeg: Double? = null,
    val trackRateDps: Double? = null,
    val rollDeg: Double? = null,
    val baroRateFpm: Double? = null,
    val geomRateFpm: Double? = null,
    val iasKt: Double? = null,
    val tasKt: Double? = null,
    val mach: Double? = null,
    val magHeadingDeg: Double? = null,
    val trueHeadingDeg: Double? = null,
    val selAltMcpFt: Double? = null,
    val selAltFmsFt: Double? = null,
    val selHeadingDeg: Double? = null,
    val navQnhHpa: Double? = null,
    val navModes: Set<String> = emptySet(),
    val oatC: Double? = null,
    val windDirDeg: Double? = null,
    val windKt: Double? = null,
    val squawk: String? = null,
    val emergency: String? = null,
    /** "adsb_icao", "mlat", "tisb_…" … */
    val source: String? = null,
    /** Every field as received, for the Stats for nerds page. */
    val raw: Map<String, String> = emptyMap(),
) {
    /** Time of the position on the receiving clock. */
    val positionS: Double get() = receivedS - posAgeS
    /** Vertical rate: barometric preferred (what the VSI shows), geometric as fallback. */
    val vsFpm: Double? get() = baroRateFpm ?: geomRateFpm

    /**
     * Altitude the crew's altimeter shows: pressure altitude corrected by the aircraft's own altimeter
     * setting when it is broadcast (so STD above the transition altitude gives the flight level and a
     * local QNH below it gives altitude). Without a broadcast setting: pressure altitude.
     */
    val indicatedAltFt: Double? get() {
        val p = altBaroFt ?: return altGeomFt
        val q = navQnhHpa ?: return p
        if (q < 900 || q > 1100) return p
        return p + (q - 1013.25) * 27.0
    }
    val selectedAltFt: Double? get() = selAltMcpFt ?: selAltFmsFt
}

/** What the instruments show for a tracked aircraft at one instant (dead-reckoned between reports). */
data class LiveState(
    val hex: String,
    val callsign: String?,
    val reg: String?,
    val type: String?,
    val lat: Double,
    val lon: Double,
    val altFt: Double?,
    val gsKt: Double?,
    val trackDeg: Double?,
    val vsFpm: Double?,
    val turnRateDps: Double,
    val rollDeg: Double,
    /** True when [rollDeg] is the aircraft's own broadcast roll angle; false = derived from the turn. */
    val rollMeasured: Boolean,
    val pitchDeg: Double,
    /** Seconds since the newest position (data age shown to the user). */
    val ageS: Double,
    val onGround: Boolean,
    val last: LiveFix,
) {
    val stale: Boolean get() = ageS > LiveTracker.STALE_S
    val lost: Boolean get() = ageS > LiveTracker.LOST_S
}

/**
 * Turns 5-30 s apart ADS-B reports into a smooth 30-60 fps state: dead reckoning on track, track rate,
 * ground speed and vertical rate, with the jump at each new report blended away over [blendS].
 */
class LiveTracker(private val bodyAngleDeg: Double = 2.5, private val blendS: Double = 1.5) {
    private var fix: LiveFix? = null
    private var prev: LiveFix? = null
    // Error (old prediction - new prediction) at the moment a new report arrived; decays to zero.
    private var errLat = 0.0
    private var errLon = 0.0
    private var errAlt = 0.0
    private var errTrk = 0.0
    private var errAtS = 0.0
    private var smoothRoll: Double? = null
    private var lastRollS = 0.0

    val last: LiveFix? get() = fix

    /**
     * Ground elevation (ft) under the aircraft, from the app's terrain tiles; null = unknown. Vertical dead
     * reckoning never goes below it (a descent extrapolated past touchdown read -526 ft at VOMM), and an
     * aircraft reported on the ground with no altitude sits at it.
     */
    @Volatile var floorFt: Double? = null

    fun reset() { fix = null; prev = null; smoothRoll = null; errLat = 0.0; errLon = 0.0; errAlt = 0.0; errTrk = 0.0 }

    /** A new report. Duplicates (same position time) are ignored. */
    fun onFix(f: LiveFix, nowS: Double) {
        val old = fix
        if (old != null && old.hex == f.hex && abs(old.positionS - f.positionS) < 0.05 && old.lat == f.lat && old.lon == f.lon) {
            fix = f.copy(receivedS = old.receivedS, posAgeS = old.posAgeS) // keep the original timing, take new extras
            return
        }
        if (old != null && old.hex == f.hex) {
            val before = predict(old, prev, nowS)
            val beforeTrk = trackAt(old, prev, nowS)
            prev = old
            fix = f
            val after = predict(f, prev, nowS)
            errLat = before.first - after.first
            errLon = wrap180(before.second - after.second)
            errAlt = (before.third ?: 0.0) - (after.third ?: 0.0)
            errTrk = wrap180((beforeTrk ?: 0.0) - (trackAt(f, prev, nowS) ?: beforeTrk ?: 0.0))
            errAtS = nowS
            // The first report on the ground is taken at once (no slide from an extrapolated descent).
            if (f.onGround && !old.onGround) { errAlt = 0.0; errLat = 0.0; errLon = 0.0; errTrk = 0.0 }
            // Ignore absurd jumps (a bad position or a new flight): snap instead of sliding.
            if (abs(errLat) > 0.2 || abs(errLon) > 0.2 || abs(errAlt) > 3000) { errLat = 0.0; errLon = 0.0; errAlt = 0.0; errTrk = 0.0 }
        } else {
            reset()
            fix = f
        }
    }

    /** Track rate: broadcast when present, else from the last two tracks. */
    private fun rateOf(f: LiveFix, p: LiveFix?): Double {
        f.trackRateDps?.let { return it.coerceIn(-6.0, 6.0) }
        val t1 = f.trackDeg; val t0 = p?.trackDeg
        if (p == null || t1 == null || t0 == null) return 0.0
        val dt = f.positionS - p.positionS
        if (dt < 2.0 || dt > 90.0) return 0.0
        return (wrap180(t1 - t0) / dt).coerceIn(-4.0, 4.0)
    }

    private fun trackAt(f: LiveFix, prev: LiveFix?, nowS: Double): Double? {
        val t = f.trackDeg ?: return null
        val dt = min(max(nowS - f.positionS, 0.0), MAX_TURN_DR_S)
        return norm360(t + rateOf(f, prev) * dt)
    }

    /** Dead-reckoned (lat, lon, alt ft) for time [nowS]; the turn is integrated, capped at [MAX_TURN_DR_S]. */
    private fun predict(f: LiveFix, p: LiveFix?, nowS: Double): Triple<Double, Double, Double?> {
        val dt = min(max(nowS - f.positionS, 0.0), MAX_DR_S)
        val gs = if (f.onGround && (f.gsKt ?: 0.0) < 5) 0.0 else (f.gsKt ?: 0.0)
        val trk0 = f.trackDeg
        var lat = f.lat
        var lon = f.lon
        if (trk0 != null && gs > 0) {
            val rate = rateOf(f, p)
            // Integrate in 1 s steps (turns are slow; 60 steps at most).
            var t = 0.0
            var trk: Double = trk0
            while (t < dt) {
                val h = min(1.0, dt - t)
                val turnH = if (t < MAX_TURN_DR_S) rate * h else 0.0
                val mid = trk + turnH / 2
                val g = destinationPoint(lat, lon, mid, gs / MPS_TO_KT * h)
                lat = g.lat; lon = g.lon
                trk = norm360(trk + turnH)
                t += h
            }
        }
        val floor = floorFt
        val alt = f.indicatedAltFt?.let { a ->
            val vs = if (f.onGround) 0.0 else (f.vsFpm ?: 0.0)
            val dr = a + vs * min(dt, MAX_VS_DR_S) / 60.0
            // Never extrapolate below the ground (a report that is itself lower is kept as reported).
            if (floor != null && vs < 0) max(dr, min(a, floor)) else dr
        } ?: if (f.onGround) floor else null
        return Triple(lat, lon, alt)
    }

    fun state(nowS: Double): LiveState? {
        val f = fix ?: return null
        val (pLat, pLon, pAlt) = predict(f, prev, nowS)
        val k = exp(-(nowS - errAtS) / blendS).let { if (it < 0.01) 0.0 else it }
        val lat = pLat + errLat * k
        val lon = wrap180(pLon + errLon * k)
        val alt = pAlt?.let { it + errAlt * k }
        val trk = trackAt(f, prev, nowS)?.let { norm360(it + errTrk * k) }
        val rate = if (nowS - f.positionS > MAX_TURN_DR_S) 0.0 else rateOf(f, prev)
        val gs = f.gsKt
        val gsMps = (f.tasKt ?: gs ?: 0.0) / MPS_TO_KT
        // Bank: broadcast roll angle when present, else the coordinated-turn bank for the turn rate.
        val derivedBank = if (gsMps > 15) Math.toDegrees(atan(gsMps * Math.toRadians(rate) / G)).coerceIn(-45.0, 45.0) else 0.0
        val target = if (f.onGround) 0.0 else f.rollDeg ?: derivedBank
        // Low-pass the bank so a new report never snaps the horizon (time constant ~1 s).
        val sr = smoothRoll
        val dtR = (nowS - lastRollS).coerceIn(0.0, 1.0)
        lastRollS = nowS
        val roll = if (sr == null) target else sr + (target - sr) * (1 - exp(-dtR / 1.0))
        smoothRoll = roll
        val vs = if (f.onGround) 0.0 else f.vsFpm
        // Pitch: flight-path angle plus the airliner body angle (as the GPS attitude does).
        val fpa = if (vs != null && gsMps > 15) Math.toDegrees(asin(((vs / MPS_TO_FPM) / gsMps).coerceIn(-0.5, 0.5))) else 0.0
        val pitch = if (f.onGround) 0.0 else (fpa + bodyAngleDeg).coerceIn(-15.0, 20.0)
        return LiveState(
            hex = f.hex, callsign = f.callsign, reg = f.reg, type = f.type,
            lat = lat, lon = lon, altFt = alt, gsKt = gs, trackDeg = trk, vsFpm = vs,
            turnRateDps = rate, rollDeg = roll, rollMeasured = f.rollDeg != null, pitchDeg = pitch,
            ageS = max(0.0, nowS - f.positionS), onGround = f.onGround, last = f,
        )
    }

    companion object {
        const val G = 9.80665
        /** Position older than this is shown as STALE (coverage gap); above the longest normal poll (60 s) plus margin, so it never flags between polls. The display keeps dead-reckoning. */
        const val STALE_S = 90.0
        /** Older than this the aircraft counts as lost (landed out of coverage, transponder off). */
        const val LOST_S = 600.0
        const val MAX_DR_S = 600.0
        const val MAX_TURN_DR_S = 20.0
        const val MAX_VS_DR_S = 60.0
        fun norm360(d: Double) = ((d % 360.0) + 360.0) % 360.0
        fun wrap180(d: Double): Double { var x = (d + 180.0) % 360.0; if (x < 0) x += 360.0; return x - 180.0 }
    }
}

/**
 * How often to ask for a new report. The free keyless adsb.lol tier allows 500 requests a day per IP
 * and refuses bursts (the probe saw 429 after ~10 requests 2 s apart), so: 10 s while the aircraft is
 * low or changing altitude, 30 s in cruise, 60 s on the ground; a personal key halves the waits.
 * A 2 h flight then costs about 360 requests.
 */
object LivePolicy {
    fun intervalS(altFt: Double?, vsFpm: Double?, onGround: Boolean, ageS: Double, hasKey: Boolean): Double {
        val base = when {
            onGround -> 60.0
            altFt == null -> 15.0
            altFt < 10_000 || abs(vsFpm ?: 0.0) > 1000 -> 10.0
            else -> 30.0
        }
        // A stale aircraft (coverage gap) is polled slower: nothing new is coming.
        val gap = if (ageS > LiveTracker.STALE_S) max(base, 60.0) else base
        return if (hasKey) max(5.0, gap / 2) else gap
    }

    /** Requests a flight of [minutes] costs with [intervalS] in cruise and 10 s for [lowMinutes] of it. */
    fun budget(minutes: Double, lowMinutes: Double = 40.0): Int =
        ((min(lowMinutes, minutes) * 60 / 10.0) + (max(0.0, minutes - lowMinutes) * 60 / 30.0)).toInt()
}
