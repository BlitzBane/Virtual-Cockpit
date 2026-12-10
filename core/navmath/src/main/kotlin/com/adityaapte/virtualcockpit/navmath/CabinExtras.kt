package com.adityaapte.virtualcockpit.navmath

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Experimental "creative sweep" helpers: audio spectrum (engine tone, chimes), dead reckoning,
 * ionosphere from dual-frequency GNSS, in-flight Wi-Fi portal parsing and vibration events.
 * For interest only: a phone in a cabin is not an aircraft sensor.
 */

/** In-place radix-2 FFT. [re] and [im] must have the same power-of-two length. */
object Fft {
    fun transform(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        require(n == im.size && n > 0 && n and (n - 1) == 0) { "length must be a power of two" }
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k + len / 2] = re[i + k] - ar; im[i + k + len / 2] = im[i + k] - ai
                    re[i + k] += ar; im[i + k] += ai
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Magnitude spectrum in dB (Hann window) of a block of PCM samples; bins 0..n/2-1. */
    fun spectrumDb(samples: ShortArray, n: Int = 4096): DoubleArray {
        val re = DoubleArray(n); val im = DoubleArray(n)
        val m = minOf(n, samples.size)
        for (i in 0 until m) re[i] = samples[i] / 32768.0 * (0.5 - 0.5 * cos(2 * PI * i / (m - 1).coerceAtLeast(1)))
        transform(re, im)
        return DoubleArray(n / 2) { k -> 20 * log10(sqrt(re[k] * re[k] + im[k] * im[k]) + 1e-9) }
    }
}

object Spectrum {
    data class Peak(val hz: Double, val db: Double, val prominenceDb: Double)

    /**
     * Strongest tonal peak between [loHz] and [hiHz]: the bin that stands highest above the median
     * of its neighbourhood (so a broad roar does not count as a tone). Parabolic interpolation.
     */
    fun tonalPeak(specDb: DoubleArray, sampleRate: Int, loHz: Double, hiHz: Double, minProminenceDb: Double = 8.0): Peak? {
        val n = specDb.size * 2
        val binHz = sampleRate.toDouble() / n
        val lo = (loHz / binHz).toInt().coerceAtLeast(2)
        val hi = (hiHz / binHz).toInt().coerceAtMost(specDb.size - 3)
        if (hi <= lo) return null
        var best: Peak? = null
        for (k in lo..hi) {
            if (specDb[k] < specDb[k - 1] || specDb[k] < specDb[k + 1]) continue
            val w = 12
            val neigh = (maxOf(0, k - w)..minOf(specDb.size - 1, k + w)).filter { abs(it - k) > 2 }.map { specDb[it] }.sorted()
            val floor = neigh[neigh.size / 2]
            val prom = specDb[k] - floor
            if (prom < minProminenceDb) continue
            val a = specDb[k - 1]; val b = specDb[k]; val c = specDb[k + 1]
            val den = a - 2 * b + c
            val off = if (den != 0.0) (0.5 * (a - c) / den).coerceIn(-0.5, 0.5) else 0.0
            val p = Peak((k + off) * binHz, b, prom)
            if (best == null || p.prominenceDb > best.prominenceDb) best = p
        }
        return best
    }
}

/**
 * Engine tone tracker. A turbofan's fan tone is proportional to N1, so the tone relative to the
 * tone heard on the takeoff roll gives a relative N1 (takeoff N1 is typically about 90-95 %).
 */
class EngineTone(private val takeoffN1Pct: Double = 92.0) {
    @Volatile var referenceHz: Double? = null; private set
    private val recent = ArrayDeque<Double>()

    /** Feed one tonal peak; returns the median tone of the last few blocks. */
    @Synchronized fun onPeak(hz: Double?): Double? {
        if (hz != null) { recent.addLast(hz); while (recent.size > 7) recent.removeFirst() }
        return median()
    }
    @Synchronized fun median(): Double? = recent.takeIf { it.size >= 3 }?.sorted()?.let { it[it.size / 2] }
    /** Call once during the takeoff roll (high power): the current tone becomes the reference. */
    @Synchronized fun captureTakeoff() { median()?.let { referenceHz = it } }
    @Synchronized fun setReference(hz: Double?) { referenceHz = hz }
    @Synchronized fun n1Pct(hz: Double?): Double? {
        val r = referenceHz ?: return null
        val h = hz ?: return null
        return (h / r * takeoffN1Pct).coerceIn(0.0, 110.0)
    }
}

/**
 * Cabin chime detector (seatbelt sign, crew call): a clear tone between 400 and 3000 Hz that
 * appears suddenly (at least [riseDb] above the previous second) and fades within ~2 s.
 */
