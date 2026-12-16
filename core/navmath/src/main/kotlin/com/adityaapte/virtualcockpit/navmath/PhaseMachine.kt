package com.adityaapte.virtualcockpit.navmath

/** Flight phase shown on the Glass Deck pill and used for automatic pane switching. */
enum class Phase(val airborne: Boolean) {
    PREFLIGHT(false), TAXI(false), TAKEOFF(true), CLIMB(true), CRUISE(true), DESCENT(true), APPROACH(true), LANDED(false),
    /** Stopped at the stand after a landing in this session. */
    PARKED(false)
}

/**
 * Flight phase as a state machine with per-transition hold times (hysteresis). It replaces a stateless
 * classifier plus a 10 s debounce, which stuck in LANDED for ~60 s, never returned to TAXI/PREFLIGHT, and
 * flipped CLIMB/CRUISE every minute (Fold test, build 244).
 *
 * Only transitions that make physical sense exist:
 * PREFLIGHT <-> TAXI -> TAKEOFF -> CLIMB <-> CRUISE <-> DESCENT -> APPROACH -> LANDED -> TAXI/PREFLIGHT.
 * A rejected take-off goes back to TAXI, a go-around from APPROACH to CLIMB, and any airborne phase
 * goes to LANDED once slow on the ground.
 *
 * [update] takes any sample rate (times in seconds). [reset] (DEMO start/stop) forgets everything; the
 * first phase after a reset is classified from the current state and reported with prev == null.
 */
