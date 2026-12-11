package com.adityaapte.virtualcockpit

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.FlightRecorder
import com.adityaapte.virtualcockpit.navmath.FlightTrack
import com.adityaapte.virtualcockpit.navmath.MPS_TO_KT
import com.adityaapte.virtualcockpit.navmath.M_TO_FT
import com.adityaapte.virtualcockpit.navmath.TrackPoint
import com.adityaapte.virtualcockpit.navmath.TrackStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/** A recorded flight, parsed for Relive. */
private class LoggedFlight(
    val info: FlightRecorder.SessionInfo,
    val points: List<TrackPoint>,
    val stats: TrackStats?,
    val fromIdent: String?,
    val toIdent: String?,
    val phases: List<FlightTrack.PhaseSpan> = emptyList(),
    /** Cabin turbulence minutes (utcMs, rms g) and events (utcMs, kind, detail) during this recording. */
    val turb: List<Pair<Long, Double>> = emptyList(),
    val events: List<Triple<Long, String, String>> = emptyList(),
) {
    val title: String
        get() = if (fromIdent != null && toIdent != null) "$fromIdent → $toIdent" else info.id
}

/**
 * Relive: the logbook of recorded flights, with stats, a replay of the track and altitude, and GPX/KML export.
 * Reads the recorder's files only; it never touches a recording in progress beyond reading what is on disk.
 */
@Composable
fun ReliveScreen(flight: FlightDataSource, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var sessions by remember { mutableStateOf<List<FlightRecorder.SessionInfo>?>(null) }
    var open by remember { mutableStateOf<FlightRecorder.SessionInfo?>(null) }

    var summaries by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(Unit) {
        val list = withContext(Dispatchers.IO) { runCatching { flight.recorder.sessions() }.getOrDefault(emptyList()) }
        sessions = list
        // Auto logbook: summarise each finished recording once (route, air time, distance, cruise level).
        val live = flight.recorder.currentSession?.name
        summaries = withContext(Dispatchers.IO) { list.associate { it.id to (readSummary(ctx, it.id) ?: "") } }
        for (si in list) {
            if (si.id == live || summaries[si.id].orEmpty().isNotEmpty() || si.durationS == null) continue
            val sum = withContext(Dispatchers.IO) { runCatching { summarise(loadFlight(ctx, si, useCache = true)) }.getOrNull() } ?: continue
            withContext(Dispatchers.IO) { writeSummary(ctx, si.id, sum) }
            summaries = summaries + (si.id to sum)
        }
        // Not flights: under a minute, or nowhere (same airport, 0 NM / no positions). Removed from disk.
        val junk = list.filter { si -> si.id != live && isJunkRecording(si, summaries[si.id].orEmpty()) }
        if (junk.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                junk.forEach { si ->
                    si.dir.deleteRecursively()
                    summaryFile(ctx, si.id).delete()
                    java.io.File(ctx.filesDir, "logbook/${si.id}.txt").delete()
                }
            }
            val ids = junk.map { it.id }.toSet()
            sessions = list.filter { it.id !in ids }
        }
    }

    val sel = open
    if (sel != null) {
        FlightDetail(sel, isLive = flight.recorder.currentSession?.name == sel.id, onBack = { open = null }, modifier = modifier)
        return
    }

    Column(
        modifier.fillMaxSize().background(Av.bg).verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("RELIVE · LOGBOOK", color = Av.text, fontSize = AvType.titleSize, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
            val list = sessions
            when {
                list == null -> Text("Reading recordings…", color = Av.dim, fontSize = AvType.lg)
                list.isEmpty() -> Text(
                    "No recordings yet. Turn on REC (or AUTO record in Settings › Flight recorder) and your flights appear here.",
                    color = Av.dim, fontSize = AvType.lg, lineHeight = AvType.heading2
                )
                else -> list.forEach { s ->
                    Column(
                        Modifier.fillMaxWidth()
                            .background(Av.panel, RoundedCornerShape(8.dp))
                            .border(1.dp, Av.line, RoundedCornerShape(8.dp))
                            .clickable { open = s }
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(localDateTime(s.startedUtc), color = Av.cyan, fontSize = AvType.xl2, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
                        summaries[s.id]?.takeIf { it.isNotEmpty() }?.let { Text(it, color = Av.text, fontSize = AvType.lg, fontFamily = Av.mono) }
                        val dur = s.durationS?.let { hm(it) } ?: "in progress / not closed"
                        Text("$dur · ${"%.1f".format(s.bytes / 1e6)} MB · ${s.segments} segments", color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono)
                    }
                }
            }
        }
    }
}

