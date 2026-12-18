package com.adityaapte.virtualcockpit.navmath

/**
 * Virtual First Officer: the standard callouts timed to the real flight, from GPS. Pure logic; the
 * app speaks [Callout.words] with the phone's text-to-speech.
 *
 * Take-off: "eighty knots", "V1", "rotate" on GPS ground speed against typical V-speeds for the
 * aircraft class (ground speed is not airspeed: a headwind makes the calls late), then "positive rate"
 * once climbing. Approach: "two thousand five hundred", "one thousand", "five hundred", "minimums",
 * "one hundred", "fifty" .. "twenty", "retard", from height above the arrival airport's elevation.
 * GPS height is good to about 10 m, so the last calls are approximate; each call leads the sample by
 * the speech delay so it is heard on time.
 *
 * Each call fires once per take-off or approach and re-arms after a go-around or the next take-off.
 */
class Callouts(private val speeds: VSpeeds = VSpeeds.NARROW) {
    enum class Callout(val words: String) {
        EIGHTY("eighty knots"), V1("vee one"), ROTATE("rotate"), POSITIVE_RATE("positive rate"),
        H2500("two thousand five hundred"), H1000("one thousand"), H500("five hundred"), MINIMUMS("minimums"),
        H100("one hundred"), H50("fifty"), H40("forty"), H30("thirty"), H20("twenty"), RETARD("retard"),
    }

    /** Typical V1 / VR (knots) by aircraft class. [eighty] = whether the 80 kt call is made. */
    data class VSpeeds(val v1: Double, val vr: Double, val eighty: Boolean = true) {
        companion object {
            val NARROW = VSpeeds(140.0, 145.0)
            val WIDE = VSpeeds(150.0, 157.0)
            val QUAD = VSpeeds(155.0, 163.0)
            val REGIONAL = VSpeeds(125.0, 130.0)
            val TURBOPROP = VSpeeds(105.0, 110.0, eighty = true)
            val BIZJET = VSpeeds(118.0, 124.0)
            val GA_SINGLE = VSpeeds(50.0, 55.0, eighty = false)
        }
    }

    /**
     * One sample. [heightAboveFieldFt] = GPS altitude minus the arrival (or departure) field elevation,
     * null when no airport is near. [vsFpm] = GPS vertical speed. [onGround] from the flight phase.
     */
    data class Sample(val timeMs: Long, val gsKt: Double?, val altFt: Double?, val heightAboveFieldFt: Double?,
                      val vsFpm: Double?, val onGround: Boolean)

    private val approach = listOf(
        2500.0 to Callout.H2500, 1000.0 to Callout.H1000, 500.0 to Callout.H500, 200.0 to Callout.MINIMUMS,
        100.0 to Callout.H100, 50.0 to Callout.H50, 40.0 to Callout.H40, 30.0 to Callout.H30, 20.0 to Callout.H20,
        12.0 to Callout.RETARD,
    )
    private val fired = HashSet<Callout>()
    private var rotateAltFt: Double? = null
    private var lastHeight: Double? = null
    private var airborneSeen = false

    /** Speech delay compensation: calls are made this many seconds ahead of the sample. */
    var leadS = 0.6

    /** Feed a sample; returns the calls to make now, in order. */
    fun update(s: Sample): List<Callout> {
        val out = ArrayList<Callout>()
        val gs = s.gsKt
        // ---- take-off roll (on the ground, accelerating) ----
        if (s.onGround) {
            if (gs != null && gs < 30) {
                // Slow on the ground: a new take-off can start, any approach is over.
                if (airborneSeen || fired.any { it.ordinal >= Callout.H2500.ordinal }) { fired.clear(); airborneSeen = false }
                fired.removeAll(listOf(Callout.EIGHTY, Callout.V1, Callout.ROTATE, Callout.POSITIVE_RATE))
                rotateAltFt = null
            }
            if (gs != null && !airborneSeen) {
                val ahead = gs + 2.0 * leadS   // a take-off accelerates ~2-3 kt/s
                if (speeds.eighty && ahead >= 80 && Callout.EIGHTY !in fired) {
                    fired += Callout.EIGHTY
                    if (gs < speeds.v1 - 10) out += Callout.EIGHTY
                }
                if (ahead >= speeds.v1 && Callout.V1 !in fired) { fired += Callout.V1; out += Callout.V1 }
                if (ahead >= speeds.vr && Callout.V1 in fired && Callout.ROTATE !in fired) { fired += Callout.ROTATE; out += Callout.ROTATE; rotateAltFt = s.altFt }
            }
        } else {
            if (Callout.ROTATE in fired && Callout.POSITIVE_RATE !in fired && !airborneSeen) {
                val gained = s.altFt != null && rotateAltFt != null && s.altFt - rotateAltFt!! >= 40
                if ((s.vsFpm ?: 0.0) >= 400 && (gained || rotateAltFt == null)) { fired += Callout.POSITIVE_RATE; out += Callout.POSITIVE_RATE; airborneSeen = true }
            }
            if ((s.altFt ?: 0.0) > 3000 || (s.heightAboveFieldFt ?: 0.0) > 3000) airborneSeen = true
            // In the air well above the field with no take-off seen (the landing demo starts on a 2,000 ft final,
            // or the app was opened in flight): the approach calls still count.
            if ((s.heightAboveFieldFt ?: 0.0) > 400) airborneSeen = true
        }

        // ---- approach (descending towards a field) ----
        val h = s.heightAboveFieldFt
        val vs = s.vsFpm
        if (h != null) {
            val prev = lastHeight
            // Go-around or climb-out: re-arm everything above the current height (with some margin).
            if (vs != null && vs > 500) approach.forEach { (t, c) -> if (h > t + 150) fired.remove(c) }
            val descending = vs != null && vs < -150
            val hAhead = h + (vs ?: 0.0) / 60.0 * leadS
            if (descending && prev != null && airborneSeen) {
                // Crossed since the last sample (or about to, given the speech delay). When several fall in one
                // gap (a GPS dropout) only the lowest is spoken, so the phone does not reel off a list.
                val now = approach.filter { (t, c) -> c !in fired && hAhead <= t && prev > t - 5 }.map { it.second }
                fired += now
                // A normal 1 Hz gap (under 40 ft) speaks every call crossed, in order ("forty, thirty" at the flare).
                // Calls far behind the aircraft (more than 300 ft past) are dropped silently, not spoken late.
                val speak = if (prev - h <= 40) now else listOfNotNull(now.lastOrNull())
                speak.forEach { c -> val t = approach.first { it.second == c }.first; if (h > t - 300) out += c }
            }
            lastHeight = h
        } else lastHeight = null
        return out
    }

    /** For tests and the settings sample. */
    fun reset() { fired.clear(); rotateAltFt = null; lastHeight = null; airborneSeen = false }
}
