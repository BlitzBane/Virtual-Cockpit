package com.adityaapte.virtualcockpit

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.launch

/**
 * Debug-build-only launch extras for the CI emulator smoke test (tools/smoke). Release builds ignore them.
 *   vc_shell=glass|std   vc_pane=<CoverPane/MfdPane name, e.g. GROUND, CHARTS, MAP>   vc_deck=<HUD|MAP|SPOT|TAXI>
 *   vc_demo=air|ground|takeoff|scenic|landing (the last three at vc_icao, default VOMM; ground also takes vc_lat, vc_lon, vc_hdg, vc_elev)   vc_cam=<CHASE|WING|TOWER|TOP>
 *   vc_hudpfd=1 (HUD deck shows the PFD)   vc_full=1|2 (unfolded: left or right deck full screen)
 *   vc_update=available|downloading|ready (previews the update banner; Play never offers updates to the test package)
 * The safety notice is accepted so the screens under test are visible.
 */
object TestHooks {
    @Volatile var pane: String? = null; private set
    @Volatile var deck: String? = null; private set
    @Volatile var lens: String? = null; private set
    @Volatile var brief: String? = null; private set
    /** vc_sheet=Scenery|Settings|…: Glass Deck opens with that drawer sheet (by DrawerTile label). */
    @Volatile var sheet: String? = null; private set

    fun apply(ctx: Context, i: Intent?) {
        if (!BuildConfig.DEBUG || i == null) return
        val shell = i.getStringExtra("vc_shell")
        if (shell == null && i.getStringExtra("vc_demo") == null && i.getStringExtra("vc_pane") == null && i.getStringExtra("vc_fetch") == null) return
        val p = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_NOTICE_ACCEPTED, true)
        i.getStringExtra("vc_cam")?.let { p.putString("spot_cam", it) }
        // vc_hudpfd=1|0: Glass HUD deck shows the PFD instead of the HUD. vc_full=0|1|2: unfolded split, left or right full.
        p.putBoolean("hud_pfd", i.getStringExtra("vc_hudpfd") == "1")
        p.putInt("dual_full", i.getStringExtra("vc_full")?.toIntOrNull() ?: 0)
        // vc_quad=1: unfolded quad split (4 panes), none full screen.
        p.putBoolean("deck_quad", i.getStringExtra("vc_quad") == "1"); p.putInt("quad_full", -1)
        p.commit()
        if (shell != null) UiShell.setGlassDeck(ctx, shell == "glass")
        i.getStringExtra("vc_update")?.let { AppUpdates.preview(it) }
        pane = i.getStringExtra("vc_pane")
        deck = i.getStringExtra("vc_deck")
        // vc_lens=BRIEF|LOGBOOK: Glass Deck opens on that lens. vc_plans=clear wipes saved flights; vc_plan=A,lat,lon,B,lat,lon adds one.
        lens = i.getStringExtra("vc_lens")
        brief = i.getStringExtra("vc_brief") // SETUP | FLIGHT | LIBRARY
        sheet = i.getStringExtra("vc_sheet")
        if (i.getStringExtra("vc_plans") == "clear") FlightPlanStore.all(ctx).forEach { FlightPlanStore.delete(ctx, it.id) }
        i.getStringExtra("vc_plan")?.split(",")?.takeIf { it.size == 6 }?.let { v ->
            val a = com.adityaapte.virtualcockpit.flightdata.Waypoint(v[0], v[0], v[1].toDouble(), v[2].toDouble())
            val b = com.adityaapte.virtualcockpit.flightdata.Waypoint(v[3], v[3], v[4].toDouble(), v[5].toDouble())
            val plan = FlightPlanStore.add(ctx, FlightPlan(FlightPlanStore.newId(), a, b, flight = "6E 2098", date = "2026-12-20", seat = "14A"))
            ctx.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE).edit().putString("plan_selected", plan.id).commit()
        }
        // vc_fetch=ICAO,lat,lon: the airport's taxi map (Overpass) and AD 2 for TAXI/CHARTS on the emulator.
        i.getStringExtra("vc_fetch")?.split(",")?.takeIf { it.size == 3 }?.let { (icao, la, lo) ->
            val app = ctx.applicationContext
            Thread {
                runCatching { GroundStore.fetch(app, icao, la.toDouble(), lo.toDouble()) }.onFailure { android.util.Log.i("VCSmoke", "fetch ground $icao failed: $it") }
                runCatching { AipStore.ensure(app, icao) }.onFailure { android.util.Log.i("VCSmoke", "fetch aip $icao failed: $it") }
                android.util.Log.i("VCSmoke", "fetch $icao ground=${GroundStore.has(app, icao)}")
            }.start()
        }
        val flight = (ctx.applicationContext as VirtualCockpitApp).flight
        when (i.getStringExtra("vc_demo")) {
            "air" -> flight.startDemo()
            // The three demos at vc_icao (default VOMM), on its taxi data when vc_fetch saved it.
            "takeoff", "scenic", "landing" -> {
                val kind = when (i.getStringExtra("vc_demo")) { "takeoff" -> GroundDemo.Kind.DEPARTURE; "scenic" -> GroundDemo.Kind.SCENIC; else -> GroundDemo.Kind.ARRIVAL }
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                    val msg = GroundDemo.startFlight(ctx.applicationContext, flight, flight.nav.value, kind, i.getStringExtra("vc_icao") ?: "VOMM")
                    android.util.Log.i("VCSmoke", "demo start: $msg")
                }
            }
            "ground" -> flight.startGroundDemo(
                i.getStringExtra("vc_lat")?.toDoubleOrNull() ?: 12.9945,
                i.getStringExtra("vc_lon")?.toDoubleOrNull() ?: 80.1709,
                i.getStringExtra("vc_elev")?.toDoubleOrNull() ?: 16.0,
                i.getStringExtra("vc_hdg")?.toDoubleOrNull() ?: 67.0,
            )
        }
    }
}

