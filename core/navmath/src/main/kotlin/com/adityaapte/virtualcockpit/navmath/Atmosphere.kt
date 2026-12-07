package com.adityaapte.virtualcockpit.navmath

import kotlin.math.pow

const val STD_PRESSURE_HPA = 1013.25
private const val ISA_EXP = 0.190263   // R*L / (g*M)
private const val ISA_K = 44330.77     // T0 / L, metres

/** Altitude (m) indicated by a barometric altimeter set to [qnhHpa], for static pressure [pressureHpa]. */
fun baroAltitudeM(pressureHpa: Double, qnhHpa: Double): Double =
    ISA_K * (1.0 - (pressureHpa / qnhHpa).pow(ISA_EXP))

/** The QNH that makes the altimeter read [altitudeM] at static pressure [pressureHpa]. */
fun qnhFor(pressureHpa: Double, altitudeM: Double): Double {
    val term = (1.0 - altitudeM / ISA_K).coerceIn(0.05, 2.0)
    return pressureHpa / term.pow(1.0 / ISA_EXP)
}