class PhaseMachine(
    private val rollKt: Double = 40.0,
    private val slowKt: Double = 30.0,
    private val levelHoldS: Double = 30.0,
) {
    var phase: Phase? = null
        private set
    private val since = HashMap<String, Double>()
    private var refAltFt: Double? = null
    /** LANDED and already slowed below [slowKt]: a new roll above [rollKt] is a take-off, not the rollout. */
    private var slowedSinceLanding = false
    /** A landing happened since the last take-off or reset: a long stop after it is PARKED, not PREFLIGHT. */
    private var landedThisFlight = false

    fun reset() { phase = null; since.clear(); refAltFt = null; slowedSinceLanding = false; landedThisFlight = false }

    private fun held(key: String, cond: Boolean, t: Double, s: Double): Boolean {
        if (!cond) { since.remove(key); return false }
        val t0 = since.getOrPut(key) { t }
        return t - t0 >= s
    }

    /**
     * @param approaching route-based approach (descending within 60 NM of the destination)
     * @param landingRoll [LandingRollTracker] output
     * @return the (prev, next) edge when the phase changes, else null
     */
    fun update(
        t: Double, gsKt: Double?, vsFpm: Double?, altFt: Double?,
        approaching: Boolean = false, landingRoll: Boolean = false,
    ): Pair<Phase?, Phase>? {
        val cur = phase
        if (gsKt == null) {
            // No speed (no fix): keep the phase; with nothing known yet, PREFLIGHT.
            if (cur != null) return null
            return enter(null, Phase.PREFLIGHT, altFt)
        }
        val vs = vsFpm ?: 0.0
        if (cur == null) return enter(null, classify(gsKt, vs, altFt, approaching), altFt)

        // Evaluate every timer of the current state each sample, so none keeps a stale start time.
        val next: Phase? = when (cur) {
            Phase.PREFLIGHT, Phase.TAXI, Phase.PARKED -> {
                val roll = held("roll", gsKt >= rollKt, t, 3.0)
                val move = held("move", gsKt >= 3.0, t, 5.0)
                // A hold-short or runway-crossing stop is TAXI; only a long stop is parked (was 15 s,
                // which turned a hold-short into PREFLIGHT on the Fold).
                val park = held("park", gsKt < 3.0, t, PARK_HOLD_S)
                when {
                    roll -> Phase.TAKEOFF
                    cur != Phase.TAXI && move -> Phase.TAXI
                    cur == Phase.TAXI && park -> if (landedThisFlight) Phase.PARKED else Phase.PREFLIGHT
                    else -> null
                }
            }
            Phase.LANDED -> {
                val ref = refAltFt
                // Airborne again far above the touchdown altitude: DEMO loop jump (or a missed reading).
                val up = held("up", gsKt >= 60.0 && altFt != null && ref != null && altFt > ref + 300.0, t, 2.0)
                val climb = held("climb", vs > 500.0 && gsKt >= 60.0, t, 5.0)
                val slow = held("slow", gsKt < slowKt, t, 15.0)
                if (gsKt < slowKt) slowedSinceLanding = true
                val roll = held("roll", slowedSinceLanding && gsKt >= rollKt, t, 3.0)
                when {
                    up -> classify(gsKt, vs, altFt, approaching).takeIf { it.airborne } ?: Phase.CRUISE
                    roll -> Phase.TAKEOFF
                    climb -> Phase.CLIMB
                    slow -> Phase.TAXI
                    else -> null
                }
            }
            Phase.TAKEOFF -> {
                val ref = refAltFt
                val up = held("up", vs > 300.0 || (altFt != null && ref != null && altFt > ref + 300.0), t, 3.0)
                val reject = held("reject", gsKt < slowKt, t, 5.0)
                when { up -> Phase.CLIMB; reject -> Phase.TAXI; else -> null }
            }
            Phase.CLIMB, Phase.CRUISE, Phase.DESCENT, Phase.APPROACH -> {
                val ground = held("ground", gsKt < rollKt, t, 3.0)
                val apprCond = approaching || (vs < -300.0 && gsKt <= 220.0 && (altFt ?: Double.MAX_VALUE) < 4000.0)
                val appr = held("appr", apprCond, t, 10.0)
                val ga = held("ga", vs > 1000.0, t, 10.0)
                val climbing = held("climbing", vs > 500.0, t, levelHoldS)
                val descending = held("descending", vs < -500.0, t, levelHoldS)
                val levelFromClimb = held("lvlc", vs < 200.0, t, levelHoldS)
                val levelFromDescent = held("lvld", vs > -200.0, t, levelHoldS)
                when {
                    landingRoll || ground -> Phase.LANDED
                    cur == Phase.APPROACH -> if (ga) Phase.CLIMB else null
                    appr -> Phase.APPROACH
                    cur == Phase.CLIMB && levelFromClimb -> if (descending) Phase.DESCENT else Phase.CRUISE
                    cur == Phase.CRUISE && climbing -> Phase.CLIMB
                    cur == Phase.CRUISE && descending -> Phase.DESCENT
                    cur == Phase.DESCENT && levelFromDescent -> if (climbing) Phase.CLIMB else Phase.CRUISE
                    else -> null
                }
            }
        }
        return next?.takeIf { it != cur }?.let { enter(cur, it, altFt) }
    }

    private fun enter(prev: Phase?, next: Phase, altFt: Double?): Pair<Phase?, Phase> {
        phase = next
        since.clear()
        if (next == Phase.TAKEOFF || next == Phase.LANDED) refAltFt = altFt
        if (next == Phase.LANDED) landedThisFlight = true
        if (next == Phase.TAKEOFF) landedThisFlight = false
        slowedSinceLanding = false
        return prev to next
    }

    companion object {
        /** Seconds stopped before TAXI becomes PREFLIGHT/PARKED. */
        const val PARK_HOLD_S = 60.0
    }

    /** Best guess with no history (start-up, after a reset). */
    private fun classify(gs: Double, vs: Double, alt: Double?, approaching: Boolean): Phase = when {
        gs < 3.0 -> Phase.PREFLIGHT
        gs < rollKt -> Phase.TAXI
        approaching || (vs < -300.0 && gs <= 220.0 && (alt ?: Double.MAX_VALUE) < 4000.0) -> Phase.APPROACH
        vs > 500.0 -> Phase.CLIMB
        vs < -500.0 -> Phase.DESCENT
        else -> Phase.CRUISE
    }
}
