package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val KT = 0.514444

class GpsAttitudeTest {

    @Test fun coordinatedBankAirlinerExample() {
        // 250 kt, 1.5 deg/s -> about 19 deg of bank.
        val b = coordinatedBankDeg(250 * KT, 1.5)
        assertTrue(abs(b - 19.1) < 0.5, "bank was $b")
        assertTrue(coordinatedBankDeg(250 * KT, -1.5) < 0, "left turn gives left bank")
    }

    @Test fun rateOneTurnAt120ktIsAbout18deg() {
        // Standard rate (3 deg/s) at 120 kt: rule of thumb bank ~ TAS/10 + 7 = 19.
        val b = coordinatedBankDeg(120 * KT, 3.0)
        assertTrue(b in 16.0..21.0, "bank was $b")
    }

    @Test fun flightPathAngleClimb() {
        // 1500 fpm at 250 kt -> ~3.4 deg.
        val g = flightPathAngleDeg(1500 * 0.00508, 250 * KT)
        assertTrue(abs(g - 3.4) < 0.1, "gamma was $g")
    }

    @Test fun trackRateAcrossNorth() {
        val est = TrackRateEstimator()
        var r: Double? = null
        // 2 deg/s right turn crossing 360 -> 0 at 1 Hz.
        for (i in 0..6) r = est.update(wrap360(354.0 + 2.0 * i), i.toDouble())
        assertNotNull(r)
        assertTrue(abs(r - 2.0) < 1e-6, "rate was $r")
    }

    @Test fun trackRateNeedsHistoryAndResetsOnGap() {
        val est = TrackRateEstimator()
        assertNull(est.update(90.0, 0.0))
        assertNotNull(est.update(91.0, 1.0))
        assertNull(est.update(95.0, 10.0), "a long gap restarts the estimate")
    }

    @Test fun steadyTurnGivesSteadyBankFromGpsOnly() {
        val e = GpsAttitudeEstimator()
        val gs = 280 * KT
        for (i in 0..10) e.onFix(i.toDouble(), gs, wrap360(100.0 + 1.5 * i), 0.0)
        val bank = e.bankDeg(10.0)
        assertNotNull(bank)
        assertTrue(abs(bank - coordinatedBankDeg(gs, 1.5)) < 0.1, "bank was $bank")
        val pitch = e.pitchDeg(10.0)
        assertNotNull(pitch)
        assertTrue(abs(pitch - 2.5) < 0.1, "level flight pitch = body angle, was $pitch")
    }

    @Test fun gyroFillsInBetweenFixesAndHandJitterIsRejected() {
        val e = GpsAttitudeEstimator(useGyro = true) // BLEND
        val gs = 250 * KT
        val rnd = Random(7)
        var t = 0.0
        // 20 s of a 1.5 deg/s turn: GPS at 1 Hz, gyro at 50 Hz with small noise and a 0.3 deg/s bias.
        while (t <= 20.0) {
            if (abs(t - Math.round(t)) < 1e-9) e.onFix(t, gs, wrap360(40.0 + 1.5 * t), 0.0)
            e.onGyro(t, 1.5 + 0.3 + rnd.nextDouble(-0.2, 0.2))
            t += 0.02
        }
        val r = e.turnRateDps
        assertNotNull(r)
        assertTrue(abs(r - 1.5) < 0.3, "turn rate was $r (gyro bias should be learned)")
        assertTrue(e.gyroInUse)

        // The hand twists the phone: gyro shows 25 deg/s for half a second. Bank must not follow.
        val before = e.bankDeg(t)!!
        repeat(25) { e.onGyro(t, 25.0); t += 0.02 }
        val during = e.bankDeg(t)!!
        assertTrue(abs(during - before) < 3.0, "hand motion moved bank from $before to $during")
    }

    @Test fun climbPitchIsFlightPathPlusBodyAngle() {
        val e = GpsAttitudeEstimator(bodyAngleDeg = 2.5)
        val gs = 200 * KT
        val vs = 2500 * 0.00508
        for (i in 0..15) e.onFix(i.toDouble(), gs, 270.0, vs)
        val p = e.pitchDeg(15.0)!!
        val expected = flightPathAngleDeg(vs, gs) + 2.5
        assertTrue(abs(p - expected) < 0.2, "pitch was $p, expected $expected")
    }

    @Test fun staleWithoutFixes() {
        val e = GpsAttitudeEstimator()
        for (i in 0..5) e.onFix(i.toDouble(), 100.0, 90.0, 0.0)
        assertNotNull(e.bankDeg(5.5))
        assertNull(e.bankDeg(10.0))
    }

