package com.adityaapte.virtualcockpit

import android.content.Context
import android.content.Intent

/**
 * Debug-build-only launch extras for the CI emulator smoke test (tools/smoke). Release builds ignore them.
 *   vc_shell=glass|std   vc_pane=<CoverPane/MfdPane name, e.g. GROUND, CHARTS, MAP>   vc_deck=<HUD|MAP|SPOT|TAXI>
 *   vc_demo=air|ground (ground also takes vc_lat, vc_lon, vc_hdg, vc_elev)   vc_cam=<CHASE|WING|TOWER|TOP>
 * The safety notice is accepted so the screens under test are visible.
 */
object TestHooks {
    @Volatile var pane: String? = null; private set
    @Volatile var deck: String? = null; private set

    fun apply(ctx: Context, i: Intent?) {
        if (!BuildConfig.DEBUG || i == null) return
        val shell = i.getStringExtra("vc_shell")
        if (shell == null && i.getStringExtra("vc_demo") == null && i.getStringExtra("vc_pane") == null && i.getStringExtra("vc_fetch") == null) return
        val p = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_NOTICE_ACCEPTED, true)
        i.getStringExtra("vc_cam")?.let { p.putString("spot_cam", it) }
        p.commit()
        if (shell != null) UiShell.setGlassDeck(ctx, shell == "glass")
        pane = i.getStringExtra("vc_pane")
        deck = i.getStringExtra("vc_deck")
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