class ChimeDetector(private val riseDb: Double = 15.0, private val minGapMs: Long = 4000) {
    private var baseline: Double? = null
    private var lastChimeMs = Long.MIN_VALUE / 2

    /** Feed one block's tonal peak (or null). Returns the chime frequency when a chime starts. */
    fun onBlock(nowMs: Long, peak: Spectrum.Peak?): Double? {
        val level = peak?.db ?: -120.0
        val b = baseline
        baseline = if (b == null) level else b * 0.8 + level * 0.2
        if (peak == null || b == null) return null
        if (peak.hz !in 400.0..3000.0 || peak.prominenceDb < 15.0) return null
        if (level - b < riseDb || nowMs - lastChimeMs < minGapMs) return null
        lastChimeMs = nowMs
        return peak.hz
    }
}

object DeadReckoning {
    /** Position after [elapsedS] seconds at [gsKt] on true [trackDeg] from (lat, lon). */
    fun project(lat: Double, lon: Double, trackDeg: Double, gsKt: Double, elapsedS: Double): GeoPoint =
        destinationPoint(lat, lon, trackDeg, gsKt * 1852.0 / 3600.0 * elapsedS)

    /** Rough position uncertainty (NM) growing with time without a fix: 2 % of distance + 0.5 NM/min. */
    fun uncertaintyNm(gsKt: Double, elapsedS: Double): Double = gsKt * elapsedS / 3600.0 * 0.02 + elapsedS / 60.0 * 0.5
}

object Ionosphere {
    const val F_L1 = 1575.42e6
    const val F_L5 = 1176.45e6
    const val C = 299_792_458.0

    /**
     * Slant total electron content (TECU) from pseudoranges on two frequencies of one satellite
     * (geometry-free combination). Phone code ranges are noisy and carry receiver biases, so the
     * absolute value is rough; changes over time are more meaningful.
     */
    fun stecTecu(prHiM: Double, prLoM: Double, fHi: Double = F_L1, fLo: Double = F_L5): Double {
        val k = fHi * fHi * fLo * fLo / (40.3 * (fHi * fHi - fLo * fLo))
        return (prLoM - prHiM) * k / 1e16
    }

    /** Extra L1 range delay (m) for a given TEC. */
    fun l1DelayM(tecu: Double): Double = 40.3 * tecu * 1e16 / (F_L1 * F_L1)

    /**
     * Pseudorange (m) from Android raw measurement fields for GPS/Galileo (time of week):
     * receiver time minus satellite transmit time.
     */
    fun pseudorangeM(timeNanos: Long, fullBiasNanos: Long, biasNanos: Double, timeOffsetNanos: Double, receivedSvTimeNanos: Long): Double? {
        val weekNs = 604_800L * 1_000_000_000L
        val gpsTime = timeNanos - fullBiasNanos
        val rxTow = Math.floorMod(gpsTime, weekNs).toDouble() + timeOffsetNanos - biasNanos
        var dt = rxTow - receivedSvTimeNanos
        if (dt > weekNs / 2) dt -= weekNs
        if (dt < 0 || dt > 0.2e9) return null
        return dt * 1e-9 * C
    }
}

/**
 * In-flight Wi-Fi portals serve a small JSON with the aircraft's position (where the airline
 * offers it free on the portal). Field names differ per provider, so this looks for well-known
 * keys anywhere in the text without needing a JSON library.
 */
object PortalJson {
    data class Data(
        val lat: Double? = null, val lon: Double? = null, val altFt: Double? = null, val gsKt: Double? = null,
        val headingDeg: Double? = null, val vsFpm: Double? = null, val oatC: Double? = null,
        val flight: String? = null, val tail: String? = null, val airline: String? = null,
        val origin: String? = null, val destination: String? = null, val minutesToGo: Double? = null, val distToGoNm: Double? = null,
    ) {
        val hasPosition get() = lat != null && lon != null && abs(lat) <= 90 && abs(lon) <= 180 && !(lat == 0.0 && lon == 0.0)
        val useful get() = hasPosition || altFt != null || flight != null || tail != null
    }

    private fun num(text: String, vararg keys: String): Double? {
        for (k in keys) {
            val m = Regex("\"" + Regex.escape(k) + "\"\\s*:\\s*\"?(-?\\d+(?:\\.\\d+)?)\"?", RegexOption.IGNORE_CASE).find(text)
            if (m != null) return m.groupValues[1].toDoubleOrNull()
        }
        return null
    }