@Composable
private fun FlightDetail(info: FlightRecorder.SessionInfo, isLive: Boolean, onBack: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var flight by remember(info.id) { mutableStateOf<LoggedFlight?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pos by remember { mutableStateOf(0f) }
    var playing by remember { mutableStateOf(false) }
    var traffic by remember(info.id) { mutableStateOf<List<AdsbStore.Traffic>>(emptyList()) }
    var trafficMsg by remember(info.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(info.id) {
        flight = withContext(Dispatchers.IO) {
            runCatching { loadFlight(ctx, info, useCache = !isLive) }.onFailure { error = it.message }.getOrNull()
        }
    }
    // Replay: one minute of flight per second of screen time.
    LaunchedEffect(playing) {
        while (playing) {
            val f = flight ?: break
            val span = max(1L, f.points.last().utcMs - f.points.first().utcMs)
            pos = (pos + 60_000f / span * 0.05f).coerceAtMost(1f)
            if (pos >= 1f) playing = false
            delay(50)
        }
    }

    Column(
        modifier.fillMaxSize().background(Av.bg).verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AvButton("‹ LOGBOOK", onClick = onBack)
                Text(flight?.title ?: info.id, color = Av.text, fontSize = AvType.heading2, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
            }
            Text(localDateTime(info.startedUtc), color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono)
            val f = flight
            when {
                error != null -> Text("Could not read this recording: $error", color = Av.red, fontSize = AvType.lg)
                f == null -> Text("Reading the track… (a long flight takes a few seconds the first time)", color = Av.dim, fontSize = AvType.lg)
                f.points.size < 2 -> Text("No GPS positions in this recording.", color = Av.amber, fontSize = AvType.lg)
                else -> {
                    StatsGrid(f)
                    PhasesRow(f)
                    val idx = ((f.points.size - 1) * pos).roundToInt().coerceIn(0, f.points.size - 1)
                    TrackView(f.points, idx, Modifier.fillMaxWidth().aspectRatio(1.3f), traffic)
                    AltitudeProfile(f.points, idx, Modifier.fillMaxWidth().height(110.dp))
                    CabinTimeline(f, idx)
                    val p = f.points[idx]
                    Text(
                        "${localTime(p.utcMs)}  ·  GS ${p.speedMps?.let { (it * MPS_TO_KT).roundToInt() } ?: "—"} kt  ·  " +
                            "ALT ${p.altM?.let { "%,d".format((it * M_TO_FT / 10).roundToInt() * 10) } ?: "—"} ft  ·  " +
                            "TRK ${p.trackDeg?.roundToInt()?.toString()?.padStart(3, '0') ?: "—"}°",
                        color = Av.text, fontSize = AvType.lg, fontFamily = Av.mono
                    )
                    Slider(
                        value = pos, onValueChange = { pos = it; playing = false },
                        colors = SliderDefaults.colors(thumbColor = Av.cyan, activeTrackColor = Av.cyan, inactiveTrackColor = Av.line)
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AvButton(if (playing) "PAUSE" else "PLAY ×60", selected = playing) {
                            if (!playing && pos >= 1f) pos = 0f
                            playing = !playing
                        }
                        AvButton("GPX") { scope.launch { share(ctx, f, "gpx") } }
                        AvButton("KML (3D)") { scope.launch { share(ctx, f, "kml") } }
                        AvButton("SHARE CARD") { scope.launch { shareCard(ctx, f) } }
                        if (featureOn(AppFeature.TRAFFIC_REPLAY)) AvButton("TRAFFIC") {
                            scope.launch {
                                trafficMsg = "Getting traffic from adsb.lol…"
                                trafficMsg = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val days = AdsbStore.days(f.points.first().utcMs, f.points.last().utcMs)
                                        val own = f.points.map { Triple(it.utcMs, it.lat, it.lon) }
                                        val cells = AdsbStore.cellsFor(own)
                                        val missing = days.filter { !AdsbStore.fetchTraffic(ctx, it, cells) }
                                        traffic = AdsbStore.near(ctx, own)
                                        when {
                                            missing.size == days.size -> "Not available yet: each day's adsb.lol data is published the next day."
                                            else -> "${traffic.size} aircraft near your track" + if (missing.isNotEmpty()) " (missing ${missing.joinToString()})" else ""
                                        }
                                    }.getOrElse { "Couldn't get traffic: ${it.message}" }
                                }
                            }
                        }
                    }
                    trafficMsg?.let { Text(it + if (traffic.isNotEmpty()) " · " + AdsbStore.ATTRIBUTION else "", color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono) }
                    Text(
                        "GPX opens in most map apps. KML opens in Google Earth and draws the flight at altitude. " +
                            "The raw recording (all sensors) is in Settings › Flight recorder › SHARE.",
                        color = Av.dim, fontSize = AvType.base, lineHeight = AvType.xxl
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsGrid(f: LoggedFlight) {
    val s = f.stats ?: return
    val cells = listOf(
        "Recorded" to hm(s.durationS),
        "Airborne" to (s.airborneS?.let { hm(it) } ?: "—"),
        "Distance" to "${"%,d".format(s.distanceNm.roundToInt())} NM",
        "Max GS" to (s.maxGsKt?.let { "${it.roundToInt()} kt" } ?: "—"),
        "Max GPS alt" to (s.maxAltFt?.let { "%,d ft".format((it / 10).roundToInt() * 10) } ?: "—"),
        "GPS gaps > 10 s" to if (s.gapCount == 0) "none" else "${s.gapCount} (longest ${s.longestGapS} s)"
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        cells.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (k, v) ->
                    Column(
                        Modifier.weight(1f).background(Av.panel, RoundedCornerShape(8.dp))
                            .border(1.dp, Av.line, RoundedCornerShape(8.dp)).padding(8.dp)
                    ) {
                        Text(k, color = Av.dim, fontSize = AvType.md)
                        Text(v, color = Av.text, fontSize = AvType.heading3, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

/** Track drawn in a simple equirectangular projection, north up. No map tiles: works offline, always. */
@Composable
private fun TrackView(points: List<TrackPoint>, idx: Int, modifier: Modifier, traffic: List<AdsbStore.Traffic> = emptyList()) {
    val bounds = remember(points) {
        var s = 90.0; var n = -90.0; var w = 180.0; var e = -180.0
        points.forEach { s = minOf(s, it.lat); n = maxOf(n, it.lat); w = minOf(w, it.lon); e = maxOf(e, it.lon) }
        doubleArrayOf(s, n, w, e)
    }
    Canvas(modifier.background(AvViz.replaySky, RoundedCornerShape(8.dp)).border(1.dp, Av.line, RoundedCornerShape(8.dp))) {
        val (s, n, w, e) = listOf(bounds[0], bounds[1], bounds[2], bounds[3])
        val k = cos(Math.toRadians((s + n) / 2))
        val spanX = max((e - w) * k, 1e-4)
        val spanY = max(n - s, 1e-4)
        val pad = 24f
        val scale = minOf((size.width - 2 * pad) / spanX, (size.height - 2 * pad) / spanY).toFloat()
        val ox = (size.width - spanX.toFloat() * scale) / 2
        val oy = (size.height - spanY.toFloat() * scale) / 2
        fun xy(p: TrackPoint) = Offset(ox + ((p.lon - w) * k).toFloat() * scale, oy + ((n - p.lat)).toFloat() * scale)
        val path = Path()
        val flown = Path()
        points.forEachIndexed { i, p ->
            val o = xy(p)
            if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
            if (i <= idx) { if (i == 0) flown.moveTo(o.x, o.y) else flown.lineTo(o.x, o.y) }
        }
        drawPath(path, Av.magenta.copy(alpha = 0.45f), style = Stroke(3f))
        drawPath(flown, Color.White, style = Stroke(4f))
        drawCircle(Av.green, 8f, xy(points.first()))
        drawCircle(Av.amber, 8f, xy(points.last()))
        // Traffic at the replay moment: dot, 3-minute trail and callsign (adsb.lol).
        if (traffic.isNotEmpty()) {
            val now = points[idx].utcMs
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f; color = 0xFFFFC21A.toInt(); typeface = android.graphics.Typeface.MONOSPACE }
            fun txy(lat: Double, lon: Double) = Offset(ox + ((lon - w) * k).toFloat() * scale, oy + (n - lat).toFloat() * scale)
            traffic.forEach { tr ->
                val recent = tr.pts.filter { it.utcMs in (now - 180_000)..now }
                val cur = recent.lastOrNull()?.takeIf { now - it.utcMs < 90_000 } ?: return@forEach
                val o = txy(cur.lat, cur.lon)
                if (o.x < 0 || o.y < 0 || o.x > size.width || o.y > size.height) return@forEach
                for (i in 1 until recent.size) drawLine(Av.amber.copy(alpha = 0.5f), txy(recent[i - 1].lat, recent[i - 1].lon), txy(recent[i].lat, recent[i].lon), 2f)
                drawCircle(Av.amber, 5f, o)
                val lbl = (tr.callsign ?: tr.reg ?: tr.hex) + (cur.altFt?.let { " " + if (it >= 10000) "FL%03d".format(it / 100) else "$it" } ?: " GND")
                drawContext.canvas.nativeCanvas.drawText(lbl, o.x + 8f, o.y - 6f, paint)
            }
        }
        drawCircle(Color.Black, 13f, xy(points[idx]))
        drawCircle(Av.cyan, 10f, xy(points[idx]))
    }
}

@Composable
private fun AltitudeProfile(points: List<TrackPoint>, idx: Int, modifier: Modifier) {
    val maxAlt = remember(points) { max(1.0, points.maxOf { it.altM ?: 0.0 }) }
    Canvas(modifier.background(Av.panel, RoundedCornerShape(8.dp)).border(1.dp, Av.line, RoundedCornerShape(8.dp))) {
        val t0 = points.first().utcMs
        val span = max(1L, points.last().utcMs - t0).toFloat()
        fun x(p: TrackPoint) = 8f + (p.utcMs - t0) / span * (size.width - 16f)
        fun y(p: TrackPoint) = size.height - 8f - ((p.altM ?: 0.0) / maxAlt).toFloat() * (size.height - 16f)
        val path = Path()
        points.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p), y(p)) else path.lineTo(x(p), y(p)) }
        drawPath(path, Av.cyan, style = Stroke(3f))
        val p = points[idx]
        drawLine(Color.White.copy(alpha = 0.6f), Offset(x(p), 0f), Offset(x(p), size.height), 2f)
        drawCircle(Color.White, 7f, Offset(x(p), y(p)))
    }
}

// ---------------- loading ----------------

private suspend fun loadFlight(ctx: Context, info: FlightRecorder.SessionInfo, useCache: Boolean): LoggedFlight {
    val cache = File(ctx.cacheDir, "relive/${info.id}.csv")
    val points: List<TrackPoint> = if (useCache && cache.isFile) {
        readCache(cache)
    } else {
        val segs = (info.dir.listFiles { f -> f.name.endsWith(".csv.gz") } ?: emptyArray()).sortedBy { it.name }
        val lines = sequence {
            for (f in segs) {
                // A segment cut off mid-write (app killed) still yields every complete line before the cut.
                val r = runCatching { GZIPInputStream(f.inputStream(), 1 shl 16).bufferedReader() }.getOrNull() ?: continue
                try {
                    while (true) { val l = r.readLine() ?: break; yield(l) }
                } catch (_: java.io.IOException) {
                } finally { runCatching { r.close() } }
            }
        }
        FlightTrack.parse(lines).also { if (useCache && it.isNotEmpty()) writeCache(cache, it) }
    }
    val repo = AirportRepository.get(ctx)
    suspend fun near(p: TrackPoint?): String? = p?.let {
        runCatching { repo.nearestAirports(it.lat, it.lon, 1, radiusDeg = 0.2, types = setOf("large_airport", "medium_airport", "small_airport")) }
            .getOrNull()?.firstOrNull()?.takeIf { a -> a.second < 5.0 }?.first?.icao
    }
    val t0 = points.firstOrNull()?.utcMs ?: 0L; val t1 = points.lastOrNull()?.utcMs ?: 0L
    val cab = File(ctx.filesDir, "cabin")
    fun rows(name: String) = runCatching { File(cab, name).readLines() }.getOrDefault(emptyList()).mapNotNull { l ->
        val c = l.split(','); val t = c.firstOrNull()?.toLongOrNull() ?: return@mapNotNull null
        if (t in t0..t1) c else null
    }
    val turb = rows("turbulence.csv").mapNotNull { c -> c.getOrNull(1)?.toDoubleOrNull()?.let { c[0].toLong() to it } }
    val events = rows("events.csv").map { c -> Triple(c[0].toLong(), c.getOrElse(1) { "" }, c.drop(2).joinToString(",")) }
    return LoggedFlight(info, points, FlightTrack.stats(points), near(points.firstOrNull()), near(points.lastOrNull()),
        FlightTrack.phases(points), turb, events)
}

private fun writeCache(f: File, pts: List<TrackPoint>) = runCatching {
    f.parentFile?.mkdirs()
    f.bufferedWriter().use { w ->
        pts.forEach { p -> w.write("${p.utcMs},${p.lat},${p.lon},${p.altM ?: ""},${p.speedMps ?: ""},${p.trackDeg ?: ""},${p.accuracyM ?: ""}\n") }
    }
}

private fun readCache(f: File): List<TrackPoint> = f.readLines().mapNotNull { l ->
    val c = l.split(',')
    if (c.size < 7) return@mapNotNull null
    TrackPoint(
        c[0].toLongOrNull() ?: return@mapNotNull null, c[1].toDouble(), c[2].toDouble(),
        c[3].toDoubleOrNull(), c[4].toDoubleOrNull(), c[5].toDoubleOrNull(), c[6].toDoubleOrNull()
    )
}

private suspend fun share(ctx: Context, f: LoggedFlight, kind: String) {
    val file = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val name = "virtual-cockpit-${f.info.id}${if (f.fromIdent != null && f.toIdent != null) "-${f.fromIdent}-${f.toIdent}" else ""}.$kind"
        File(dir, name).apply {
            writeText(if (kind == "gpx") FlightTrack.toGpx(f.points, f.title) else FlightTrack.toKml(f.points, f.title))
        }
    }
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = if (kind == "gpx") "application/gpx+xml" else "application/vnd.google-earth.kml+xml"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Flight ${f.title}")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "Share ${kind.uppercase()}"))
}

// ---------------- formatting ----------------

private fun hm(s: Long) = "%d:%02d".format(s / 3600, (s % 3600) / 60)

private fun localDateTime(iso: String): String = runCatching {
    DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm").withZone(ZoneId.systemDefault()).format(Instant.parse(iso))
}.getOrDefault(iso)

private fun localTime(ms: Long): String =
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms))

// ---------------- auto logbook, phases, cabin timeline, share card ----------------

private fun summaryFile(ctx: Context, id: String) = File(ctx.filesDir, "logbook/$id.txt")
private fun readSummary(ctx: Context, id: String): String? = runCatching { summaryFile(ctx, id).takeIf { it.isFile }?.readText()?.trim() }.getOrNull()
private fun writeSummary(ctx: Context, id: String, text: String) = runCatching { summaryFile(ctx, id).apply { parentFile?.mkdirs() }.writeText(text) }

private fun cruiseFl(f: LoggedFlight): String? =
    f.phases.filter { it.phase == FlightTrack.Phase.CRUISE }.maxByOrNull { it.durationS }?.altFt?.let { "FL%03d".format(((it / 100) / 10).roundToInt() * 10) }

/** A finished recording that is not a flight: under a minute, or "XXXX → XXXX · … · 0 NM" / no GPS positions. */
private fun isJunkRecording(si: FlightRecorder.SessionInfo, summary: String): Boolean {
    val d = si.durationS ?: return false
    if (d < 60) return true
    if (summary.isEmpty()) return false
    if (summary == "No GPS positions") return d < 600
    val m = Regex("""^(\w{3,4}) → (\w{3,4})""").find(summary) ?: return false
    val zero = Regex("""(^| · )0 NM( · |$)""").containsMatchIn(summary)
    return m.groupValues[1] == m.groupValues[2] && zero
}

private fun summarise(f: LoggedFlight): String {
    val st = f.stats
    val parts = listOfNotNull(
        f.title.takeIf { f.fromIdent != null },
        st?.airborneS?.let { "${hm(it)} air" },
        st?.let { "${"%,d".format(it.distanceNm.roundToInt())} NM" },
        cruiseFl(f),
    )
    return if (parts.isEmpty()) "No GPS positions" else parts.joinToString(" · ")
}

private val phaseColor = mapOf(
    FlightTrack.Phase.TAXI to AvViz.seriesSlate, FlightTrack.Phase.TAKEOFF to AvViz.seriesYellow, FlightTrack.Phase.CLIMB to AvInstr.green,
    FlightTrack.Phase.CRUISE to AvInstr.cyan, FlightTrack.Phase.DESCENT to AvViz.seriesViolet, FlightTrack.Phase.LANDING to AvViz.seriesOrange,
)

@Composable
private fun PhasesRow(f: LoggedFlight) {
    if (f.phases.isEmpty()) return
    val t0 = f.points.first().utcMs; val span = max(1L, f.points.last().utcMs - t0).toFloat()
    Canvas(Modifier.fillMaxWidth().height(14.dp)) {
        f.phases.forEach { p ->
            val x0 = (p.startMs - t0) / span * size.width; val x1 = (p.endMs - t0) / span * size.width
            drawRect(phaseColor[p.phase] ?: Color.Gray, Offset(x0, 0f), androidx.compose.ui.geometry.Size((x1 - x0).coerceAtLeast(1f), size.height))
        }
    }
    val airborne = f.phases.filter { it.phase != FlightTrack.Phase.TAXI }
    Text(airborne.joinToString("  ") { "${it.phase.name.lowercase()} ${hm(it.durationS)}" } + (cruiseFl(f)?.let { "  · cruise $it" } ?: ""),
        color = Av.dim, fontSize = AvType.md, fontFamily = Av.mono)
}

@Composable
private fun CabinTimeline(f: LoggedFlight, idx: Int) {
    if (f.turb.isEmpty() && f.events.isEmpty()) return
    val t0 = f.points.first().utcMs; val span = max(1L, f.points.last().utcMs - t0).toFloat()
    if (f.turb.isNotEmpty()) {
        Canvas(Modifier.fillMaxWidth().height(28.dp)) {
            val w = size.width / max(1f, span / 60_000f)
            f.turb.forEach { (t, rms) ->
                val x = (t - t0) / span * size.width
                val col = when { rms < 0.05 -> AvViz.seriesDeepGreen; rms < 0.15 -> AvViz.seriesYellow; rms < 0.30 -> AvViz.seriesOrange; else -> AvViz.alertRed }
                val h = (rms / 0.4).coerceIn(0.08, 1.0).toFloat() * size.height
                drawRect(col, Offset(x, size.height - h), androidx.compose.ui.geometry.Size(w.coerceAtLeast(1f), h))
            }
            f.events.forEach { (t, _, _) -> val x = (t - t0) / span * size.width; drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), 2f) }
            val cx = (f.points[idx].utcMs - t0) / span * size.width
            drawLine(AvInstr.cyan, Offset(cx, 0f), Offset(cx, size.height), 2f)
        }
        val bad = f.turb.count { it.second >= 0.15 }
        Text("Turbulence: ${f.turb.size} min logged, $bad min moderate or worse", color = Av.dim, fontSize = AvType.md, fontFamily = Av.mono)
    }
    f.events.take(30).forEach { (t, k, d) ->
        Text("${localTime(t)}  ${k.replace('_', ' ').uppercase()}  $d", color = Av.text, fontSize = AvType.base, fontFamily = Av.mono)
    }
}

