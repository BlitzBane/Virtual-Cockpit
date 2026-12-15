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
        if (shell == null && i.getStringExtra("vc_demo") == null && i.getStringExtra("vc_pane") == null) return
        val p = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_NOTICE_ACCEPTED, true)
        i.getStringExtra("vc_cam")?.let { p.putString("spot_cam", it) }
        p.commit()
        if (shell != null) UiShell.setGlassDeck(ctx, shell == "glass")
        pane = i.getStringExtra("vc_pane")
        deck = i.getStringExtra("vc_deck")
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
