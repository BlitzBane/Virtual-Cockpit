package com.adityaapte.virtualcockpit

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.Ad2Data
import com.adityaapte.virtualcockpit.navmath.ApproachBuilder
import com.adityaapte.virtualcockpit.navmath.GeoPoint
import com.adityaapte.virtualcockpit.navmath.IlsApproach
import com.adityaapte.virtualcockpit.navmath.LocalProjection
import com.adityaapte.virtualcockpit.navmath.alongCrossM
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.niceStep
import com.adityaapte.virtualcockpit.navmath.runwayStrips
import com.adityaapte.virtualcockpit.navmath.wrap360
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Generated ILS picture for one runway, from AD 2 facts only. Layout follows an approach chart
 * (briefing strip, plan view, profile view, DME/altitude table) but it is clearly marked as
 * generated: minima, the missed approach procedure and procedure altitudes are not in AD 2 text
 * and are never invented.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApproachChart(ad: Ad2Data, runway: String, nav: NavData?, modifier: Modifier = Modifier, amendment: String? = null, startNight: Boolean = true) {
    val year = remember { Calendar.getInstance().let { it.get(Calendar.YEAR) + it.get(Calendar.DAY_OF_YEAR) / 366.0 } }
    val appr = remember(ad, runway) { ApproachBuilder.build(ad, runway, year) }
    var night by remember { mutableStateOf(startNight) }
    val pal = if (night) DiagramPalette.NIGHT else DiagramPalette.DAY
    if (appr == null) {
        Text("RWY $runway: not enough AD 2 data for an ILS picture (threshold or localizer missing).", color = Av.amber, fontSize = 13.sp, modifier = modifier.padding(14.dp))
        return
    }
    val ink = pal.text
    val freq = { svc: String -> ad.frequencies.firstOrNull { it.service == svc }?.let { "%.3f".format(it.mhz).trimEnd('0').let { s -> if (s.endsWith('.')) s + "0" else s } } }

    Column(modifier.fillMaxSize().background(pal.bg).verticalScroll(rememberScrollState())) {
        // Title block.
        Row(Modifier.fillMaxWidth().background(Av.panel).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("ILS RWY ${appr.runway}", color = Av.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = Av.mono)
                Text("${ad.icao}${appr.category?.let { " · LOC $it" } ?: ""}", color = Av.dim, fontSize = 12.sp, fontFamily = Av.mono)
            }
            AvButton(if (night) "NIGHT" else "DAY", selected = night) { night = !night }
        }
        Text(
            "GENERATED FROM AIP DATA · NOT OFFICIAL · NOT FOR NAVIGATION",
            color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth().background(Av.amber).padding(horizontal = 8.dp, vertical = 3.dp),
        )
        // Briefing strip.
        FlowRow(Modifier.fillMaxWidth().padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BriefBox("LOC", "${appr.ident ?: "—"}\n${appr.locFreqMhz?.let { "%.2f".format(it) } ?: "—"}", pal, Av.green)
            BriefBox("FINAL CRS", appr.finalMagDeg?.let { "%03d°M".format(wrap360(it).roundToInt().let { v -> if (v == 0) 360 else v }) } ?: "—", pal, Av.magenta,
                sub = "%.1f°T".format(appr.finalTrueDeg))
            BriefBox("GS", "%.2f°".format(appr.glideAngleDeg) + if (appr.glideAngleStated) "" else "*", pal, Av.green,
                sub = "TCH ${appr.rdhFt.roundToInt()} ft" + if (appr.rdhFromGpPosition) "" else "*")
            BriefBox("THR ELEV", "${appr.thrElevFt.roundToInt()} ft", pal, Av.text)
            appr.dmeChannel?.let { BriefBox("DME", "CH $it", pal, Av.green, sub = appr.dmeAtThrNm?.let { d -> "%.1f at THR".format(d) }) }
            freq("TWR")?.let { BriefBox("TWR", it, pal, Av.cyan) }
            freq("APP")?.let { BriefBox("APP", it, pal, Av.cyan) }
            freq("ATIS")?.let { BriefBox("ATIS", it, pal, Av.cyan) }
            freq("SMC")?.let { BriefBox("GND", it, pal, Av.cyan) }
        }
        if (!appr.glideAngleStated || !appr.rdhFromGpPosition) Text(
            "* Assumed, not in the AIP: " +
                listOfNotNull(
                    if (!appr.glideAngleStated) "3.00° glide angle" else null,
                    if (!appr.rdhFromGpPosition) "50 ft TCH" else null,
                ).joinToString(", "),
            color = Av.amber, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp),
        )
        // Operational restrictions published in AD 2.19 for this ILS.
        val (locAid, gpAid, dmeAid) = ad.ils(runway)!!
        val restrictions = listOfNotNull(locAid.let { "LOC" to it.remarks }, gpAid?.let { "GP" to it.remarks }, dmeAid?.let { "DME" to it.remarks })
            .flatMap { (k, rs) -> rs.map { "$k: $it" } }
        if (restrictions.isNotEmpty()) Column(
            Modifier.fillMaxWidth().padding(6.dp).border(1.5.dp, Av.amber).background(Color(0x22FFB52E)).padding(8.dp)
        ) {
            Text("AIP RESTRICTIONS (AD 2.19)", color = Av.amber, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = Av.mono)
            restrictions.forEach { Text("• $it", color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        }

        // Plan view.
        Box(Modifier.fillMaxWidth().height(if (isCompact()) 280.dp else 330.dp).padding(horizontal = 6.dp).border(1.dp, pal.dim.copy(alpha = 0.5f))) {
            Canvas(Modifier.fillMaxSize().clipToBounds()) { drawPlanView(ad, appr, nav, pal) }
        }
        Spacer6()
        // Profile view.
        Box(Modifier.fillMaxWidth().height(if (isCompact()) 180.dp else 210.dp).padding(horizontal = 6.dp).border(1.dp, pal.dim.copy(alpha = 0.5f))) {
            Canvas(Modifier.fillMaxSize().clipToBounds()) { drawProfile(appr, nav, pal) }
        }
        Spacer6()
        // DME / altitude table.
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp).border(1.dp, pal.dim.copy(alpha = 0.5f)).padding(6.dp)) {
            Text("GLIDE PATH ${"%.2f".format(appr.glideAngleDeg)}° · altitude (ft MSL) by distance", color = ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            val pts = appr.profile.filter { it.distThrNm >= 1.0 }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Column {
                    TableCell("THR NM", pal, head = true); TableCell(if (appr.dmeAtThrNm != null) "DME ${appr.ident ?: ""}" else "DME", pal, head = true); TableCell("ALT", pal, head = true)
                }
                pts.forEach { p ->
                    Column {
                        TableCell("%.0f".format(p.distThrNm), pal)
                        TableCell(p.dmeNm?.let { "%.1f".format(it) } ?: "—", pal)
                        TableCell("${(p.altFt / 10).roundToInt() * 10}", pal, strong = true)
                    }
                }
            }
            Text(
                "Glide path crosses " + appr.crossings.joinToString(" · ") { (h, d) -> "${(appr.thrElevFt + h).roundToInt()} ft at ${"%.1f".format(d)} NM" },
                color = pal.dim, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer6()
        // What this is and is not: one line always, the rest behind DETAILS.
        var details by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp).border(1.dp, Av.amber.copy(alpha = 0.6f)).padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Minima, missed approach, MSA and fixes: official chart only.", color = Av.amber, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(if (details) "HIDE ▴" else "DETAILS ▾", color = Av.cyan, fontSize = 12.sp, fontFamily = Av.mono,
                    modifier = Modifier.clickable { details = !details }.padding(6.dp))
            }
            if (details) {
                if (appr.checks.isNotEmpty()) {
                    Text("CHECKS", color = Av.green, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                    appr.checks.forEach { Text("✓ $it", color = ink, fontSize = 12.sp) }
                }
                if (appr.notes.isNotEmpty()) {
                    Text("ASSUMPTIONS (*)", color = Av.amber, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                    appr.notes.forEach { Text("• $it", color = ink, fontSize = 12.sp) }
                }
                Text(
                    "Source: AAI eAIP ${ad.icao} AD 2.2, 2.12, 2.18, 2.19${amendment?.let { " ($it)" } ?: ""}. Magnetic course uses the AIP variation " +
                        (appr.magVarDeg?.let { "%.1f°%s".format(abs(it), if (it >= 0) "E" else "W") } ?: "(unknown)") +
                        " with its annual change. Altitudes include earth curvature; DME is slant range.",
                    color = pal.dim, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        Spacer6()
    }
}

@Composable private fun Spacer6() = Box(Modifier.height(6.dp))

@Composable
private fun BriefBox(title: String, value: String, pal: DiagramPalette, col: Color, sub: String? = null) {
    Column(Modifier.border(1.dp, pal.dim.copy(alpha = 0.6f)).padding(horizontal = 7.dp, vertical = 3.dp)) {
        Text(title, color = pal.dim, fontSize = 10.sp, fontFamily = Av.mono)
        Text(value, color = if (pal === DiagramPalette.DAY) pal.text else col, fontSize = 15.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold, lineHeight = 16.sp)
        sub?.let { Text(it, color = pal.dim, fontSize = 10.sp, fontFamily = Av.mono) }
    }
}

@Composable
private fun TableCell(t: String, pal: DiagramPalette, head: Boolean = false, strong: Boolean = false) {
    Text(
        t, color = if (head) pal.dim else pal.text, fontSize = 12.sp, fontFamily = Av.mono,
        fontWeight = if (strong || head) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
        modifier = Modifier.width(if (head) 72.dp else 46.dp).border(0.5.dp, pal.dim.copy(alpha = 0.35f)).padding(horizontal = 4.dp, vertical = 3.dp),
    )
}

private fun textPaint(bold: Boolean, sizePx: Float, col: Color, align: Paint.Align = Paint.Align.CENTER) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    typeface = Typeface.create("sans-serif-condensed", if (bold) Typeface.BOLD else Typeface.NORMAL)
    textSize = sizePx; color = col.toArgb(); textAlign = align
}

/** North-up plan view, 12 NM of final with the airport. */
private fun DrawScope.drawPlanView(ad: Ad2Data, a: IlsApproach, nav: NavData?, pal: DiagramPalette) {
    val d = density
    drawRect(pal.bg)
    val proj = LocalProjection(a.threshold)
    val far = extendedCentrePoint(a.threshold, a.finalTrueDeg, 11.0)
    val endPt = a.runwayEnd ?: a.threshold
    // Fit the final approach (11 NM) plus the runway in the box.
    val pts = listOf(proj.toXY(far), proj.toXY(endPt), proj.toXY(a.threshold))
    val minX = pts.minOf { it.first }; val maxX = pts.maxOf { it.first }
    val minY = pts.minOf { it.second }; val maxY = pts.maxOf { it.second }
    val span = max(maxX - minX, maxY - minY) * 1.18
    val ppm = min(size.width, size.height) / span
    val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
    fun s(x: Double, y: Double) = Offset((size.width / 2 + (x - cx) * ppm).toFloat(), (size.height / 2 - (y - cy) * ppm).toFloat())
    fun s(p: GeoPoint) = proj.toXY(p).let { s(it.first, it.second) }
    val nc = drawContext.canvas.nativeCanvas
    val placed = ArrayList<FloatArray>()
    fun overlaps(r: FloatArray) = r[0] < 2 || r[1] < 2 || r[2] > size.width - 2 || r[3] > size.height - 2 ||
        placed.any { it[0] < r[2] && r[0] < it[2] && it[1] < r[3] && r[1] < it[3] }
    /** Draws centred text at the first candidate position whose box is free. */
    fun label(text: String, p: Paint, candidates: List<Offset>): Boolean {
        val w = p.measureText(text) / 2; val h = p.textSize
        for (c in candidates) {
            val r = floatArrayOf(c.x - w - 2, c.y - h, c.x + w + 2, c.y + 3)
            if (!overlaps(r)) { placed += r; nc.drawText(text, c.x, c.y, p); return true }
        }
        return false
    }

    // Other runways of the airport, thin.
    runwayStrips(ad.runways).forEach { st -> drawLine(pal.dim, s(st.endA), s(st.endB), strokeWidth = max(2f, (st.widthM * ppm).toFloat())) }
    // This runway, bold.
    drawLine(pal.text, s(a.threshold), s(endPt), strokeWidth = max(4f, (45 * ppm).toFloat()))
    run {
        val p1 = s(a.threshold); val p2 = s(endPt)
        for (k in 0..20) { val x = p1.x + (p2.x - p1.x) * k / 20; val y = p1.y + (p2.y - p1.y) * k / 20; placed += floatArrayOf(x - 5 * d, y - 5 * d, x + 5 * d, y + 5 * d) }
    }

    // Localizer course "feather": a long arrow on the final, one half shaded.
    val brg = Math.toRadians(a.finalTrueDeg)
    val back = Math.toRadians(a.finalTrueDeg + 180)
    val farXY = proj.toXY(far)
    val thrXY = 0.0 to 0.0
    val wM = 0.18 * 1852
    val tipNear = proj.toXY(extendedCentrePoint(a.threshold, a.finalTrueDeg, 0.6))
    fun side(p: Pair<Double, Double>, k: Double) = (p.first + k * cos(brg) * wM) to (p.second - k * sin(brg) * wM)
    val farL = side(farXY, -1.0); val farR = side(farXY, 1.0)
    val featherL = Path().apply { val a1 = s(tipNear.first, tipNear.second); moveTo(a1.x, a1.y); val b = s(farL.first, farL.second); lineTo(b.x, b.y); val c = s(farXY.first, farXY.second); lineTo(c.x, c.y); close() }
    val featherR = Path().apply { val a1 = s(tipNear.first, tipNear.second); moveTo(a1.x, a1.y); val b = s(farR.first, farR.second); lineTo(b.x, b.y); val c = s(farXY.first, farXY.second); lineTo(c.x, c.y); close() }
    drawPath(featherL, Av.magenta.copy(alpha = 0.45f))
    drawPath(featherR, Av.magenta, style = Stroke(1.5f))
    drawPath(featherL, Av.magenta, style = Stroke(1.5f))
    // Centreline to the threshold.
    drawLine(Av.magenta, s(thrXY.first, thrXY.second), s(farXY.first, farXY.second), strokeWidth = 1.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))

    // Course label on the opposite side of the feather from the distance labels; placed first.
    val nSide = Offset(cos(back).toFloat(), sin(back).toFloat())
    a.finalMagDeg?.let { m ->
        val mid = proj.toXY(extendedCentrePoint(a.threshold, a.finalTrueDeg, 6.0))
        val o = s(mid.first, mid.second) - nSide * (20 * d)
        val ang = Math.toDegrees(brg) - 90.0
        val up = if (ang > 90 || ang < -90) ang + 180 else ang
        val tp = textPaint(true, 14 * d, Av.magenta)
        val txt = "%03d°".format(wrap360(m).roundToInt().let { v -> if (v == 0) 360 else v })
        val w = tp.measureText(txt) / 2 + 6 * d
        placed += floatArrayOf(o.x - w, o.y - w, o.x + w, o.y + w)
        nc.save(); nc.rotate(up.toFloat(), o.x, o.y); nc.drawText(txt, o.x, o.y + 5 * d, tp); nc.restore()
    }
    // Distance ticks with DME readings.
    a.profile.filter { it.distThrNm >= 1.0 }.forEach { p ->
        val c = proj.toXY(p.position)
        val o = s(c.first, c.second)
        val n = Offset((cos(brg) * 7 * d).toFloat(), (sin(brg) * 7 * d).toFloat())
        drawLine(pal.text, o - n, o + n, strokeWidth = 1.5f)
        if (p.distThrNm % 2.0 == 1.0 || p.distThrNm == 10.0) {
            val lbl = p.dmeNm?.let { "D%.1f".format(it) } ?: "%.0f NM".format(p.distThrNm)
            val tp = textPaint(false, 10.5f * d, pal.text)
            label(lbl, tp, listOf(o + nSide * (24 * d) + Offset(0f, 4 * d), o + nSide * (40 * d) + Offset(0f, 4 * d)))
        }
    }

    // Navaids: LOC, GP/DME, VORs in view. All symbols are drawn and registered as obstacles first,
    // then labels are placed, so no label can land on another navaid's symbol.
    data class Nv(val o: Offset, val text: String, val vor: Boolean)
    val cw = size.width; val ch = size.height // (inside buildList, `size` is the list's size)
    val nvs = buildList {
        fun addNv(p: GeoPoint?, text: String, vor: Boolean) {
            p ?: return
            val o = s(p)
            if (o.x < -20 || o.y < -20 || o.x > cw + 20 || o.y > ch + 20) return
            add(Nv(o, text, vor))
        }
        addNv(a.loc, "LOC ${a.ident ?: ""}", false)
        addNv(a.gp ?: a.dme, if (a.dme != null) "GP/DME" else "GP", false)
        ad.navaids.filter { it.type.contains("VOR") && it.position != null }.forEach { v -> addNv(v.position, "${v.ident} ${v.freq?.let { "%.1f".format(it) } ?: ""}".trim(), true) }
    }
    for (n in nvs) {
        val o = n.o
        val r = (if (n.vor) 8 else 4) * d / 1.6f + 2
        if (n.vor) {
            val hex = Path().apply { for (k in 0..5) { val an = Math.toRadians(60.0 * k); val x = o.x + 8 * d / 1.6f * cos(an).toFloat(); val y = o.y + 8 * d / 1.6f * sin(an).toFloat(); if (k == 0) moveTo(x, y) else lineTo(x, y) }; close() }
            drawPath(hex, pal.navaid, style = Stroke(2f))
        } else drawCircle(pal.navaid, 3.5f * d / 1.6f, o)
        placed += floatArrayOf(o.x - r, o.y - r, o.x + r, o.y + r)
    }
    for (n in nvs) {
        val o = n.o
        val tp = textPaint(false, 10 * d, pal.navaid)
        val w = tp.measureText(n.text) / 2
        label(n.text, tp, listOf(o + Offset(0f, 16 * d), o + Offset(0f, -9 * d), o + Offset(w + 9 * d, 4 * d), o + Offset(-w - 9 * d, 4 * d),
            o + Offset(w + 7 * d, 16 * d), o + Offset(-w - 7 * d, 16 * d), o + Offset(w + 7 * d, -9 * d), o + Offset(-w - 7 * d, -9 * d),
            o + Offset(0f, 30 * d), o + Offset(0f, -23 * d), o + Offset(w + 9 * d, 30 * d), o + Offset(-w - 9 * d, 30 * d)))
    }

    // Own-ship.
    val la = nav?.lat; val lo = nav?.lon
    if (la != null && lo != null && nav?.gpsValid == true && distanceNm(la, lo, a.threshold.lat, a.threshold.lon) < 30) {
        val o = s(GeoPoint(la, lo))
        drawCircle(Color.Black, 7f * d / 1.6f, o)
        drawCircle(pal.ownship, 5f * d / 1.6f, o)
        nav?.validTrackDeg?.let { t ->
            val tr = Math.toRadians(t)
            drawLine(pal.ownship, o, o + Offset((sin(tr) * 30 * d).toFloat(), (-cos(tr) * 30 * d).toFloat()), strokeWidth = 2.5f)
        }
    }
    // North arrow and scale.
    val nA = Offset(size.width - 20 * d, 14 * d)
    drawPath(Path().apply { moveTo(nA.x, nA.y); lineTo(nA.x + 5 * d, nA.y + 14 * d); lineTo(nA.x - 5 * d, nA.y + 14 * d); close() }, pal.text)
    nc.drawText("N", nA.x, nA.y + 26 * d, textPaint(true, 10 * d, pal.text))
    val nm = niceStep(size.width * 0.3 / ppm / 1852.0)
    val px = (nm * 1852 * ppm).toFloat()
    val y = size.height - 10 * d
    drawLine(pal.text, Offset(10 * d, y), Offset(10 * d + px, y), strokeWidth = 2f)
    nc.drawText("${if (nm >= 1) nm.toInt().toString() else nm.toString()} NM", 14 * d + px, y + 3 * d, textPaint(false, 10 * d, pal.text, Paint.Align.LEFT))
}

