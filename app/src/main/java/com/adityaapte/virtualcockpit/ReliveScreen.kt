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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val toIdent: String?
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

    LaunchedEffect(Unit) {
        sessions = withContext(Dispatchers.IO) { runCatching { flight.recorder.sessions() }.getOrDefault(emptyList()) }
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
            Text("RELIVE · LOGBOOK", color = Av.text, fontSize = 20.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
            val list = sessions
            when {
                list == null -> Text("Reading recordings…", color = Av.dim, fontSize = 13.sp)
                list.isEmpty() -> Text(
                    "No recordings yet. Turn on REC (or AUTO record in Settings › Flight recorder) and your flights appear here.",
                    color = Av.dim, fontSize = 13.sp, lineHeight = 18.sp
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
                        Text(localDateTime(s.startedUtc), color = Av.cyan, fontSize = 15.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
                        val dur = s.durationS?.let { hm(it) } ?: "in progress / not closed"
                        Text("$dur · ${"%.1f".format(s.bytes / 1e6)} MB · ${s.segments} segments", color = Av.dim, fontSize = 12.sp, fontFamily = Av.mono)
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
                Text(flight?.title ?: info.id, color = Av.text, fontSize = 18.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
            }
            Text(localDateTime(info.startedUtc), color = Av.dim, fontSize = 12.sp, fontFamily = Av.mono)
            val f = flight
            when {
                error != null -> Text("Could not read this recording: $error", color = Av.red, fontSize = 13.sp)
                f == null -> Text("Reading the track… (a long flight takes a few seconds the first time)", color = Av.dim, fontSize = 13.sp)
                f.points.size < 2 -> Text("No GPS positions in this recording.", color = Av.amber, fontSize = 13.sp)
                else -> {
                    StatsGrid(f)
                    val idx = ((f.points.size - 1) * pos).roundToInt().coerceIn(0, f.points.size - 1)
                    TrackView(f.points, idx, Modifier.fillMaxWidth().aspectRatio(1.3f))
                    AltitudeProfile(f.points, idx, Modifier.fillMaxWidth().height(110.dp))
                    val p = f.points[idx]
                    Text(
                        "${localTime(p.utcMs)}  ·  GS ${p.speedMps?.let { (it * MPS_TO_KT).roundToInt() } ?: "—"} kt  ·  " +
                            "ALT ${p.altM?.let { "%,d".format((it * M_TO_FT / 10).roundToInt() * 10) } ?: "—"} ft  ·  " +
                            "TRK ${p.trackDeg?.roundToInt()?.toString()?.padStart(3, '0') ?: "—"}°",
                        color = Av.text, fontSize = 13.sp, fontFamily = Av.mono
                    )
                    Slider(
                        value = pos, onValueChange = { pos = it; playing = false },
                        colors = SliderDefaults.colors(thumbColor = Av.cyan, activeTrackColor = Av.cyan, inactiveTrackColor = Av.line)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AvButton(if (playing) "PAUSE" else "PLAY ×60", selected = playing) {
                            if (!playing && pos >= 1f) pos = 0f
                            playing = !playing
                        }
                        AvButton("GPX") { scope.launch { share(ctx, f, "gpx") } }
                        AvButton("KML (3D)") { scope.launch { share(ctx, f, "kml") } }
                    }
                    Text(
                        "GPX opens in most map apps. KML opens in Google Earth and draws the flight at altitude. " +
                            "The raw recording (all sensors) is in Settings › Flight recorder › SHARE.",
                        color = Av.dim, fontSize = 12.sp, lineHeight = 16.sp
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
                        Text(k, color = Av.dim, fontSize = 11.sp)
                        Text(v, color = Av.text, fontSize = 17.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

/** Track drawn in a simple equirectangular projection, north up. No map tiles: works offline, always. */
@Composable
private fun TrackView(points: List<TrackPoint>, idx: Int, modifier: Modifier) {
    val bounds = remember(points) {
        var s = 90.0; var n = -90.0; var w = 180.0; var e = -180.0
        points.forEach { s = minOf(s, it.lat); n = maxOf(n, it.lat); w = minOf(w, it.lon); e = maxOf(e, it.lon) }
        doubleArrayOf(s, n, w, e)
    }
    Canvas(modifier.background(Color(0xFF08182A), RoundedCornerShape(8.dp)).border(1.dp, Av.line, RoundedCornerShape(8.dp))) {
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
    return LoggedFlight(info, points, FlightTrack.stats(points), near(points.firstOrNull()), near(points.lastOrNull()))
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
