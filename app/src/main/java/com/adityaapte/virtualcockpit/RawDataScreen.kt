package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.flightdata.*
import com.adityaapte.virtualcockpit.navmath.AltitudeMode
import com.adityaapte.virtualcockpit.navmath.HeadingMode
import com.adityaapte.virtualcockpit.navmath.M_TO_FT
import androidx.compose.material3.Text
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.sqrt



@Composable
fun RawDataScreen(
    nav: NavData,
    flight: FlightDataSource,
    modifier: Modifier = Modifier
) {
    val scroll = rememberScrollState()
    var selectedSat by remember { mutableStateOf<GnssSat?>(null) }

    Column(
        modifier = modifier
            .background(AvViz.rawBg)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Readings only: every control (mount, altitude source, QNH, heading, demo, calibrate)
        // lives in Settings and on the Fly softkeys.
        SectionTitle("MOUNT")
        ValueRow("Mode / active", "${nav.mountMode.name} / ${nav.mountStyle.name}")

        SectionTitle("ALTITUDE")
        ValueRow("Displayed", nav.indicatedAltitudeFt?.let { "${it.roundToInt()} ft (${nav.altitudeSource})" } ?: "— (no source)")
        ValueRow("QNH", "${"%.0f".format(nav.qnhHpa)} hPa")
        ValueRow("QNH source", nav.qnhSource + (nav.qnhSetAtMs?.let { " · ${(android.os.SystemClock.elapsedRealtime() - it) / 60000} min ago" } ?: ""))
        ValueRow("Baro Alt", nav.baroAltitudeM?.let { "${(it * M_TO_FT).roundToInt()} ft" } ?: "—")
        ValueRow("GPS Alt (MSL)", nav.mslAltitudeM?.let { "${(it * M_TO_FT).roundToInt()} ft" } ?: "—")
        // A network (Wi-Fi/cell) position has a meaningless height: show where the value came from.
        ValueRow("GPS Alt (ellipsoid)", nav.gpsAltitudeM?.let { "${(it * M_TO_FT).roundToInt()} ft" + if (nav.provider != "gps") " (network, not GPS)" else "" } ?: "—")
        ValueRow("Vertical accuracy", nav.verticalAccuracyM?.let { "±${it.roundToInt()} m" } ?: "—")
        ValueRow("VSI", nav.vsiFpm?.let { "${it.roundToInt()} ft/min" } ?: "—")
        ValueRow("Pressure", nav.pressureHpa?.let { "${"%.2f".format(it)} hPa" } ?: "—")

        SectionTitle("HEADING")
        ValueRow("Displayed", nav.displayHeadingMagDeg?.let { "${it.roundToInt()}° M (${nav.headingSource})" } ?: "—")
        ValueRow("Compass", nav.magHeadingDeg?.let { "${it.roundToInt()}° M" } ?: "—")
        ValueRow("GPS Track", nav.validTrackDeg?.let { "${it.roundToInt()}° T" } ?: "—")
        ValueRow("Magnetic variation", nav.declinationDeg?.let { "${"%.1f".format(kotlin.math.abs(it))}° ${if (it >= 0) "E" else "W"}" } ?: "—")

        SectionTitle("GPS / NAV")
        ValueRow("Fix", if (nav.gpsValid) "VALID (${nav.provider ?: "?"})" else "NO FIX")
        // The chipset can keep flagging satellites as "used" after the fix has gone stale.
        // Without a valid fix nothing is used, so show what is being tracked instead.
        val tracked = nav.satellites.count { it.cn0DbHz > 0f }
        if (nav.gpsValid) {
            ValueRow("Satellites (used / in view)", "${nav.satsUsed ?: "—"} / ${nav.satsInView ?: "—"}")
        } else {
            ValueRow("Satellites (used / tracking)", "0 / $tracked")
        }
        ValueRow("GNSS fix rate", nav.gpsRateHz?.let { "%.1f Hz".format(it) } ?: "—")
        ValueRow("Fix age", nav.fixTimeMs?.let {
            val s = (android.os.SystemClock.elapsedRealtime() - it) / 1000
            if (s < 60) "$s s" else "${s / 60} min"
        } ?: "—")
        ValueRow("Horizontal accuracy", nav.accuracyM?.let { "±${it.roundToInt()} m" } ?: "—")
        SectionTitle("SATELLITES")
        SatelliteSkyPlot(
            sats = if (nav.gpsValid) nav.satellites else nav.satellites.map { it.copy(usedInFix = false) },
            onSelect = { selectedSat = it },
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
        )

        val s = selectedSat
        if (s == null) {
            ValueRow("Tap a satellite", "to see details")
        } else {
            ValueRow("SVID", s.svid.toString())
            ValueRow("Az / El", "${fmt(s.azimuthDeg.toDouble())}° / ${fmt(s.elevationDeg.toDouble())}°")
            ValueRow("CN0", "${fmt(s.cn0DbHz.toDouble())} dB-Hz")
            ValueRow("Used In Fix", if (s.usedInFix) "YES" else "NO")
            ValueRow("Constellation", s.constellation.toString())
        }
        ValueRow("Lat", nav.lat?.let { "%.6f".format(it) } ?: "—")
        ValueRow("Lon", nav.lon?.let { "%.6f".format(it) } ?: "—")
        SectionTitle("Telemetry")
        ValueRow("Ground speed", nav.groundSpeedKt?.let { "${it.roundToInt()} kt" } ?: "—")
        ValueRow("Track", nav.validTrackDeg?.let { "${fmt(it)}° T" } ?: "—")

        SectionTitle("ATTITUDE")
        ValueRow("Source (mode)", "${nav.attitudeSource} (${nav.attitudeMode})")
        ValueRow("GPS bank / pitch", "${nav.gpsBankDeg?.let { "%.1f°".format(it) } ?: "—"} / ${nav.gpsPitchDeg?.let { "%.1f°".format(it) } ?: "—"}")
        ValueRow("Sensor roll / pitch", "${nav.sensorRollDeg?.let { "%.1f°".format(it) } ?: "—"} / ${nav.sensorPitchDeg?.let { "%.1f°".format(it) } ?: "—"}")
        ValueRow("Turn rate GPS / gyro", "${nav.gpsTurnRateDps?.let { "%.2f".format(it) } ?: "—"} / ${nav.gyroTurnRateDps?.let { "%.2f".format(it) } ?: "—"} °/s")
        ValueRow("Pitch", nav.pitchDeg?.let { "${fmt(it)}°" } ?: "—")
        ValueRow("Roll", nav.rollDeg?.let { "${fmt(it)}°" } ?: "—")
        ValueRow("Turn Rate", nav.turnRateDps?.let { "${fmt(it)} °/s" } ?: "—")
    }
}

