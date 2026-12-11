package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.LiveFix
import com.adityaapte.virtualcockpit.navmath.distanceNm
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Opens the tracker sheet from anywhere (the ≡ controls tile, Settings). */
object TrackerUi { val open = MutableStateFlow(false) }

/**
 * Flight tracker sheet: search a flight (number, callsign, registration, hex) or list the aircraft
 * nearby, pick one, and the instruments follow it live. While tracking it shows the data age, the
 * free-tier request count and STOP.
 */
@Composable
fun TrackerSheet(nav: NavData, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by LiveTrackStore.state.collectAsState()
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<LiveTrackStore.Search?>(null) }
    var showKey by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf(LiveTrackStore.apiKey(ctx).orEmpty()) }
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { now = android.os.SystemClock.elapsedRealtime(); delay(1000) } }
    val online = remember(now / 5000) { LiveTrackStore.online(ctx) }
    // Where "NEARBY" looks: the tracked aircraft, else this phone, else the route's airports.
    val here: Pair<Double, Double>? = nav.lat?.let { la -> nav.lon?.let { lo -> la to lo } }
        ?: nav.directTo.from?.let { it.lat to it.lon } ?: nav.directTo.to?.let { it.lat to it.lon }

    fun ask(block: suspend () -> LiveTrackStore.Search) {
        busy = true; result = null
        scope.launch { result = block(); busy = false }
    }

    Box(
        Modifier.fillMaxSize().background(AvViz.scrim70).pointerInput(Unit) { detectTapGestures { onDismiss() } },
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 640.dp)
                .background(Av.panel, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .border(1.dp, Av.line, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("FLIGHT TRACKER", color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono, modifier = Modifier.weight(1f))
                Text("✕", color = Av.text, fontSize = AvType.heading2, modifier = Modifier.clickable(onClick = onDismiss).padding(6.dp))
            }
            if (st.tracking) {
                val f = st.lastFix
                val age = nav.live?.ageS
                Text(listOfNotNull(st.label, f?.type, f?.reg).joinToString(" · "), color = Av.green, fontSize = AvType.telemetryXl,
                    fontFamily = Av.mono, fontWeight = FontWeight.Bold)
                Text(st.route?.let { "$it (route from crowd-sourced data, may be out of date)" } ?: "Route unknown: shown without a flight plan.",
                    color = if (st.route != null) Av.magenta else Av.dim, fontSize = AvType.base)
                Text(
                    "Data " + (age?.let { "%.0f s old".format(it) } ?: "--") +
                        (if (nav.live?.stale == true) " · STALE, dead-reckoning" else "") +
                        " · next in ${((st.nextPollMs - now) / 1000).coerceAtLeast(0)} s",
                    color = if (nav.live?.stale == true) Av.amber else Av.text, fontSize = AvType.lg, fontFamily = Av.mono
                )
                st.error?.let { Text(it, color = Av.amber, fontSize = AvType.base) }
                Text(
                    "Roll, IAS, Mach and selected altitude show only where radar asks the aircraft for them " +
                        "(Europe, India, Asia; not the US). Otherwise bank and pitch are worked out from the flight path.",
                    color = Av.dim, fontSize = AvType.md
                )
                AvButton("STOP TRACKING", color = Av.amber) { LiveTrackStore.stop(ctx); onDismiss() }
            } else {
                if (!online) Text("No internet. The tracker needs a connection (Wi-Fi or mobile data); everything else works offline.",
                    color = Av.amber, fontSize = AvType.base)
                OutlinedTextField(
                    value = query, onValueChange = { query = it.uppercase().take(10) }, singleLine = true,
                    placeholder = { Text("Flight, callsign, VT-ABC or hex", color = Av.dim, fontSize = AvType.lg) },
                    textStyle = androidx.compose.ui.text.TextStyle(color = Av.cyan, fontSize = AvType.xxl, fontFamily = Av.mono),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank() && online) ask { LiveTrackStore.search(ctx, query) } }),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AvButton("FIND", enabled = online && !busy && query.isNotBlank(), color = Av.green, modifier = Modifier.weight(1f)) {
                        ask { LiveTrackStore.search(ctx, query) }
                    }
                    AvButton("NEARBY", enabled = online && !busy && here != null, modifier = Modifier.weight(1f)) {
                        val (la, lo) = here!!
                        ask { LiveTrackStore.nearby(ctx, la, lo) }
                    }
                }
                if (busy) Text("Asking adsb.lol…", color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono)
                when (val r = result) {
                    is LiveTrackStore.Search.Failed -> Text(r.message, color = Av.amber, fontSize = AvType.base)
                    is LiveTrackStore.Search.Found -> LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(r.aircraft, key = { it.hex }) { a ->
                            AircraftRow(a, here) { LiveTrackStore.start(ctx, a); onDismiss() }
                        }
                    }
                    null -> {}
                }
            }
            val used = st.requestsToday.coerceAtLeast(LiveTrackStore.requestsToday(ctx))
            Text(
                "Requests today: $used" + (if (LiveTrackStore.apiKey(ctx) == null) " of about ${LiveTrackStore.FREE_PER_DAY} free per network address" else " (personal key)") +
                    " · ${LiveTrackStore.ATTRIBUTION}. For following flights, not for navigation.",
                color = Av.dim, fontSize = AvType.sm
            )
            Text(if (showKey) "HIDE PERSONAL KEY" else "PERSONAL ADSB.LOL KEY (OPTIONAL) ›", color = Av.cyan, fontSize = AvType.md, fontFamily = Av.mono,
                modifier = Modifier.clickable { showKey = !showKey }.padding(vertical = 4.dp))
            if (showKey) {
                Text("A free key from adsb.lol raises the daily limit (useful on mobile data, where many users share one address).",
                    color = Av.dim, fontSize = AvType.md)
                OutlinedTextField(
                    value = key, onValueChange = { key = it.trim().take(80) }, singleLine = true,
                    placeholder = { Text("x-api-key", color = Av.dim, fontSize = AvType.lg) },
                    textStyle = androidx.compose.ui.text.TextStyle(color = Av.text, fontSize = AvType.lg, fontFamily = Av.mono),
                    modifier = Modifier.fillMaxWidth()
                )
                AvButton("SAVE KEY") { LiveTrackStore.setApiKey(ctx, key.ifBlank { null }); showKey = false }
            }
        }
    }
}

@Composable
private fun AircraftRow(a: LiveFix, here: Pair<Double, Double>?, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onPick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(a.callsign ?: a.reg ?: a.hex.uppercase(), color = if (a.onGround) Av.dim else Av.green, fontSize = AvType.xl2,
                fontFamily = Av.mono, fontWeight = FontWeight.Bold)
            Text(listOfNotNull(a.type, a.reg, a.desc).joinToString(" · ").ifEmpty { a.hex.uppercase() }, color = Av.dim, fontSize = AvType.md, maxLines = 1)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                if (a.onGround) "GROUND" else a.altBaroFt?.let { if (it >= 10_000) "FL%03d".format((it / 100).roundToInt()) else "%,d ft".format(it.roundToInt()) } ?: "--",
                color = Av.text, fontSize = AvType.lg, fontFamily = Av.mono
            )
            Text(
                listOfNotNull(a.gsKt?.let { "${it.roundToInt()} kt" },
                    here?.let { (la, lo) -> "${distanceNm(la, lo, a.lat, a.lon).roundToInt()} NM" }).joinToString(" · "),
                color = Av.dim, fontSize = AvType.md, fontFamily = Av.mono
            )
        }
        Text("›", color = Av.cyan, fontSize = AvType.heading2)
    }
}
