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
