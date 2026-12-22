package com.adityaapte.virtualcockpit

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.FlightRecorder
import com.adityaapte.virtualcockpit.flightdata.NavData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Flight recordings: start/stop, auto-record, and after landing check and share each session.
 * Files live in Android/data/<package>/files/flights/<session>/ (also reachable with adb pull).
 */
@Composable
fun RecordingsScreen(nav: NavData, flight: FlightDataSource, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<FlightRecorder.SessionInfo>>(emptyList()) }
    val checks = remember { mutableStateMapOf<String, String>() }
    var autoRecord by remember { mutableStateOf(flight.autoRecord) }
    var busy by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        sessions = withContext(Dispatchers.IO) { flight.recorder.sessions() }
    }
    LaunchedEffect(nav.recording) { refresh() }

    Column(
        modifier
            .fillMaxSize()
            .background(Av.bg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("FLIGHT RECORDINGS", color = Av.text, fontSize = AvType.titleSize, fontFamily = Av.mono, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                AvButton("BACK", onClick = onClose)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (nav.recording) {
                    AvButton("STOP RECORDING", selected = true, color = Av.red) { RecStop.press(ctx, flight) }
                } else {
                    AvButton("START RECORDING", color = Av.red) { flight.startRecording("user") }
                }
                AvButton(if (autoRecord) "AUTO ON" else "AUTO OFF", selected = autoRecord, color = Av.green) {
                    autoRecord = !autoRecord
                    flight.autoRecord = autoRecord
                }
            }
            Text(
                "AUTO starts recording when ground speed passes 30 kt (take-off roll) and stops after 15 minutes below it. " +
                    "Recording keeps running with the screen off; a notification shows while it does.",
                color = Av.dim, fontSize = AvType.base, lineHeight = AvType.xxl
            )
            Text(
                "Before the flight: set this app's battery use to Unrestricted, so the phone never pauses the recorder.",
                color = Av.amber, fontSize = AvType.base, lineHeight = AvType.xxl
            )
            AvButton("OPEN APP BATTERY SETTINGS", color = Av.amber) {
                runCatching {
                    ctx.startActivity(
                        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(android.net.Uri.fromParts("package", ctx.packageName, null))
                    )
                }
            }
            Text(
                "Stored in: Android/data/${ctx.packageName}/files/flights/",
                color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono
            )

            if (sessions.isEmpty()) {
                Text("No recordings yet.", color = Av.dim, fontSize = AvType.lg)
            }
            sessions.forEach { s ->
                val live = nav.recording && flight.recorder.currentSession?.name == s.id
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Av.panel, RoundedCornerShape(8.dp))
                        .border(1.dp, if (live) Av.red else Av.line, RoundedCornerShape(8.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        s.startedUtc.replace('T', ' ') + if (live) "   ● RECORDING" else "",
                        color = if (live) Av.red else Av.cyan, fontSize = AvType.xl, fontFamily = Av.mono
                    )
                    val dur = s.durationS?.let { "%d:%02d h".format(it / 3600, (it % 3600) / 60) } ?: "—"
                    val size = "%.1f MB".format(s.bytes / 1e6)
                    Text("$dur · $size · ${s.segments} segment(s) · ${if (s.cleanStop) "closed" else if (live) "open" else "not closed (app stopped)"}",
                        color = Av.text, fontSize = AvType.base, fontFamily = Av.mono)
                    val perHour = listOfNotNull(
                        s.mbPerHour?.let { "%.1f MB/h".format(it) },
                        s.batteryPctPerHour?.let { "battery %.0f %%/h".format(it) }
                    ).joinToString(" · ")
                    if (perHour.isNotEmpty()) Text(perHour, color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono)
                    checks[s.id]?.let { Text(it, color = if (it.startsWith("OK")) Av.green else Av.amber, fontSize = AvType.base) }
                    if (!live) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AvButton("CHECK", enabled = busy == null) {
                                busy = s.id
                                scope.launch {
                                    val r = withContext(Dispatchers.IO) { flight.recorder.verify(s.dir) }
                                    checks[s.id] = (if (r.ok) "OK: " else "PROBLEM: ") + r.summary
                                    busy = null
                                }
                            }
                            AvButton("SHARE", color = Av.green, enabled = busy == null) {
                                busy = s.id
                                scope.launch {
                                    val zip = withContext(Dispatchers.IO) {
                                        runCatching { flight.recorder.exportZip(s.dir, File(ctx.cacheDir, "exports")) }.getOrNull()
                                    }
                                    busy = null
                                    if (zip == null) { checks[s.id] = "PROBLEM: could not make the zip. Is the storage full?"; return@launch }
                                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", zip)
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/zip"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_SUBJECT, "Virtual Cockpit flight ${s.id}")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    ctx.startActivity(Intent.createChooser(send, "Share flight recording"))
                                }
                            }
                        }
                    }
                    if (busy == s.id) Text("Working…", color = Av.dim, fontSize = AvType.base)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
