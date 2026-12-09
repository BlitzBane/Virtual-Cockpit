package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.flightdata.NavData

/**
 * G1000-style relative terrain colours from the Flight Pack's terrain samples (Copernicus DEM via
 * Open-Meteo, saved on the phone, so it works in airplane mode). Red: terrain above or within 100 ft
 * below the aircraft. Amber: 100 to 1,000 ft below. Clear: more than 1,000 ft below.
 * Only while airborne (above 50 kt or demo), since on the ground everything nearby is "close".
 * Covers the route corridor (8 NM either side). Not TAWS, not for navigation.
 */
object TerrainAwareness {
    const val RED = 2
    const val AMBER = 1
    const val CLEAR = 0

    fun level(terrainFt: Int, aircraftFt: Double): Int = when {
        terrainFt > aircraftFt - 100 -> RED
        terrainFt > aircraftFt - 1000 -> AMBER
        else -> CLEAR
    }

    fun airborne(nav: NavData) = nav.isDemo || (nav.groundSpeedKt ?: 0.0) > 50.0

    /** The saved plan matching the active route, if any. */
    fun planFor(ctx: Context, nav: NavData): FlightPlan? {
        val dt = nav.directTo
        return FlightPlanStore.all(ctx).firstOrNull { it.to.ident == dt.to?.ident && (it.from.ident == dt.from?.ident || dt.from?.ident == "POS") }
            ?: FlightPlanStore.all(ctx).firstOrNull { it.id == ctx.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE).getString("plan_selected", null) }
    }

    @Volatile private var cacheKey: String? = null
    @Volatile private var cachePts: List<Triple<Double, Double, Int>> = emptyList()

    /** Terrain samples for the active plan (read once per plan/file change). */
    fun points(ctx: Context, nav: NavData): List<Triple<Double, Double, Int>> {
        val p = planFor(ctx, nav) ?: return emptyList()
        val f = java.io.File(java.io.File(ctx.filesDir, "terrain"), "${p.id}.json")
        val key = "${p.id}:${f.lastModified()}"
        if (key != cacheKey) {
            cachePts = TerrainStore.load(ctx, p.id)?.points.orEmpty()
            cacheKey = key
        }
        return cachePts
    }
}
