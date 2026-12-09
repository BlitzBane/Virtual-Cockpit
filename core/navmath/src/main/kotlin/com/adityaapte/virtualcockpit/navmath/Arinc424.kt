package com.adityaapte.virtualcockpit.navmath

/**
 * Minimal ARINC 424 reader for the FAA CIFP (public domain): fixes (enroute and terminal
 * waypoints, VHF/NDB navaids, runways, airport reference) and terminal procedures
 * (SID = PD, STAR = PE, approach = PF) as fix sequences with altitude constraints.
 */
object Arinc424 {
    data class Fix(val ident: String, val region: String, val lat: Double, val lon: Double, val airport: String?)
    data class Leg(val seq: Int, val fix: String?, val pathTerm: String, val altDesc: Char, val alt1: String, val alt2: String, val courseDeg: Double?)
    data class Procedure(val airport: String, val kind: Char, val ident: String, val routeType: Char, val transition: String, val legs: List<Leg>) {
        val kindName get() = when (kind) { 'D' -> "SID"; 'E' -> "STAR"; else -> "IAP" }
        /** "ALL", runway "RW04L" or an enroute transition fix. */
        val label get() = if (transition.isBlank()) ident else "$ident.$transition"
    }

    private fun col(l: String, a: Int, b: Int) = if (l.length >= b) l.substring(a - 1, b) else ""

    /** "N40372318" / "W073470505" -> degrees. */
    fun coord(s: String): Double? {
        if (s.length < 9) return null
        val h = s[0]
        val degLen = if (h == 'N' || h == 'S') 2 else 3
        val d = s.substring(1, 1 + degLen).toIntOrNull() ?: return null
        val m = s.substring(1 + degLen, 3 + degLen).toIntOrNull() ?: return null
        val sec = s.substring(3 + degLen).toIntOrNull()?.div(100.0) ?: return null
        val v = d + m / 60.0 + sec / 3600.0
        return if (h == 'S' || h == 'W') -v else v
    }

    fun parseFix(l: String): Fix? {
        if (l.length < 51 || l[0] != 'S') return null
        val sec = l[4]; val sub = l[5]; val apSub = l[12]
        val (ident, region, airport) = when {
            sec == 'E' && sub == 'A' -> Triple(col(l, 14, 18), col(l, 20, 21), null)
            sec == 'D' && (sub == ' ' || sub == 'B') -> Triple(col(l, 14, 17), col(l, 20, 21), col(l, 7, 10).trim().ifBlank { null })
            sec == 'P' && apSub in "CGAN" -> Triple(if (apSub == 'A') col(l, 7, 10) else col(l, 14, 18), col(l, 20, 21), col(l, 7, 10))
            else -> return null
        }
        var lat = coord(col(l, 33, 41)); var lon = coord(col(l, 42, 51))
        // DME-only navaids carry their position in the DME fields.
        if ((lat == null || lon == null) && sec == 'D') { lat = coord(col(l, 56, 64)); lon = coord(col(l, 65, 74)) }
        if (lat == null || lon == null) return null
        return Fix(ident.trim(), region.trim(), lat, lon, airport?.trim())
    }

    /** Procedures of one airport from its CIFP lines (continuation records skipped). */
    fun procedures(lines: Sequence<String>): List<Procedure> {
        data class K(val ap: String, val kind: Char, val id: String, val rt: Char, val tr: String)
        val m = LinkedHashMap<K, MutableList<Leg>>()
        for (l in lines) {
            if (l.length < 100 || l[0] != 'S' || l[4] != 'P' || l[12] !in "DEF") continue
            if (col(l, 39, 39) !in listOf("0", "1")) continue
            val k = K(col(l, 7, 10).trim(), l[12], col(l, 14, 19).trim(), l[19], col(l, 21, 25).trim())
            val crs = col(l, 71, 74).trim().toIntOrNull()?.let { it / 10.0 }
            m.getOrPut(k) { mutableListOf() } += Leg(col(l, 27, 29).trim().toIntOrNull() ?: 0, col(l, 30, 34).trim().ifBlank { null },
                col(l, 48, 49), l[82], col(l, 85, 89).trim(), col(l, 90, 94).trim(), crs)
        }
        return m.map { (k, legs) -> Procedure(k.ap, k.kind, k.id, k.rt, k.tr, legs.sortedBy { it.seq }) }
    }

    /** "FL180" / "5000" style text for a leg's altitude constraint. */
    fun altText(leg: Leg): String? {
        fun f(s: String) = if (s.startsWith("FL")) s else s.trimStart('0').ifBlank { null }
        val a = f(leg.alt1) ?: return null
        return when (leg.altDesc) {
            '+', 'J' -> "≥$a"; '-' -> "≤$a"; 'B' -> "${f(leg.alt2) ?: ""}–$a"; else -> a
        }
    }
}
