package com.adityaapte.virtualcockpit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.atan2

private const val HPA_TO_INHG = 0.0295299830714
private const val DEG_PER_STEP = 12f

/**
 * QNH setting sheet: a knob you turn with a finger (1 hPa per click), hold-to-repeat buttons,
 * STD (1013) and "set from GPS" for use on the ground before departure.
 */
@Composable
fun QnhSheet(nav: NavData, flight: FlightDataSource, onDismiss: () -> Unit) {
    var message by remember { mutableStateOf<String?>(null) }

    Box(
        Modifier
            .fillMaxSize()
            .background(AvViz.scrim70)
            .pointerInput(Unit) { detectTapGestures { onDismiss() } },
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .background(Av.panel, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .border(1.dp, Av.line, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .pointerInput(Unit) { detectTapGestures { /* swallow: taps inside don't dismiss */ } }
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("ALTIMETER SETTING", color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono)
            Text(
                "QNH ${"%.0f".format(nav.qnhHpa)} hPa",
                color = Av.cyan, fontSize = AvType.displayL, fontFamily = Av.mono, fontWeight = FontWeight.Bold
            )
            Text(
                "${"%.2f".format(nav.qnhHpa * HPA_TO_INHG)} inHg  ·  " + when (nav.qnhSource) {
                    "GPS" -> "auto from GPS"
                    "MANUAL" -> "set by hand"
                    "METAR" -> "from the airport METAR"
                    "FIELD" -> "from the field elevation"
                    else -> "from last session"
                } + (nav.qnhSetAtMs?.let { t ->
                    val min = ((android.os.SystemClock.elapsedRealtime() - t) / 60000).toInt()
                    if (min < 1) ", just now" else ", $min min ago"
                } ?: ""),
                color = Av.dim, fontSize = AvType.lg, fontFamily = Av.mono
            )

            // After landing: the QNH is still the departure's. Automatic ones reset by themselves (arrival METAR, field
            // elevation, GPS); one set by hand waits for this tap.
            if (nav.qnhStale) {
                Text(
                    if (nav.qnhSource == "MANUAL") "Landed: this QNH was set by hand at the departure."
                    else "Landed: this QNH is the departure's. Waiting for the arrival METAR or a steady barometer at the gate.",
                    color = Av.amber, fontSize = AvType.base, fontFamily = Av.mono
                )
                if (nav.qnhSource == "MANUAL") AvButton("RESET FOR ARRIVAL", color = Av.amber) {
                    flight.resetQnhForArrival()
                    message = "QNH will be set from the arrival METAR or the field elevation."
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                HoldButton("−") { flight.adjustQnh(-1.0) }
                QnhKnob(onStep = { flight.adjustQnh(it.toDouble()) })
                HoldButton("+") { flight.adjustQnh(+1.0) }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
            ) {
                AvButton("STD 1013") {
                    flight.setQnh(1013.25)
                    message = null
                }
                AvButton("SET FROM GPS", color = Av.green) {
                    message = if (flight.syncQnhToGps()) {
                        "QNH set so baro altitude matches GPS altitude. Do this on the ground."
                    } else {
                        "Needs a valid GPS fix with altitude, and a barometer."
                    }
                }
                AvButton("DONE", selected = true, onClick = onDismiss)
            }

            message?.let { Text(it, color = Av.amber, fontSize = AvType.base) }
            Text(
                "Turn the knob or hold − / +. Get QNH from ATIS or the nearest METAR.",
                color = Av.dim, fontSize = AvType.base
            )
        }
    }
}

@Composable
private fun QnhKnob(onStep: (Int) -> Unit) {
    val step by rememberUpdatedState(onStep)
    val haptics = LocalHapticFeedback.current
    var knobAngle by remember { mutableStateOf(0f) }

    Canvas(
        Modifier
            .size(150.dp)
            .pointerInput(Unit) {
                var last = 0f
                var accum = 0f
                detectDragGestures(
                    onDragStart = { o -> last = angleOf(o, size); accum = 0f },
                    onDrag = { change, _ ->
                        change.consume()
                        val a = angleOf(change.position, size)
                        var d = a - last
                        if (d > 180f) d -= 360f
                        if (d < -180f) d += 360f
                        last = a
                        knobAngle += d
                        accum += d
                        while (accum >= DEG_PER_STEP) {
                            step(+1); accum -= DEG_PER_STEP
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        while (accum <= -DEG_PER_STEP) {
                            step(-1); accum += DEG_PER_STEP
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                )
            }
    ) {
        val r = size.minDimension / 2f
        val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(AvViz.dialKey, r, c)
        drawCircle(Av.line, r, c, style = Stroke(3f))
        rotate(knobAngle, c) {
            // Grip ridges around the rim, and the index line.
            for (i in 0 until 36) {
                rotate(i * 10f, c) {
                    drawLine(AvViz.dialKeyEdge, Offset(c.x, c.y - r + 4f), Offset(c.x, c.y - r * 0.82f), 4f)
                }
            }
            drawLine(Av.cyan, Offset(c.x, c.y - r * 0.78f), Offset(c.x, c.y - r * 0.35f), 8f)
        }
        drawCircle(Av.raised, r * 0.30f, c)
    }
}

private fun angleOf(p: Offset, size: IntSize): Float =
    Math.toDegrees(atan2((p.y - size.height / 2f).toDouble(), (p.x - size.width / 2f).toDouble())).toFloat()

/** Tap = one step; hold = repeat, getting faster. */
@Composable
fun HoldButton(label: String, modifier: Modifier = Modifier, color: Color = Av.cyan, onStep: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    val scope = rememberCoroutineScope()
    Box(
        modifier
            .defaultMinSize(minWidth = 64.dp, minHeight = 64.dp)
            .background(Av.raised, RoundedCornerShape(32.dp))
            .border(1.dp, Av.line, RoundedCornerShape(32.dp))
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    step()
                    val job: Job = scope.launch {
                        delay(400)
                        var period = 150L
                        while (true) {
                            step()
                            delay(period)
                            period = (period - 10).coerceAtLeast(50)
                        }
                    }
                    tryAwaitRelease()
                    job.cancel()
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = color, fontSize = AvType.displayS, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
    }
}
