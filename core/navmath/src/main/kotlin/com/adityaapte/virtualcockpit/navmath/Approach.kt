package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.tan

/*
 * A generated ILS approach picture from AIP facts only: runway threshold and bearing (AD 2.12),
 * localizer, glide path and DME positions and frequencies (AD 2.19), magnetic variation (AD 2.2).
 * It is NOT an instrument approach chart: there are no minima, no missed approach procedure, no
 * obstacle data and no procedure altitudes, because those are only on the official AD 2.24 charts.
 */

data class GlidePoint(
    /** Distance before the threshold along the centreline, NM. */
    val distThrNm: Double,
    /** Glide path altitude, feet above mean sea level. */
    val altFt: Double,
    /** Height above threshold, feet. */
    val hatFt: Double,
    /** What the ILS DME reads there (slant range), NM, if the DME position is known. */
    val dmeNm: Double?,
    val position: GeoPoint,
)

data class IlsApproach(
    val icao: String,
    val runway: String,
    val ident: String?,
    val locFreqMhz: Double?,
    val category: String?,
    val dmeChannel: String?,
    val finalTrueDeg: Double,
    /** Magnetic final course, from the AIP variation extrapolated to the given year. */
    val finalMagDeg: Double?,
    val magVarDeg: Double?,
    val glideAngleDeg: Double,
    val glideAngleStated: Boolean,
    val threshold: GeoPoint,
    val thrElevFt: Double,
    /** Height of the glide path over the threshold (reference datum height), feet. */
    val rdhFt: Double,
    val rdhFromGpPosition: Boolean,
    val runwayEnd: GeoPoint?,
    val loc: GeoPoint?,
    val gp: GeoPoint?,
    val dme: GeoPoint?,
    val dmeElevFt: Double?,
    /** DME reading at the threshold, NM. */
    val dmeAtThrNm: Double?,
    val profile: List<GlidePoint>,
    /** Distance before the threshold where the glide path passes these heights above threshold. */
    val crossings: List<Pair<Int, Double>>,
    val notes: List<String>,
    val checks: List<String>,
)

object ApproachBuilder {
    /** Standard reference datum height when the GP antenna position can't be used. */
    const val DEFAULT_RDH_FT = 50.0
    const val DEFAULT_GLIDE_DEG = 3.0

    /**
     * Height (m) of a straight glide path above a sphere of radius [r], [sM] metres (ground
     * distance) before the glide path intercept point, at angle [thetaDeg].
     */
    fun glideHeightM(sM: Double, thetaDeg: Double, r: Double = EARTH_RADIUS_M): Double {
        val th = Math.toRadians(thetaDeg)
        val phi = sM / r
        return r * cos(th) / cos(th + phi) - r
    }

    fun build(ad: Ad2Data, rwy: String, year: Double, distancesNm: List<Double> = (0..10).map { it.toDouble() }): IlsApproach? {
        val (loc, gp, dme) = ad.ils(rwy) ?: return null
        val r = ad.runway(rwy) ?: return null
        val thr = r.threshold ?: return null
        val notes = ArrayList<String>()
        val checks = ArrayList<String>()
        val thrElev = r.thrElevFt ?: ad.elevationFt ?: return null
        if (r.thrElevFt == null) notes += "Threshold elevation not published; aerodrome elevation used"
        val brg = r.trueBearingDeg

        val angleStated = gp?.glideAngleDeg != null
        val angle = gp?.glideAngleDeg ?: DEFAULT_GLIDE_DEG
        if (!angleStated) notes += "Glide angle not stated for RWY $rwy in AD 2.19; ${DEFAULT_GLIDE_DEG}° assumed"

        // Glide path intercept: abeam the GP antenna.
        var rdh = DEFAULT_RDH_FT
        var gpi = rdh / M_TO_FT / tan(Math.toRadians(angle))
        var fromGp = false
        if (gp?.position != null) {
            val (along, cross) = alongCrossM(thr, brg, gp.position)
            val h = along * tan(Math.toRadians(angle)) * M_TO_FT
            if (along in 150.0..550.0 && abs(cross) in 60.0..250.0 && h in 30.0..90.0) {
                rdh = h; gpi = along; fromGp = true
                checks += "GP antenna ${"%.0f".format(along)} m past the threshold, ${"%.0f".format(abs(cross))} m ${if (cross > 0) "right" else "left"} of the centreline: RDH ${"%.0f".format(rdh)} ft"
            } else notes += "GP antenna position gives an implausible threshold crossing height; standard ${DEFAULT_RDH_FT.toInt()} ft used"
        } else notes += "GP antenna position not available; standard ${DEFAULT_RDH_FT.toInt()} ft threshold crossing height used"

        if (loc.position != null) {
            val (along, cross) = alongCrossM(thr, brg, loc.position)
            val len = r.end?.let { distanceM(thr, it) }
            if (abs(cross) <= 40.0 && (len == null || along > len)) checks += "Localizer antenna on the extended centreline (${"%.0f".format(abs(cross))} m off), ${"%.0f".format(along - (len ?: 0.0))} m beyond the runway end"
            else notes += "Localizer antenna is ${"%.0f".format(abs(cross))} m off the centreline in AD 2.19; check the official chart (offset localizer?)"
        }

        val dmePos = dme?.position
        val dmeH = (dme?.elevationFt ?: (thrElev + 20.0)) / M_TO_FT
        val rEarth = EARTH_RADIUS_M + thrElev / M_TO_FT
        fun pointAt(dNm: Double): GlidePoint {
            val dM = dNm * 1852.0
            val hat = glideHeightM(dM + gpi, angle, rEarth) * M_TO_FT
            val pos = destinationPoint(thr.lat, thr.lon, brg + 180.0, dM)
            val alt = thrElev + hat
            val dmeNm = dmePos?.let { slantRangeM(pos, alt / M_TO_FT, it, dmeH) / 1852.0 }
            return GlidePoint(dNm, alt, hat, dmeNm, pos)
        }
        val profile = distancesNm.map { pointAt(it) }
        val crossings = listOf(1000, 1500, 2000, 2500, 3000).map { target ->
            var lo = 0.0; var hi = 25.0
            repeat(50) { val mid = (lo + hi) / 2; if (pointAt(mid).hatFt < target) lo = mid else hi = mid }
            target to (lo + hi) / 2
        }
        if (dmePos == null) notes += "DME position not available; DME readings not shown"

        val mv = ad.magVarAt(year)
        val mag = mv?.let { trueToMagnetic(brg, it) }
        val dmeAtThr = dmePos?.let { slantRangeM(thr, (thrElev + rdh) / M_TO_FT, it, dmeH) / 1852.0 }
        return IlsApproach(
            ad.icao, rwy, loc.ident, loc.freq, loc.category, dme?.channel, brg, mag, mv, angle, angleStated,
            thr, thrElev, rdh, fromGp, r.end, loc.position, gp?.position, dmePos, dme?.elevationFt, dmeAtThr,
            profile, crossings, notes, checks,
        )
    }
}