/** A 1080 x 1350 picture of the flight (route, profile, stats) to share. Drawn offline, no map tiles. */
private suspend fun shareCard(ctx: Context, f: LoggedFlight) {
    val file = withContext(Dispatchers.Default) {
        val W = 1080; val H = 1350
        val bmp = android.graphics.Bitmap.createBitmap(W, H, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(0xFF0B0F14.toInt())
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.MONOSPACE }
        fun txt(t: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false) {
            paint.style = android.graphics.Paint.Style.FILL; paint.textSize = size; paint.color = color; paint.isFakeBoldText = bold
            c.drawText(t, x, y, paint)
        }
        txt(f.title, 60f, 120f, 84f, 0xFFE8EEF6.toInt(), bold = true)
        txt(localDateTime(f.info.startedUtc), 60f, 180f, 36f, 0xFF8A96A8.toInt())
        // Route in an equirectangular box.
        val pts = f.points
        val box = android.graphics.RectF(60f, 230f, W - 60f, 830f)
        paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = 2f; paint.color = 0xFF1E2833.toInt()
        c.drawRoundRect(box, 24f, 24f, paint)
        if (pts.size >= 2) {
            val n = pts.maxOf { it.lat }; val sLat = pts.minOf { it.lat }; val e = pts.maxOf { it.lon }; val w = pts.minOf { it.lon }
            val k = cos(Math.toRadians((n + sLat) / 2))
            val sx = (e - w) * k; val sy = n - sLat
            val scale = (minOf((box.width() - 80) / max(sx, 1e-6), (box.height() - 80) / max(sy, 1e-6))).toFloat()
            val ox = box.centerX() - (sx * scale / 2).toFloat(); val oy = box.centerY() - (sy * scale / 2).toFloat()
            val path = android.graphics.Path()
            pts.forEachIndexed { i, p ->
                val x = ox + ((p.lon - w) * k * scale).toFloat(); val y = oy + ((n - p.lat) * scale).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            paint.color = 0xFFFF5AD9.toInt(); paint.strokeWidth = 7f; paint.strokeCap = android.graphics.Paint.Cap.ROUND; paint.strokeJoin = android.graphics.Paint.Join.ROUND
            c.drawPath(path, paint)
            paint.style = android.graphics.Paint.Style.FILL
            listOf(pts.first() to (f.fromIdent ?: ""), pts.last() to (f.toIdent ?: "")).forEach { (p, id) ->
                val x = ox + ((p.lon - w) * k * scale).toFloat(); val y = oy + ((n - p.lat) * scale).toFloat()
                paint.color = 0xFFE8EEF6.toInt(); c.drawCircle(x, y, 12f, paint)
                txt(id, x + 18f, y - 14f, 40f, 0xFFE8EEF6.toInt(), bold = true)
            }
            // Altitude profile coloured by phase.
            val pr = android.graphics.RectF(60f, 870f, W - 60f, 1060f)
            val t0 = pts.first().utcMs; val span = max(1L, pts.last().utcMs - t0).toFloat()
            val maxAlt = max(1.0, pts.maxOf { it.altM ?: 0.0 })
            paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = 5f
            for (i in 1 until pts.size) {
                val a = pts[i - 1]; val b = pts[i]
                val ph = f.phases.firstOrNull { b.utcMs in it.startMs..it.endMs }?.phase
                paint.color = (ph?.let { phaseColor[it] } ?: AvInstr.cyan).let { android.graphics.Color.argb(255, (it.red * 255).toInt(), (it.green * 255).toInt(), (it.blue * 255).toInt()) }
                c.drawLine(pr.left + (a.utcMs - t0) / span * pr.width(), pr.bottom - ((a.altM ?: 0.0) / maxAlt).toFloat() * pr.height(),
                    pr.left + (b.utcMs - t0) / span * pr.width(), pr.bottom - ((b.altM ?: 0.0) / maxAlt).toFloat() * pr.height(), paint)
            }
        }
        val st = f.stats
        val cells = listOf(
            "AIRBORNE" to (st?.airborneS?.let { hm(it) } ?: "—"),
            "DISTANCE" to (st?.let { "${"%,d".format(it.distanceNm.roundToInt())} NM" } ?: "—"),
            "CRUISE" to (cruiseFl(f) ?: "—"),
            "MAX GS" to (st?.maxGsKt?.let { "${it.roundToInt()} KT" } ?: "—"),
        )
        cells.forEachIndexed { i, (k, v) ->
            val x = 60f + i * (W - 120f) / 4
            txt(k, x, 1130f, 28f, 0xFF8A96A8.toInt())
            txt(v, x, 1180f, 44f, 0xFF3FD6FF.toInt(), bold = true)
        }
        val td = f.events.lastOrNull { it.second == "touchdown_g" }?.third
        val turbBad = f.turb.count { it.second >= 0.15 }
        txt(listOfNotNull(td?.let { "Touchdown $it g" }, if (f.turb.isNotEmpty()) "Turbulence $turbBad min mod+" else null).joinToString("   ·   "), 60f, 1250f, 32f, 0xFFE8EEF6.toInt())
        txt("Virtual Cockpit · phone GPS · not for navigation", 60f, 1310f, 26f, 0xFF5A6678.toInt())
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        File(dir, "virtual-cockpit-${f.info.id}-card.png").apply { outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
            .also { bmp.recycle() }
    }
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Flight ${f.title}")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "Share flight card"))
}
