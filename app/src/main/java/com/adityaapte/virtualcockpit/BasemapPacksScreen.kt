package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Settings › Offline maps: download, update and delete the Protomaps basemap packs. */
@Composable
fun BasemapPacksScreen(onClose: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val states = remember { mutableStateMapOf<String, BasemapPacks.State>() }
    var tick by remember { mutableStateOf(0) }
    var enabled by remember { mutableStateOf(BasemapPacks.enabled(ctx)) }
    var freeBytes by remember { mutableStateOf(BasemapPacks.freeBytes(ctx)) }
    val scope = rememberCoroutineScope()
    var importMsg by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        importMsg = "Checking the file…"
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    BasemapPacks.importFrom(ctx, uri) { done, total ->
                        importMsg = "Copying ${"%,d".format(done / 1_000_000)}" + (if (total > 0) " of ${"%,d".format(total / 1_000_000)}" else "") + " MB…"
                    }
                }
            }
            importing = false
            importMsg = r.fold({ "Installed ${it.name} from the file (verified)." }, { "Import failed: ${it.message}" })
            tick++
        }
    }

    LaunchedEffect(tick) {
        while (true) {
            val s = withContext(Dispatchers.IO) { BasemapPacks.PACKS.associate { it.id to BasemapPacks.state(ctx, it) } }
            states.putAll(s)
            freeBytes = withContext(Dispatchers.IO) { BasemapPacks.freeBytes(ctx) }
            delay(if (s.values.any { it is BasemapPacks.State.Downloading }) 1000 else 4000)
        }
    }

    Column(
        modifier.fillMaxSize().background(Av.bg).verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AvButton("‹ SETTINGS", onClick = onClose)
                Text("OFFLINE MAPS", color = Av.text, fontSize = AvType.heading2, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
            }
            Text(
                "Download a region once on Wi-Fi. The map then works with no network at all, including airplane mode. " +
                    "Each pack is a single file on this phone. Install World overview too, so the map is never blank outside a region.",
                color = Av.dim, fontSize = AvType.lg, lineHeight = AvType.heading2
            )
            Column(
                Modifier.fillMaxWidth().background(Av.panel, RoundedCornerShape(8.dp)).border(1.dp, Av.line, RoundedCornerShape(8.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("INSTALL FROM A FILE (NO DOWNLOAD)", color = Av.cyan, fontSize = AvType.lg, fontWeight = FontWeight.Bold, fontFamily = Av.mono)
                Text(
                    "Already have a pack file (india.pmtiles, world-low.pmtiles, us-northeast.pmtiles), e.g. copied from a PC to Download? " +
                        "Pick it here: it is checked, copied in and verified in about a minute.",
                    color = Av.dim, fontSize = AvType.base, lineHeight = AvType.xxl
                )
                AvButton(if (importing) "IMPORTING…" else "IMPORT PACK FILE", enabled = !importing) { picker.launch(arrayOf("*/*")) }
                importMsg?.let { Text(it, color = if (it.startsWith("Import failed")) Av.amber else Av.green, fontSize = AvType.base, fontFamily = Av.mono) }
                Text(
                    "From a PC with adb, copy straight into place (no import step):\nadb push india.pmtiles ${BasemapPacks.dir(ctx).absolutePath.replace("/storage/emulated/0", "/sdcard")}/",
                    color = Av.dim, fontSize = AvType.md, fontFamily = Av.mono, lineHeight = AvType.xl2
                )
                Text(
                    "Packs stay on the phone through app updates. A pack that is present and complete is never downloaded again.",
                    color = Av.dim, fontSize = AvType.md, lineHeight = AvType.xl2
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Use offline basemap", color = Av.text, fontSize = AvType.xl, modifier = Modifier.weight(1f))
                AvButton(if (enabled) "ON" else "OFF", selected = enabled) {
                    enabled = !enabled; BasemapPacks.setEnabled(ctx, enabled)
                }
            }
            BasemapPacks.PACKS.forEach { p ->
                val st = states[p.id]
                Column(
                    Modifier.fillMaxWidth().background(Av.panel, RoundedCornerShape(8.dp)).border(1.dp, Av.line, RoundedCornerShape(8.dp)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(p.name, color = Av.cyan, fontSize = AvType.xl2, fontWeight = FontWeight.Bold)
                    when (st) {
                        is BasemapPacks.State.Installed -> Text("Installed · verified complete · ${"%,d".format(st.bytes / 1_000_000)} MB", color = Av.green, fontSize = AvType.lg)
                        is BasemapPacks.State.Downloading -> {
                            val frac = if (st.total > 0) st.done.toFloat() / st.total else 0f
                            LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth(), color = Av.cyan, trackColor = Av.line)
                            Text(
                                "${"%,d".format(st.done / 1_000_000)} of ${if (st.total > 0) "%,d".format(st.total / 1_000_000) else "?"} MB" +
                                    (st.reason?.let { " · $it" } ?: ""),
                                color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono
                            )
                        }
                        is BasemapPacks.State.Failed -> Text(st.reason, color = Av.amber, fontSize = AvType.base)
                        else -> {
                            val needed = p.approxMb * 1_000_000L + 300_000_000L
                            Text(
                                "Size ${"%,d".format(p.approxMb)} MB · free on phone ${"%.1f".format(freeBytes / 1e9)} GB" +
                                    if (freeBytes < needed) " · not enough space" else "",
                                color = if (freeBytes < needed) Av.red else Av.dim, fontSize = AvType.base
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (st) {
                            is BasemapPacks.State.Downloading ->
                                AvButton("CANCEL", color = Av.red) { BasemapPacks.cancel(ctx, p); tick++ }
                            is BasemapPacks.State.Installed -> {
                                AvButton("UPDATE") { BasemapPacks.startDownload(ctx, p); tick++ }
                                AvButton("DELETE", color = Av.red) { BasemapPacks.delete(ctx, p); tick++ }
                            }
                            else -> {
                                // Room for the pack plus a margin, so the phone is never filled to the brim.
                                val needed = p.approxMb * 1_000_000L + 300_000_000L
                                val enough = freeBytes >= needed
                                AvButton("DOWNLOAD (WI-FI)", enabled = enough) { BasemapPacks.startDownload(ctx, p, wifiOnly = true); tick++ }
                                // Mobile data only for the small overview pack.
                                if (p.approxMb < 100) AvButton("USE MOBILE DATA", color = Av.amber, enabled = enough) {
                                    BasemapPacks.startDownload(ctx, p, wifiOnly = false); tick++
                                }
                            }
                        }
                    }
                }
            }
            Text(
                "Map data © OpenStreetMap contributors (ODbL), packaged with Protomaps. A region you have not downloaded shows " +
                    "only the World overview. Reopen the Map tab after installing a pack.",
                color = Av.dim, fontSize = AvType.base, lineHeight = AvType.xxl
            )
        }
    }
}