/** Debug: compositions per name, logged (VCSmoke) every 3 s. Call from a composable body: `Recomp.hit("charts")`. */
object Recomp {
    private val counts = HashMap<String, Int>()
    private var last = 0L
    fun hit(name: String) {
        if (!BuildConfig.DEBUG) return
        counts[name] = (counts[name] ?: 0) + 1
        val now = System.nanoTime()
        if (last == 0L) last = now
        if (now - last > 3_000_000_000L) {
            android.util.Log.i("VCSmoke", "recompositions/3s " + counts.entries.joinToString { "${it.key}=${it.value}" })
            counts.clear(); last = now
        }
    }
}

/**
 * The nav state for the UI, at most every [periodMs] (latest value, no added delay). The source publishes on every
 * sensor and GPS event (12-30+ a second), and each publish recomposed the whole screen: on CHARTS composition cost
 * more than drawing (smoke build 239: ui 9.3 ms vs draw 5.7 ms a frame). Motion stays smooth because the moving
 * displays interpolate per frame (NavSmoother).
 */
@androidx.compose.runtime.Composable
fun com.adityaapte.virtualcockpit.flightdata.FlightDataSource.navForUi(periodMs: Long = 66L): androidx.compose.runtime.State<com.adityaapte.virtualcockpit.flightdata.NavData> {
    // Published on shared frame-clock slots (UiClock), so the 15 Hz recomposition lands in the same vsync as the
    // 30 Hz redraws instead of adding frames of its own (Fold trace build 248: 47 UI frames/s for 30 Hz content).
    val st = androidx.compose.runtime.remember(this) { androidx.compose.runtime.mutableStateOf(nav.value) }
    androidx.compose.runtime.LaunchedEffect(this, periodMs) {
        var lastSlot = -1L
        while (true) {
            val frameNs = androidx.compose.runtime.withFrameNanos { it }
            val slot = UiClock.slot(frameNs, periodMs)
            if (slot == lastSlot) continue
            lastSlot = slot
            val v = nav.value
            if (v !== st.value) st.value = v
        }
    }
    return st
}
