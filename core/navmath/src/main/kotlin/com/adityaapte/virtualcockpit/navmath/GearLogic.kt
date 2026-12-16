package com.adityaapte.virtualcockpit.navmath

/**
 * Landing gear for the 3D aircraft, by flight state (Aditya 16 Dec: not down all the time), as crews fly it:
 * up about 3 s after lift-off once climbing above 50 ft, down again below 2,000 ft on the approach or when slow
 * (below 180 kt) and descending; always down on the ground. The gear takes [travelS] (8 s) to move.
 *
 * [update] returns the gear position, 0 = up and stowed, 1 = down and locked.
 */
class GearLogic(private val travelS: Double = 8.0) {
    var down = true; private set
    var position = 1.0; private set
    private var liftoffT: Double? = null
    private var lastT: Double? = null

    fun reset() { down = true; position = 1.0; liftoffT = null; lastT = null }

    fun update(t: Double, onGround: Boolean, aglFt: Double, vsFpm: Double, gsKt: Double, approach: Boolean = false): Double {
        val first = lastT == null
        val dt = lastT?.let { (t - it).coerceIn(0.0, 1.0) } ?: 0.0
        lastT = t
        // First look already in flight well above the ground (view opened in cruise, a demo starting airborne): up.
        if (first && !onGround && aglFt > 1000.0) { down = false; position = 0.0; liftoffT = t - 10.0 }
        if (onGround) {
            liftoffT = null; down = true; position = 1.0
            return position
        }
        val lift = liftoffT ?: t.also { liftoffT = it }
        if (down) {
            // Positive climb: gear up.
            if (t - lift >= 3.0 && aglFt > 50.0 && vsFpm > 100.0 && !approach) down = false
        } else {
            if (aglFt < 2000.0 && (approach || (vsFpm < -200.0 && gsKt < 180.0))) down = true
            // Never wheels-up close to the ground, whatever the other inputs say.
            if (aglFt < 500.0 && vsFpm < -200.0) down = true
        }
        val target = if (down) 1.0 else 0.0
        val step = dt / travelS
        position = if (position < target) minOf(target, position + step) else maxOf(target, position - step)
        return position
    }
}
