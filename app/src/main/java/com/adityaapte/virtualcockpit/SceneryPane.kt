package com.adityaapte.virtualcockpit

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** 3D lighting choice shared by every spot view and the Scenery settings (ui_prefs "spot_light"). */
object SpotLight {
    private var flow: MutableStateFlow<SpotView.Light>? = null
    fun state(ctx: Context): StateFlow<SpotView.Light> = flow ?: MutableStateFlow(
        runCatching { SpotView.Light.valueOf(prefs(ctx).getString("spot_light", "AUTO")!!) }.getOrDefault(SpotView.Light.AUTO)
    ).also { flow = it }
    fun set(ctx: Context, l: SpotView.Light) {
        (state(ctx) as MutableStateFlow).value = l
        prefs(ctx).edit().putString("spot_light", l.name).apply()
    }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
}

/**
 * Scenery settings only (Glass Deck menu "Scenery" used to open the whole Settings page): 3D lighting,
 * the aircraft model, and the satellite imagery saved on the phone.
 */
@Composable
fun SceneryPane(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val light by SpotLight.state(ctx).collectAsState()
    val ac by AircraftType.code.collectAsState()
    var cacheMb by remember { mutableStateOf<Double?>(null) }
    var refresh by remember { mutableStateOf(0) }
    LaunchedEffect(refresh) {
        cacheMb = withContext(Dispatchers.IO) {
            listOf("sat", "sat-hi").sumOf { d -> java.io.File(ctx.filesDir, d).walkTopDown().filter { it.isFile }.sumOf { it.length() } } / 1e6
        }
    }
    Column(modifier.fillMaxSize().background(Av.bg).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AvCard(title = "3D LIGHTING", subtitle = "AUTO follows the real sun at the aircraft.") {
            AvSegmented(listOf(SpotView.Light.AUTO to "AUTO", SpotView.Light.DAY to "DAY", SpotView.Light.NIGHT to "NIGHT"), light) { SpotLight.set(ctx, it) }
        }
        AvCard(title = "AIRCRAFT MODEL", subtitle = "Also set per flight on PLAN.") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val cur = (ac ?: AircraftType.get(ctx))?.let { SpotView.shapeFor(it) }
                AircraftType.CHOICES.forEach { (code, label) ->
                    val on = cur == SpotView.shapeFor(code)
                    AvChip(label, selected = on) { AircraftType.set(ctx, if (on) null else code) }
                }
            }
        }
        AvCard(title = "SATELLITE IMAGERY", subtitle = "Sentinel-2 cells saved for the 3D view (the Flight Pack fetches them along the route).") {
            Text(cacheMb?.let { "%.0f MB on this phone".format(it) } ?: "…", color = Av.text, style = AvType.telemetrySmall)
            AvButton("CLEAR IMAGERY", color = Av.red) {
                listOf("sat", "sat-hi").forEach { java.io.File(ctx.filesDir, it).deleteRecursively() }
                refresh++
            }
        }
    }
}