/** Side view: glide path from the threshold out to 10 NM, with own-ship when on the approach. */
private fun DrawScope.drawProfile(a: IlsApproach, nav: NavData?, pal: DiagramPalette) {
    val d = density
    drawRect(pal.bg)
    val nc = drawContext.canvas.nativeCanvas
    val left = 44 * d; val right = size.width - 12 * d; val top = 22 * d; val bottom = size.height - 26 * d
    val maxNm = 10.0
    val maxHat = a.profile.maxOf { it.hatFt } * 1.08
    fun x(nm: Double) = (right - (nm / maxNm) * (right - left)).toFloat()
    fun y(hatFt: Double) = (bottom - (hatFt / maxHat) * (bottom - top)).toFloat()
    // Ground (threshold level).
    drawLine(pal.dim, Offset(left, bottom), Offset(right, bottom), strokeWidth = 1.5f)
    drawRect(pal.text, Offset(x(0.0) - 2, bottom - 3 * d), androidx.compose.ui.geometry.Size(4f + 0f, 3 * d))
    nc.drawText("THR ${a.thrElevFt.roundToInt()}", x(0.0), bottom + 14 * d, textPaint(true, 10 * d, pal.text, Paint.Align.RIGHT))
    // Glide path.
    val path = Path()
    a.profile.sortedBy { it.distThrNm }.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p.distThrNm), y(p.hatFt)) else path.lineTo(x(p.distThrNm), y(p.hatFt)) }
    drawPath(path, Av.magenta, style = Stroke(2.5f))
    // NM grid and altitude labels.
    a.profile.filter { it.distThrNm >= 1.0 }.forEach { p ->
        val px = x(p.distThrNm)
        drawLine(pal.dim.copy(alpha = 0.35f), Offset(px, top), Offset(px, bottom), strokeWidth = 1f)
        nc.drawText("%.0f".format(p.distThrNm), px, bottom + 14 * d, textPaint(false, 9.5f * d, pal.dim))
        if (p.distThrNm % 2.0 == 0.0 || p.distThrNm == 1.0) {
            nc.drawText("${(p.altFt / 10).roundToInt() * 10}", px, y(p.hatFt) - 7 * d, textPaint(true, 10 * d, pal.text))
            p.dmeNm?.let { nc.drawText("D%.1f".format(it), px, top - 6 * d, textPaint(false, 9 * d, pal.dim)) }
        }
    }
    nc.drawText("NM to THR", left, bottom + 14 * d, textPaint(false, 9 * d, pal.dim, Paint.Align.LEFT))
    nc.drawText("%.2f°".format(a.glideAngleDeg), x(3.0), y(a.profile.first { it.distThrNm == 3.0 }.hatFt) + 16 * d, textPaint(true, 11 * d, Av.magenta))
    nc.drawText("TCH ${a.rdhFt.roundToInt()}", x(0.0) - 4 * d, bottom - 8 * d, textPaint(false, 9 * d, pal.dim, Paint.Align.RIGHT))

    // Own-ship on the profile, with deviation from the glide path in feet.
    val la = nav?.lat; val lo = nav?.lon
    val altFt = nav?.indicatedAltitudeFt
    if (la != null && lo != null && altFt != null && nav?.gpsValid == true) {
        val (along, cross) = alongCrossM(a.threshold, a.finalTrueDeg + 180.0, GeoPoint(la, lo))
        val dNm = along / 1852.0
        if (dNm in 0.0..maxNm && abs(cross) < 2 * 1852) {
            val gpAlt = ApproachBuilder.glideHeightM(along + a.rdhFt / 3.280839895 / kotlin.math.tan(Math.toRadians(a.glideAngleDeg)), a.glideAngleDeg) * 3.280839895 + a.thrElevFt
            val hat = altFt - a.thrElevFt
            val o = Offset(x(dNm), y(hat).coerceIn(top, bottom))
            drawCircle(Color.Black, 7f * d / 1.6f, o)
            drawCircle(pal.ownship, 5f * d / 1.6f, o)
            val dev = altFt - gpAlt
            nc.drawText("${if (dev >= 0) "+" else ""}${dev.roundToInt()} ft", o.x, o.y - 10 * d, textPaint(true, 10 * d, pal.ownship))
        }
    }
}
