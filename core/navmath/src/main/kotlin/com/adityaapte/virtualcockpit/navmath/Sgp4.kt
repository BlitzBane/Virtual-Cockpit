package com.adityaapte.virtualcockpit.navmath

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Satellite passes for the Window Planetarium: two-line elements (TLE, as CelesTrak publishes them)
 * propagated with SGP4, the standard NORAD model (Vallado et al. 2006, "Revisiting Spacetrack
 * Report #3"), WGS-72 constants. Near-Earth orbits only (period under 225 min): the ISS, the Chinese
 * station and Starlink, which is all a window watcher can see moving. Deep-space orbits are refused.
 */
class Tle(
    val name: String, val noradId: Int, val epochMs: Long,
    val bstar: Double, val inclDeg: Double, val raanDeg: Double, val ecc: Double, val argpDeg: Double,
    val meanAnomDeg: Double, val revsPerDay: Double,
    /** International designator, e.g. "98067A" (launch year 98, launch 067, piece A). */
    val intlDes: String,
) {
    companion object {
        /** Parses a 3-line (name + two lines) or 2-line set. Returns null for a malformed set. */
        fun parse(name: String?, l1: String, l2: String): Tle? = runCatching {
            require(l1.length >= 64 && l2.length >= 63 && l1[0] == '1' && l2[0] == '2')
            val id = l1.substring(2, 7).trim().toInt()
            val yy = l1.substring(18, 20).trim().toInt()
            val day = l1.substring(20, 32).trim().toDouble()
            val year = if (yy < 57) 2000 + yy else 1900 + yy
            val jan1 = java.time.LocalDate.of(year, 1, 1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
            val epoch = jan1 + ((day - 1.0) * 86_400_000.0).toLong()
            Tle(
                name = name?.trim()?.removePrefix("0 ")?.ifEmpty { null } ?: "NORAD $id",
                noradId = id, epochMs = epoch,
                bstar = expField(l1.substring(53, 61)),
                inclDeg = l2.substring(8, 16).trim().toDouble(),
                raanDeg = l2.substring(17, 25).trim().toDouble(),
                ecc = ("0." + l2.substring(26, 33).trim()).toDouble(),
                argpDeg = l2.substring(34, 42).trim().toDouble(),
                meanAnomDeg = l2.substring(43, 51).trim().toDouble(),
                revsPerDay = l2.substring(52, 63).trim().toDouble(),
                intlDes = l1.substring(9, 17).trim(),
            )
        }.getOrNull()

        /** "-11606-4" style assumed-decimal exponent field. */
        private fun expField(s: String): Double {
            val t = s.trim()
            if (t.isEmpty()) return 0.0
            val sign = if (t.startsWith("-")) -1.0 else 1.0
            val body = t.trimStart('-', '+')
            val expPos = body.indexOfLast { it == '-' || it == '+' }
            if (expPos <= 0) return sign * ("0.$body").toDouble()
            val mant = ("0." + body.substring(0, expPos)).toDouble()
            val exp = body.substring(expPos).toInt()
            return sign * mant * 10.0.pow(exp)
        }

        /** Parses a CelesTrak FORMAT=tle text (name line + two element lines per satellite). */
        fun parseAll(text: String): List<Tle> {
            val lines = text.lines().map { it.trimEnd() }.filter { it.isNotEmpty() }
            val out = ArrayList<Tle>()
            var i = 0
            while (i < lines.size) {
                if (lines[i].startsWith("1 ") && i + 1 < lines.size && lines[i + 1].startsWith("2 ")) {
                    Tle.parse(null, lines[i], lines[i + 1])?.let { out += it }; i += 2
                } else if (i + 2 < lines.size && lines[i + 1].startsWith("1 ") && lines[i + 2].startsWith("2 ")) {
                    Tle.parse(lines[i], lines[i + 1], lines[i + 2])?.let { out += it }; i += 3
                } else i++
            }
            return out
        }
    }
}

/** SGP4 propagator for one near-Earth satellite. [positionKm] gives TEME coordinates. */
class Sgp4(val tle: Tle) {
    private val re = 6378.135
    private val mu = 398600.8
    private val xke = 60.0 / sqrt(re * re * re / mu)
    private val j2 = 0.001082616
    private val j3 = -0.00000253881
    private val j4 = -0.00000165597
    private val j3oj2 = j3 / j2
    private val x2o3 = 2.0 / 3.0
    private val twoPi = 2 * PI

    private val ecco = tle.ecc
    private val inclo = Math.toRadians(tle.inclDeg)
    private val nodeo = Math.toRadians(tle.raanDeg)
    private val argpo = Math.toRadians(tle.argpDeg)
    private val mo = Math.toRadians(tle.meanAnomDeg)
    private val bstar = tle.bstar
    private val no: Double
    private val isimp: Boolean
    private val aycof: Double; private val con41: Double; private val cc1: Double; private val cc4: Double; private val cc5: Double
    private val d2: Double; private val d3: Double; private val d4: Double; private val delmo: Double; private val eta: Double
    private val argpdot: Double; private val omgcof: Double; private val sinmao: Double; private val t2cof: Double
    private val t3cof: Double; private val t4cof: Double; private val t5cof: Double; private val x1mth2: Double
    private val x7thm1: Double; private val mdot: Double; private val nodedot: Double; private val xlcof: Double
    private val xmcof: Double; private val nodecf: Double

    /** False when the set is deep-space (period >= 225 min) or degenerate; [positionKm] then returns null. */
    val ok: Boolean

    init {
        val noKozai = tle.revsPerDay * twoPi / 1440.0
        val eccsq = ecco * ecco; val omeosq = 1 - eccsq; val rteosq = sqrt(omeosq)
        val cosio = cos(inclo); val cosio2 = cosio * cosio
        val ak = (xke / noKozai).pow(x2o3)
        val d1 = 0.75 * j2 * (3 * cosio2 - 1) / (rteosq * omeosq)
        var del = d1 / (ak * ak)
        val adel = ak * (1 - del * del - del * (1.0 / 3.0 + 134 * del * del / 81))
        del = d1 / (adel * adel)
        no = noKozai / (1 + del)
        val ao = (xke / no).pow(x2o3)
        val sinio = sin(inclo)
        val po = ao * omeosq
        val con42 = 1 - 5 * cosio2
        con41 = -con42 - cosio2 - cosio2
        val posq = po * po
        val rp = ao * (1 - ecco)
        isimp = rp < 220.0 / re + 1
        var sfour = 78.0 / re + 1
        var qzms24 = ((120.0 - 78.0) / re).pow(4)
        val perige = (rp - 1) * re
        if (perige < 156) {
            sfour = if (perige < 98) 20.0 else perige - 78
            qzms24 = ((120 - sfour) / re).pow(4)
            sfour = sfour / re + 1
        }
        val pinvsq = 1 / posq
        val tsi = 1 / (ao - sfour)
        eta = ao * ecco * tsi
        val etasq = eta * eta
        val eeta = ecco * eta
        val psisq = abs(1 - etasq)
        val coef = qzms24 * tsi.pow(4)
        val coef1 = coef / psisq.pow(3.5)
        val cc2 = coef1 * no * (ao * (1 + 1.5 * etasq + eeta * (4 + etasq)) + 0.375 * j2 * tsi / psisq * con41 * (8 + 3 * etasq * (8 + etasq)))
        cc1 = bstar * cc2
        val cc3 = if (ecco > 1e-4) -2 * coef * tsi * j3oj2 * no * sinio / ecco else 0.0
        x1mth2 = 1 - cosio2
        cc4 = 2 * no * coef1 * ao * omeosq * (eta * (2 + 0.5 * etasq) + ecco * (0.5 + 2 * etasq) -
            j2 * tsi / (ao * psisq) * (-3 * con41 * (1 - 2 * eeta + etasq * (1.5 - 0.5 * eeta)) +
                0.75 * x1mth2 * (2 * etasq - eeta * (1 + etasq)) * cos(2 * argpo)))
        cc5 = 2 * coef1 * ao * omeosq * (1 + 2.75 * (etasq + eeta) + eeta * etasq)
        val cosio4 = cosio2 * cosio2
        val temp1 = 1.5 * j2 * pinvsq * no
        val temp2 = 0.5 * temp1 * j2 * pinvsq
        val temp3 = -0.46875 * j4 * pinvsq * pinvsq * no
        mdot = no + 0.5 * temp1 * rteosq * con41 + 0.0625 * temp2 * rteosq * (13 - 78 * cosio2 + 137 * cosio4)
        argpdot = -0.5 * temp1 * con42 + 0.0625 * temp2 * (7 - 114 * cosio2 + 395 * cosio4) + temp3 * (3 - 36 * cosio2 + 49 * cosio4)
        val xhdot1 = -temp1 * cosio
        nodedot = xhdot1 + (0.5 * temp2 * (4 - 19 * cosio2) + 2 * temp3 * (3 - 7 * cosio2)) * cosio
        omgcof = bstar * cc3 * cos(argpo)
        xmcof = if (ecco > 1e-4) -x2o3 * coef * bstar / eeta else 0.0
        nodecf = 3.5 * omeosq * xhdot1 * cc1
        t2cof = 1.5 * cc1
        xlcof = if (abs(cosio + 1) > 1.5e-12) -0.25 * j3oj2 * sinio * (3 + 5 * cosio) / (1 + cosio)
        else -0.25 * j3oj2 * sinio * (3 + 5 * cosio) / 1.5e-12
        aycof = -0.5 * j3oj2 * sinio
        delmo = (1 + eta * cos(mo)).pow(3)
        sinmao = sin(mo)
        x7thm1 = 7 * cosio2 - 1
        if (!isimp) {
            val cc1sq = cc1 * cc1
            d2 = 4 * ao * tsi * cc1sq
            val temp = d2 * tsi * cc1 / 3
            d3 = (17 * ao + sfour) * temp
            d4 = 0.5 * temp * ao * tsi * (221 * ao + 31 * sfour) * cc1
            t3cof = d2 + 2 * cc1sq
            t4cof = 0.25 * (3 * d3 + cc1 * (12 * d2 + 10 * cc1sq))
            t5cof = 0.2 * (3 * d4 + 12 * cc1 * d3 + 6 * d2 * d2 + 15 * cc1sq * (2 * d2 + cc1sq))
        } else { d2 = 0.0; d3 = 0.0; d4 = 0.0; t3cof = 0.0; t4cof = 0.0; t5cof = 0.0 }
        ok = twoPi / no < 225.0 && ecco < 1.0 && ecco >= 0.0
    }

    /** TEME position (km) at [epochMs], or null for a deep-space set or a decayed orbit. */
    fun positionKm(epochMs: Long): DoubleArray? = propagate((epochMs - tle.epochMs) / 60_000.0)?.first

    /** TEME position (km) and velocity (km/s) [tsinceMin] minutes after the element epoch. */
    fun propagate(tsinceMin: Double): Pair<DoubleArray, DoubleArray>? {
        if (!ok) return null
        val t = tsinceMin
        val xmdf = mo + mdot * t
        val argpdf = argpo + argpdot * t
        val nodedf = nodeo + nodedot * t
        var argpm = argpdf; var mm = xmdf
        val t2 = t * t
        var nodem = nodedf + nodecf * t2
        var tempa = 1 - cc1 * t
        var tempe = bstar * cc4 * t
        var templ = t2cof * t2
        if (!isimp) {
            val delomg = omgcof * t
            val delmtemp = 1 + eta * cos(xmdf)
            val delm = xmcof * (delmtemp * delmtemp * delmtemp - delmo)
            val temp = delomg + delm
            mm = xmdf + temp
            argpm = argpdf - temp
            val t3 = t2 * t; val t4 = t3 * t
            tempa = tempa - d2 * t2 - d3 * t3 - d4 * t4
            tempe += bstar * cc5 * (sin(mm) - sinmao)
            templ += t3cof * t3 + t4 * (t4cof + t * t5cof)
        }
        val am = (xke / no).pow(x2o3) * tempa * tempa
        val nm = xke / am.pow(1.5)
        var em = ecco - tempe
        if (em >= 1.0 || em < -0.001 || am < 0.95) return null
        if (em < 1e-6) em = 1e-6
        mm += no * templ
        var xlm = mm + argpm + nodem
        nodem %= twoPi; argpm %= twoPi; xlm %= twoPi
        mm = ((xlm - argpm - nodem) % twoPi + twoPi) % twoPi
        val sinip = sin(inclo); val cosip = cos(inclo)
        val axnl = em * cos(argpm)
        var temp = 1 / (am * (1 - em * em))
        val aynl = em * sin(argpm) + temp * aycof
        val xl = mm + argpm + nodem + temp * xlcof * axnl
        val u = ((xl - nodem) % twoPi + twoPi) % twoPi
        var eo1 = u; var tem5 = 9999.9; var ktr = 1
        var sineo1 = 0.0; var coseo1 = 0.0
        while (abs(tem5) >= 1e-12 && ktr <= 10) {
            sineo1 = sin(eo1); coseo1 = cos(eo1)
            tem5 = 1 - coseo1 * axnl - sineo1 * aynl
            tem5 = (u - aynl * coseo1 + axnl * sineo1 - eo1) / tem5
            if (abs(tem5) >= 0.95) tem5 = if (tem5 > 0) 0.95 else -0.95
            eo1 += tem5; ktr++
        }
        val ecose = axnl * coseo1 + aynl * sineo1
        val esine = axnl * sineo1 - aynl * coseo1
        val el2 = axnl * axnl + aynl * aynl
        val pl = am * (1 - el2)
        if (pl < 0) return null
        val rl = am * (1 - ecose)
        val rdotl = sqrt(am) * esine / rl
        val rvdotl = sqrt(pl) / rl
        val betal = sqrt(1 - el2)
        temp = esine / (1 + betal)
        val sinu = am / rl * (sineo1 - aynl - axnl * temp)
        val cosu = am / rl * (coseo1 - axnl + aynl * temp)
        var su = atan2(sinu, cosu)
        val sin2u = (cosu + cosu) * sinu
        val cos2u = 1 - 2 * sinu * sinu
        temp = 1 / pl
        val temp1 = 0.5 * j2 * temp
        val temp2 = temp1 * temp
        val mrt = rl * (1 - 1.5 * temp2 * betal * con41) + 0.5 * temp1 * x1mth2 * cos2u
        su -= 0.25 * temp2 * x7thm1 * sin2u
        val xnode = nodem + 1.5 * temp2 * cosip * sin2u
        val xinc = inclo + 1.5 * temp2 * cosip * sinip * cos2u
        val mvt = rdotl - nm * temp1 * x1mth2 * sin2u / xke
        val rvdot = rvdotl + nm * temp1 * (x1mth2 * cos2u + 1.5 * con41) / xke
        val sinsu = sin(su); val cossu = cos(su); val snod = sin(xnode); val cnod = cos(xnode)
        val sini = sin(xinc); val cosi = cos(xinc)
        val xmx = -snod * cosi; val xmy = cnod * cosi
        val ux = xmx * sinsu + cnod * cossu; val uy = xmy * sinsu + snod * cossu; val uz = sini * sinsu
        val vx = xmx * cossu - cnod * sinsu; val vy = xmy * cossu - snod * sinsu; val vz = sini * cossu
        if (mrt < 1.0) return null   // below the surface: decayed
        val vk = re * xke / 60.0
        return doubleArrayOf(mrt * ux * re, mrt * uy * re, mrt * uz * re) to
            doubleArrayOf((mvt * ux + rvdot * vx) * vk, (mvt * uy + rvdot * vy) * vk, (mvt * uz + rvdot * vz) * vk)
    }
}

/**
 * Pass prediction: when a satellite rises, culminates and sets for an observer who may be moving
 * (an aircraft), and whether it can be seen (sunlit satellite against a dark sky).
 */
object SatPasses {
    data class Look(val elDeg: Double, val azDeg: Double, val rangeKm: Double, val sunlit: Boolean)

    data class Pass(
        val name: String, val noradId: Int,
        val startMs: Long, val peakMs: Long, val endMs: Long,
        val peakElDeg: Double, val peakAzDeg: Double, val startAzDeg: Double, val endAzDeg: Double,
        /** Some part of the pass is sunlit while the observer's sky is dark. */
        val visible: Boolean,
        /** Time the visible part starts (the satellite may rise in shadow or leave the shadow mid-pass). */
        val visibleStartMs: Long?, val visibleEndMs: Long?,
    )

    /** An observer at [epochMs]: latitude, longitude (deg) and height (metres). */
    fun interface Observer { fun at(epochMs: Long): Triple<Double, Double, Double> }

    private const val A_WGS84 = 6378.137
    private const val F_WGS84 = 1 / 298.257223563
    private const val AU_KM = 149_597_870.7

    /** Observer position in the TEME-like frame (km) at a time, rotated by GMST. */
    private fun observerTeme(latDeg: Double, lonDeg: Double, hM: Double, epochMs: Long): DoubleArray {
        val lat = Math.toRadians(latDeg)
        val e2 = F_WGS84 * (2 - F_WGS84)
        val n = A_WGS84 / sqrt(1 - e2 * sin(lat) * sin(lat))
        val h = hM / 1000.0
        val theta = Math.toRadians(Sky.gmstDeg(epochMs) + lonDeg)
        val rxy = (n + h) * cos(lat)
        return doubleArrayOf(rxy * cos(theta), rxy * sin(theta), (n * (1 - e2) + h) * sin(lat))
    }

    /** Sun direction (unit) in the equatorial frame of date. */
    private fun sunUnit(epochMs: Long): DoubleArray {
        val s = Sky.sun(epochMs)
        val ra = Math.toRadians(s.raDeg); val dec = Math.toRadians(s.decDeg)
        return doubleArrayOf(cos(dec) * cos(ra), cos(dec) * sin(ra), sin(dec))
    }

    /** True when the satellite at [r] (km) is outside the Earth's (cylindrical) shadow. */
    fun sunlit(r: DoubleArray, epochMs: Long): Boolean {
        val s = sunUnit(epochMs)
        val dot = r[0] * s[0] + r[1] * s[1] + r[2] * s[2]
        if (dot > 0) return true
        val px = r[0] - dot * s[0]; val py = r[1] - dot * s[1]; val pz = r[2] - dot * s[2]
        return sqrt(px * px + py * py + pz * pz) > A_WGS84
    }

    /** Elevation, azimuth and range of the satellite from an observer at a time. */
    fun look(sat: Sgp4, latDeg: Double, lonDeg: Double, hM: Double, epochMs: Long): Look? {
        val r = sat.positionKm(epochMs) ?: return null
        val o = observerTeme(latDeg, lonDeg, hM, epochMs)
        val rx = r[0] - o[0]; val ry = r[1] - o[1]; val rz = r[2] - o[2]
        val lat = Math.toRadians(latDeg)
        val theta = Math.toRadians(Sky.gmstDeg(epochMs) + lonDeg)
        // South-east-zenith components.
        val s = sin(lat) * cos(theta) * rx + sin(lat) * sin(theta) * ry - cos(lat) * rz
        val e = -sin(theta) * rx + cos(theta) * ry
        val z = cos(lat) * cos(theta) * rx + cos(lat) * sin(theta) * ry + sin(lat) * rz
        val range = sqrt(rx * rx + ry * ry + rz * rz)
        val el = Math.toDegrees(asin((z / range).coerceIn(-1.0, 1.0)))
        val az = Sky.norm360(Math.toDegrees(atan2(e, -s)))
        return Look(el, az, range, sunlit(r, epochMs))
    }

    /**
     * Passes between [fromMs] and [toMs] that climb above [minElDeg]. The observer's sky counts as dark
     * when the Sun is below [darkSunDeg] there. Coarse 30 s steps, then the peak is refined to a second.
     */
    fun find(sat: Sgp4, observer: Observer, fromMs: Long, toMs: Long, minElDeg: Double = 0.0, darkSunDeg: Double = -6.0,
             stepMs: Long = 30_000): List<Pass> {
        if (!sat.ok) return emptyList()
        val out = ArrayList<Pass>()
        var t = fromMs
        var inPass = false
        var start = 0L; var startAz = 0.0; var peakEl = -90.0; var peakAz = 0.0; var peakT = 0L
        var visStart: Long? = null; var visEnd: Long? = null
        var lastAz = 0.0
        fun lookAt(ms: Long): Look? { val (la, lo, h) = observer.at(ms); return look(sat, la, lo, h, ms) }
        fun dark(ms: Long): Boolean { val (la, lo, _) = observer.at(ms); return Sky.toHorizontal(Sky.sun(ms), la, lo, ms).altDeg < darkSunDeg }
        while (t <= toMs) {
            val l = lookAt(t) ?: return out
            if (l.elDeg >= minElDeg) {
                if (!inPass) { inPass = true; start = t; startAz = l.azDeg; peakEl = -90.0; visStart = null; visEnd = null }
                if (l.elDeg > peakEl) { peakEl = l.elDeg; peakAz = l.azDeg; peakT = t }
                if (l.sunlit && dark(t)) { if (visStart == null) visStart = t; visEnd = t }
                lastAz = l.azDeg
            } else if (inPass) {
                inPass = false
                // Refine the peak to a second around the coarse best.
                var bestT = peakT; var bestEl = peakEl; var bestAz = peakAz
                var s = peakT - stepMs
                while (s <= peakT + stepMs) { lookAt(s)?.let { if (it.elDeg > bestEl) { bestEl = it.elDeg; bestAz = it.azDeg; bestT = s } }; s += 1000 }
                out += Pass(sat.tle.name, sat.tle.noradId, start, bestT, t, bestEl, bestAz, startAz, lastAz, visStart != null, visStart, visEnd)
            }
            t += stepMs
        }
        return out
    }

    /** An observer flying a straight line from a fix at [fixMs] on a track at a ground speed, holding height. */
    fun deadReckoned(lat: Double, lon: Double, hM: Double, trackDeg: Double, gsMps: Double, fixMs: Long): Observer = Observer { ms ->
        val d = gsMps * ((ms - fixMs) / 1000.0).coerceAtLeast(0.0)
        if (d < 1) Triple(lat, lon, hM) else destinationPoint(lat, lon, trackDeg, d).let { Triple(it.lat, it.lon, hM) }
    }

    /**
     * A Starlink set still low in its orbit-raising phase (above ~15.4 revs a day, under ~400 km): the
     * bright "train" of a recent launch. Operational Starlinks at 550 km are faint and number thousands.
     */
    fun starlinkTrain(t: Tle): Boolean = t.revsPerDay >= 15.4
}
