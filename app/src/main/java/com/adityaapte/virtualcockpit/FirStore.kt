package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.Region
import org.json.JSONArray
import org.json.JSONObject

/**
 * FIR boundaries bundled from the VAT-Spy data project (CC BY-SA 4.0): community-maintained for
 * flight simulation, close to the real FIRs but not authoritative. Offline.
 */
object FirStore {
    const val ASSET = "fir/fir.geojson"
    @Volatile private var regions: List<Region>? = null

    fun available(ctx: Context) = runCatching { ctx.assets.open(ASSET).close(); true }.getOrDefault(false)

    /** Parsed boundaries (first call reads ~0.5 MB; call off the main thread). */
    fun all(ctx: Context): List<Region> = regions ?: synchronized(this) {
        regions ?: runCatching {
            val fc = JSONObject(ctx.assets.open(ASSET).bufferedReader().readText())
            val feats = fc.getJSONArray("features")
            List(feats.length()) { i ->
                val f = feats.getJSONObject(i)
                val p = f.getJSONObject("properties"); val g = f.getJSONObject("geometry")
                val c = g.getJSONArray("coordinates")
                fun ring(a: JSONArray) = DoubleArray(a.length() * 2) { k -> a.getJSONArray(k / 2).getDouble(k % 2) }
                fun poly(a: JSONArray) = List(a.length()) { ring(a.getJSONArray(it)) }
                val polys = if (g.getString("type") == "Polygon") listOf(poly(c)) else List(c.length()) { poly(c.getJSONArray(it)) }
                Region(p.getString("id"), p.optString("name", p.getString("id")), polys)
            // Unnamed VAT-Spy helper shapes have numeric ids (e.g. "4457"): not FIRs, so the real FIR under them wins.
            }.filter { r -> r.id.any(Char::isLetter) }
        }.getOrDefault(emptyList()).also { regions = it }
    }
}
