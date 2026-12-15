package com.adityaapte.virtualcockpit.navmath

/**
 * True while the aircraft is on its take-off roll: fast on the ground before the first climb.
 * Phase labels used GS alone, so a roll above 60 kt read CRUISE (build 227, ground demo).
 * - Below [slowKt] (taxi, parked, landed) the state resets.
 * - From [rollKt] the roll starts; a climb above [climbFpm] or [maxRollS] seconds ends it.
 * - Only after the aircraft was seen slow in this run: an app (or DEMO) started at speed is never on a roll
 *   (build 231 showed TAKEOFF at 250 kt, 9,840 ft). Above [highFt] it is never a roll either.
 */
class TakeoffRollTracker(
    private val slowKt: Double = 30.0,
    private val rollKt: Double = 40.0,
    private val climbFpm: Double = 500.0,
    private val maxRollS: Double = 120.0,
    private val highFt: Double = 15_000.0,
) {
    private var climbed = false
    private var seenSlow = false
    private var fastSinceS: Double? = null

    fun reset() { climbed = false; seenSlow = false; fastSinceS = null }

    fun update(tS: Double, gsKt: Double?, vsFpm: Double?, altFt: Double?): Boolean {
        if (gsKt == null) return false
        if (gsKt < slowKt) { climbed = false; fastSinceS = null; seenSlow = true; return false }
        if (!seenSlow) return false
        if (gsKt < rollKt) return false
        val since = fastSinceS ?: tS.also { fastSinceS = it }
        // Descending is never a roll either (an approach read TAKEOFF at 1,700 ft, Fold test build 232).
        if ((vsFpm ?: 0.0) > climbFpm || (vsFpm ?: 0.0) < -300.0 || (altFt ?: 0.0) > highFt) climbed = true
        return !climbed && tS - since <= maxRollS
    }
}

/**
 * True on the landing roll: after a descent (VS below -300 fpm under [lowFt]), level (VS above -150) and
 * decelerating hard (more than [decelKtS] kt/s over the last ~3 s) between [slowKt] and [maxKt].
 * A level-off on the approach keeps its speed, so it is not a landing. Before this the phase read CRUISE
 * just after touchdown (Fold test, build 236). Resets on a climb or once slow.
 */
class LandingRollTracker(
    private val lowFt: Double = 4000.0,
    private val slowKt: Double = 30.0,
    private val maxKt: Double = 200.0,
    private val decelKtS: Double = 2.5,
    /** A roll ends when the altitude rises this far above the touchdown altitude (DEMO loop jump, go-around). */
    private val riseFt: Double = 300.0,
) {
    private var descended = false
    private var rolling = false
    private var rollAltFt: Double? = null
    private val hist = ArrayDeque<Pair<Double, Double>>()

    fun reset() { descended = false; rolling = false; rollAltFt = null; hist.clear() }

    fun update(tS: Double, gsKt: Double?, vsFpm: Double?, altFt: Double?): Boolean {
        if (gsKt == null) return rolling
        hist.addLast(tS to gsKt)
        while (hist.size > 2 && tS - hist.first().first > 3.0) hist.removeFirst()
        val vs = vsFpm ?: 0.0
        if (gsKt < slowKt) { reset(); return false }
        if (vs > 500.0) { descended = false; rolling = false; rollAltFt = null; return false }
        // The DEMO loop jumps from the rollout back to 2,000 ft and LANDED lingered ~20 s (Fold test build 240):
        // a climb away from the touchdown altitude, or speed above the roll limit, ends the roll at once.
        val ra = rollAltFt
        if (rolling && ((altFt != null && ra != null && altFt > ra + riseFt) || gsKt > maxKt)) {
            descended = false; rolling = false; rollAltFt = null; return false
        }
        if (vs < -300.0 && (altFt ?: Double.MAX_VALUE) < lowFt) descended = true
        if (!rolling && descended && vs > -150.0 && gsKt <= maxKt) {
            val (t0, g0) = hist.first()
            if (tS - t0 >= 2.5 && (g0 - gsKt) / (tS - t0) > decelKtS) { rolling = true; rollAltFt = altFt }
        }
        return rolling
    }
}