private fun fmt(v: Double): String = "%.3f".format(v)

@Composable
private fun SectionTitle(text: String) {
    // Same section style as Settings / NERDS: green caps label over a hairline.
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        androidx.compose.material3.Text(text = text.uppercase(), color = Av.green, style = AvType.section)
        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(1.dp).background(Av.lineSubtle))
    }
}

@Composable
private fun ValueRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        androidx.compose.material3.Text(label, color = Av.dim, style = AvType.body, modifier = Modifier.weight(1f, fill = false).padding(end = 12.dp))
        // Tabular numerals: live values do not jitter as they tick.
        androidx.compose.material3.Text(value, color = Av.text, style = AvType.telemetrySmall.copy(fontSize = AvType.lg))
    }
}

@Composable
private fun Chip(label: String, onClick: () -> Unit) = AvChip(label, onClick = onClick)

@Composable
private fun SelectChip(label: String, selected: Boolean, onClick: () -> Unit) = AvChip(label, selected = selected, color = Av.green, onClick = onClick)

@Composable
private fun SatelliteSkyPlot(
    sats: List<GnssSat>,
    onSelect: (GnssSat?) -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = AvViz.rawSkyBg
    val ring = AvViz.rawRing
    val textColor = Av.text.copy(alpha = 0.86f).toArgb()

    Canvas(modifier = modifier
        .background(bg)
        .pointerInput(sats) {
            detectTapGestures { tap ->
                val cx = size.width / 2f
                val cy = size.height / 2f
                val r = min(size.width.toFloat(), size.height.toFloat()) * 0.42f

                val hitRadius = 22f // dot (16) + tolerance
                var best: GnssSat? = null
                var bestD2 = Float.MAX_VALUE

                for (s in sats) {
                    val elev = s.elevationDeg.coerceIn(0f, 90f)
                    val satR = ((90f - elev) / 90f) * r
                    val ang = Math.toRadians((s.azimuthDeg - 90f).toDouble())
                    val x = cx + (cos(ang) * satR).toFloat()
                    val y = cy + (sin(ang) * satR).toFloat()

                    val dx = tap.x - x
                    val dy = tap.y - y
                    val d2 = dx * dx + dy * dy
                    if (d2 <= hitRadius * hitRadius && d2 < bestD2) {
                        bestD2 = d2
                        best = s
                    }
                }
                onSelect(best) // null clears selection
            }
        }
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = min(size.width, size.height) * 0.42f

        // Rings (outer + inner)
        drawCircle(color = ring, radius = r, center = Offset(cx, cy), style = Stroke(width = 2f))
        drawCircle(color = ring, radius = r * 0.66f, center = Offset(cx, cy), style = Stroke(width = 1.5f))
        drawCircle(color = ring, radius = r * 0.33f, center = Offset(cx, cy), style = Stroke(width = 1.2f))

        // Cross lines
        drawLine(ring, Offset(cx - r, cy), Offset(cx + r, cy), strokeWidth = 1.2f)
        drawLine(ring, Offset(cx, cy - r), Offset(cx, cy + r), strokeWidth = 1.2f)

        // Cardinal labels
        drawContext.canvas.nativeCanvas.apply {
            val p = android.graphics.Paint().apply {
                isAntiAlias = true
                color = textColor
                textSize = AvType.base.toPx()
                textAlign = android.graphics.Paint.Align.CENTER
            }
            drawText("N", cx, cy - r - 10f, p)
            drawText("S", cx, cy + r + 20f, p)
            drawText("W", cx - r - 14f, cy + 4f, p)
            drawText("E", cx + r + 14f, cy + 4f, p)
        }

        // Satellites
        sats.forEach { s ->
            val elev = s.elevationDeg.coerceIn(0f, 90f)
            val az = s.azimuthDeg

            // radius: 90° elev => center, 0° elev => outer ring
            val satR = ((90f - elev) / 90f) * r

            // azimuth: 0° = North (top). Canvas angle 0° = East, so shift by -90
            val ang = Math.toRadians((az - 90f).toDouble())
            val x = cx + (cos(ang) * satR).toFloat()
            val y = cy + (sin(ang) * satR).toFloat()

            val c = when {
                s.usedInFix -> AvViz.rawGreen
                s.cn0DbHz >= 30f -> AvViz.rawYellow
                s.cn0DbHz >= 20f -> AvViz.rawOrange
                else -> AvViz.rawRed
            }

            // circle dot
            drawCircle(
                color = c,
                radius = 16f,
                center = Offset(x, y)
            )

            // label (SVID)
            drawContext.canvas.nativeCanvas.apply {
                val p = android.graphics.Paint().apply {
                    isAntiAlias = true
                    color = Av.onAccent.toArgb()
                    textSize = AvType.base.toPx()
                    textAlign = android.graphics.Paint.Align.CENTER
                }
                drawText(s.svid.toString(), x, y + 5f, p)
            }

            // tiny outline for clarity
            drawCircle(
                color = Av.bg.copy(alpha = 0.35f),
                radius = 16f,
                center = Offset(x, y),
                style = Stroke(width = 2f, cap = StrokeCap.Round)
            )
        }
    }
}