    private fun str(text: String, vararg keys: String): String? {
        for (k in keys) {
            val m = Regex("\"" + Regex.escape(k) + "\"\\s*:\\s*\"([^\"]{1,40})\"", RegexOption.IGNORE_CASE).find(text)
            if (m != null && m.groupValues[1].isNotBlank()) return m.groupValues[1].trim()
        }
        return null
    }

    /**
     * [speedUnit]: "kt", "mph" or "kmh" for providers that are known to report other units
     * (Southwest's portal uses statute miles).
     */
    fun parse(text: String, speedUnit: String = "kt", distUnit: String = "nm"): Data {
        val spd = num(text, "groundSpeedKnots", "groundSpeed", "ground_speed", "gspdVal", "HSpeed", "speed")
        val f = when (speedUnit) { "mph" -> 0.868976; "kmh" -> 0.539957; else -> 1.0 }
        val dist = num(text, "distDest", "dist_remain", "distanceToDestination", "distanceRemaining")
        val df = when (distUnit) { "mi" -> 0.868976; "km" -> 0.539957; else -> 1.0 }
        return Data(
            lat = num(text, "latitude", "lat"),
            lon = num(text, "longitude", "lon", "lng"),
            altFt = num(text, "altitude", "altVal", "alt", "altitudeFeet"),
            gsKt = spd?.let { it * f },
            headingDeg = num(text, "heading", "trueHeading", "track"),
            vsFpm = num(text, "VSpeed", "verticalSpeed"),
            oatC = num(text, "temperature", "outsideAirTemperature", "oat"),
            flight = str(text, "flightNumber", "flightNumberInfo", "flight_number", "flightNo", "flight"),
            tail = str(text, "tailNumber", "tailId", "tail", "tail_number"),
            airline = str(text, "airlineName", "airline", "airlineCodeIata", "airlineCode"),
            origin = str(text, "departureAirportCodeIata", "departureAirportCode", "flightOrigin", "origin", "orig"),
            destination = str(text, "destinationAirportCodeIata", "destinationAirportCode", "flightDestination", "destination", "dest"),
            minutesToGo = num(text, "flightMinutesRemaining", "timeToDestination", "ttgc", "minutesRemaining"),
            distToGoNm = dist?.let { it * df },
        )
    }

    /** Airline guessed from a Wi-Fi network name (SSID), for display only. */
    fun airlineFromSsid(ssid: String?): String? {
        val s = ssid?.trim('"')?.lowercase() ?: return null
        val known = listOf(
            "gogoinflight" to "Gogo (US carriers)", "aa-inflight" to "American Airlines", "aainflight" to "American Airlines",
            "united" to "United Airlines", "deltawifi" to "Delta", "delta wi-fi" to "Delta", "southwestwifi" to "Southwest",
            "jetblue" to "JetBlue", "flynet" to "Lufthansa Group", "boardconnect" to "Lufthansa Group", "onair" to "OnAir (Emirates, others)",
            "emirates" to "Emirates", "qatar" to "Qatar Airways", "oryxcomms" to "Qatar Airways", "air india" to "Air India",
            "airindia" to "Air India", "vistara" to "Vistara", "british airways" to "British Airways", "ba-wifi" to "British Airways",
            "virgin" to "Virgin Atlantic", "singapore" to "Singapore Airlines", "krisworld" to "Singapore Airlines",
            "etihad" to "Etihad", "turkish" to "Turkish Airlines", "panasonic" to "Panasonic Avionics", "inflight" to "In-flight Wi-Fi",
        )
        return known.firstOrNull { s.contains(it.first) }?.second
    }
}

/**
 * Vibration events (experimental): gear or flap extension and reversers show as a sustained step
 * in cabin vibration. A step of [ratio] x the preceding baseline for at least [holdS] seconds
 * raises one event; events are only suggested, never asserted.
 */
class VibrationEvents(private val ratio: Double = 1.8, private val holdS: Int = 4, private val minGapS: Int = 60) {
    private val hist = ArrayDeque<Double>()
    private var aboveFor = 0
    private var sinceLast = Int.MAX_VALUE / 2

    /** Feed the RMS g of one second. Returns true on the second an event is detected. */
    fun onSecond(rmsG: Double): Boolean {
        sinceLast++
        val base = hist.takeIf { it.size >= 20 }?.take(hist.size - holdS)?.sorted()?.let { it[it.size / 2] }
        hist.addLast(rmsG); while (hist.size > 60) hist.removeFirst()
        if (base == null || base <= 0.0) return false
        aboveFor = if (rmsG > base * ratio && rmsG > 0.02) aboveFor + 1 else 0
        if (aboveFor >= holdS && sinceLast >= minGapS) { sinceLast = 0; aboveFor = 0; return true }
        return false
    }
}