    @Test fun rollInIsFollowedWithinAboutTwoSeconds() {
        // Turn rate ramps 0 -> 2 deg/s over 3 s starting at t=10 (roll-in). With the gyro, the
        // estimate should reach 80 % of the final bank within ~1 s of the roll-in finishing.
        val e = GpsAttitudeEstimator(useGyro = true) // BLEND
        val gs = 250 * KT
        var t = 0.0
        var track = 0.0
        fun rate(t: Double) = when {
            t < 10.0 -> 0.0
            t < 13.0 -> 2.0 * (t - 10.0) / 3.0
            else -> 2.0
        }
        var reachedAt: Double? = null
        val target = coordinatedBankDeg(gs, 2.0) * 0.8
        while (t <= 25.0) {
            track += rate(t) * 0.02
            if (abs(t * 50 - Math.round(t * 50)) < 1e-6 && Math.round(t * 50) % 50 == 0L) {
                e.onFix(t, gs, wrap360(track), 0.0)
            }
            e.onGyro(t, rate(t) + 0.05 * sin(t * 30))
            if (reachedAt == null && (e.bankDeg(t) ?: 0.0) >= target) reachedAt = t
            t += 0.02
        }
        assertNotNull(reachedAt)
        assertTrue(reachedAt <= 14.5, "80 % bank reached at $reachedAt s")
        assertEquals(coordinatedBankDeg(gs, 2.0), e.bankDeg(t - 0.02)!!, 1.0)
    }

    @Test fun noGpsAttitudeWhenSlow() {
        val e = GpsAttitudeEstimator()
        // Walking: 1.4 m/s with a wandering track and noisy climb.
        for (i in 0..20) e.onFix(i.toDouble(), 1.4, wrap360(90.0 + 40.0 * kotlin.math.sin(i.toDouble())), if (i % 2 == 0) 1.0 else -1.0)
        assertEquals(null, e.pitchDeg(20.0)); assertEquals(null, e.bankDeg(20.0))
        // Taxi at 20 kt: still blank. Take-off roll past 30 kt: available. Slowing to 27 kt: kept (hysteresis).
        for (i in 21..25) e.onFix(i.toDouble(), 20.0 / MPS_TO_KT, 90.0, 0.0)
        assertEquals(null, e.pitchDeg(25.0))
        for (i in 26..30) e.onFix(i.toDouble(), 60.0 / MPS_TO_KT, 90.0, 0.0)
        assertTrue(e.pitchDeg(30.0) != null)
        e.onFix(31.0, 27.0 / MPS_TO_KT, 90.0, 0.0)
        assertTrue(e.pitchDeg(31.0) != null)
        e.onFix(32.0, 20.0 / MPS_TO_KT, 90.0, 0.0)
        assertEquals(null, e.pitchDeg(32.0))
    }

    @Test fun phoneMotionInSteadyCruiseGivesNoFalseBank() {
        // 15 Dec flight: steady cruise at 450 kt, phone moving in the hand (yaw wobble up to ~2.5 deg/s,
        // within the old 3 deg/s agreement window). The old code showed 35-53 deg of bank.
        val e = GpsAttitudeEstimator(useGyro = true) // BLEND
        val gs = 450 * KT
        val rnd = Random(3)
        var t = 0.0
        var worst = 0.0
        while (t <= 60.0) {
            if (abs(t - Math.round(t)) < 1e-9) e.onFix(t, gs, wrap360(300.0 + rnd.nextDouble(-0.1, 0.1)), 0.0)
            val hand = 2.5 * sin(t * 1.3) + rnd.nextDouble(-0.3, 0.3)
            e.onGyro(t, hand)
            if (t > 5.0) e.bankDeg(t)?.let { worst = maxOf(worst, abs(it)) }
            t += 0.02
        }
        assertTrue(worst < 8.0, "false bank in steady cruise reached $worst deg")
    }

    @Test fun phoneMotionIsIgnoredByDefault() {
        // GPS (default): the gyro never touches the turn rate, so the phone moving gives no bank at all.
        val e = GpsAttitudeEstimator()
        val gs = 450 * KT
        var t = 0.0
        var worst = 0.0
        while (t <= 30.0) {
            if (abs(t - Math.round(t)) < 1e-9) e.onFix(t, gs, 300.0, 0.0)
            e.onGyro(t, 3.0 * sin(t * 2.0))
            if (t > 4.0) e.bankDeg(t)?.let { worst = maxOf(worst, abs(it)) }
            t += 0.02
        }
        assertTrue(worst < 0.01, "bank from phone motion: $worst deg")
        assertFalse(e.gyroInUse)
    }

    @Test fun bankIsLimitedTo35Degrees() {
        // A GPS track swinging 6 deg/s at 270 kt is 41 deg of coordinated bank: shown as 35.
        val e = GpsAttitudeEstimator()
        val gs = 270 * KT
        for (i in 0..6) e.onFix(i.toDouble(), gs, wrap360(340.0 + 6.0 * i), 0.0)
        assertEquals(35.0, e.bankDeg(6.0)!!, 1e-9)
    }

    @Test fun poorBearingAccuracyFixesAreSkipped() {
        val e = GpsAttitudeEstimator()
        val gs = 250 * KT
        for (i in 0..5) e.onFix(i.toDouble(), gs, 90.0, 0.0)
        // A wild track with a poor bearing accuracy must not make a turn.
        e.onFix(6.0, gs, 130.0, 0.0, trackOk = false)
        assertEquals(0.0, e.bankDeg(6.0)!!, 1e-6)
    }
}
