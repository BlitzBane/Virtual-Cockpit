package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The departure and the arrival procedure picked on FMS › PROC: at most one of each. A pick is a
 * published FAA procedure (SID, STAR or approach, from CIFP) or a typical as-flown track (adsb.lol).
 * Its points are spliced into the active route (DirectToPlan.sid / .star), so the magenta line,
 * DTG, PROG and the HSI inset follow it. Saved per airport and side ("DEP:VOMM", "ARR:KJFK"), so a
 * saved flight gets its picks back.
 */
object ProcSelection {
    data class Sel(
        val side: String,          // DEP or ARR
        val source: String,        // CIFP or TYP
        val airport: String,
        val label: String,
        val pts: List<Waypoint>,
        /** Map labels, one per point (altitude constraint or typical altitude; blank = none). */
        val marks: List<String>,
        // CIFP only: to list the legs again.
        val kind: Char = ' ', val ident: String = "", val transition: String = "",
    )

    val dep = MutableStateFlow<Sel?>(null)
    val arr = MutableStateFlow<Sel?>(null)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("proc_sel", Context.MODE_PRIVATE)

    /** Loads the saved picks for this departure and destination (POS or null clears that side). */
    fun load(ctx: Context, from: String?, to: String?) {
        dep.value = from?.takeIf { it != "POS" }?.let { read(ctx, "DEP:$it") }
        arr.value = to?.let { read(ctx, "ARR:$it") }
    }

    fun set(ctx: Context, side: String, airport: String, sel: Sel?) {
        val key = "$side:$airport"
        prefs(ctx).edit().apply { if (sel == null) remove(key) else putString(key, write(sel)) }.apply()
        if (side == "DEP") dep.value = sel else arr.value = sel
    }

    fun fromCifp(side: String, p: com.adityaapte.virtualcockpit.navmath.Arinc424.Procedure,
                 fixes: Map<String, com.adityaapte.virtualcockpit.navmath.Arinc424.Fix>): Sel? {
        val legs = p.legs.mapNotNull { l -> l.fix?.let { fixes[it] }?.let { it to l } }
            .filter { (f, _) -> !f.ident.startsWith("RW") }     // the runway threshold is the airport end of the route
            .fold(mutableListOf<Pair<com.adityaapte.virtualcockpit.navmath.Arinc424.Fix, com.adityaapte.virtualcockpit.navmath.Arinc424.Leg>>()) { acc, x ->
                if (acc.lastOrNull()?.first?.ident != x.first.ident) acc += x; acc
            }
        if (legs.isEmpty()) return null
        return Sel(side, "CIFP", p.airport, "${p.kindName} ${p.label}",
            legs.map { (f, _) -> Waypoint(f.ident, p.ident, f.lat, f.lon) },
            legs.map { (_, l) -> com.adityaapte.virtualcockpit.navmath.Arinc424.altText(l) ?: "" },
            p.kind, p.ident, p.transition)
    }

    fun fromTypical(t: AdsbStore.Typical): Sel {
        val side = if (t.kind == "DEP") "DEP" else "ARR"
        // Thin the track to ~1 point per few NM for the route; altitude marks every 6th point.
        val step = (t.pts.size / 20).coerceAtLeast(1)
        val kept = t.pts.filterIndexed { i, _ -> i % step == 0 || i == t.pts.lastIndex }
        val tag = if (side == "DEP") "TD" else "TA"
        return Sel(side, "TYP", t.airport, "Typical ${t.label} · ${t.n} flights",
            kept.mapIndexed { i, (la, lo, _) -> Waypoint("%s%02d".format(tag, i + 1), "DCT", la, lo) },
            kept.mapIndexed { i, p -> if (i % 4 == 3) (if (p.third >= 10000) "FL%03d".format(p.third / 100) else "${(p.third / 100) * 100}") else "" },
            ident = typicalId(t))
    }

    /** Unique id of a typical track (two tracks can share runway and direction). */
    fun typicalId(t: AdsbStore.Typical): String {
        val first = t.pts.firstOrNull(); val last = t.pts.lastOrNull()
        return "${t.airport}|${t.kind}|${t.rwy}|${t.dir}|${t.n}|${t.pts.size}|${first?.first}|${last?.second}"
    }

    private fun write(s: Sel) = JSONObject()
        .put("side", s.side).put("source", s.source).put("airport", s.airport).put("label", s.label)
        .put("kind", s.kind.toString()).put("ident", s.ident).put("transition", s.transition)
        .put("pts", JSONArray().apply { s.pts.forEach { put(JSONArray().put(it.ident).put(it.name).put(it.lat).put(it.lon)) } })
        .put("marks", JSONArray(s.marks))
        .toString()

    private fun read(ctx: Context, key: String): Sel? = runCatching {
        val o = JSONObject(prefs(ctx).getString(key, null) ?: return null)
        val a = o.getJSONArray("pts"); val m = o.getJSONArray("marks")
        Sel(o.getString("side"), o.getString("source"), o.getString("airport"), o.getString("label"),
            List(a.length()) { i -> a.getJSONArray(i).let { Waypoint(it.getString(0), it.getString(1), it.getDouble(2), it.getDouble(3)) } },
            List(m.length()) { m.getString(it) },
            o.optString("kind", " ").firstOrNull() ?: ' ', o.optString("ident"), o.optString("transition"))
    }.getOrNull()
}
