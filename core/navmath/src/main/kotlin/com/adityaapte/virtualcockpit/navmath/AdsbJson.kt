package com.adityaapte.virtualcockpit.navmath

/**
 * Parser for the readsb / ADS-B Exchange v2 JSON that adsb.lol serves ({"ac":[...], "now": ms}).
 * Self-contained (no Android JSON) so it is unit-tested on the JVM.
 */
object AdsbJson {
    /** Aircraft with a position; [receivedS] is the phone's monotonic clock when the body arrived. */
    fun parse(text: String, receivedS: Double): List<LiveFix> {
        val root = runCatching { Mini(text).value() }.getOrNull() as? Map<*, *> ?: return emptyList()
        val list = (root["ac"] ?: root["aircraft"]) as? List<*> ?: return emptyList()
        return list.mapNotNull { (it as? Map<*, *>)?.let { m -> fix(m, receivedS) } }
    }

    private fun fix(m: Map<*, *>, receivedS: Double): LiveFix? {
        fun d(k: String) = (m[k] as? Number)?.toDouble()
        fun s(k: String) = (m[k] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val lat = d("lat") ?: (m["lastPosition"] as? Map<*, *>)?.let { (it["lat"] as? Number)?.toDouble() } ?: return null
        val lon = d("lon") ?: (m["lastPosition"] as? Map<*, *>)?.let { (it["lon"] as? Number)?.toDouble() } ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val hex = s("hex")?.lowercase() ?: return null
        val altBaro = m["alt_baro"]
        val ground = altBaro == "ground"
        @Suppress("UNCHECKED_CAST")
        val modes = (m["nav_modes"] as? List<Any?>)?.mapNotNull { (it as? String)?.lowercase() }?.toSet().orEmpty()
        val raw = LinkedHashMap<String, String>()
        m.forEach { (k, v) -> if (k is String && v != null && v !is Map<*, *>) raw[k] = if (v is List<*>) v.joinToString(" ") else v.toString() }
        return LiveFix(
            hex = hex, callsign = s("flight"), reg = s("r"), type = s("t"), desc = s("desc"),
            lat = lat, lon = lon, posAgeS = d("seen_pos") ?: d("seen") ?: 0.0, receivedS = receivedS,
            altBaroFt = (altBaro as? Number)?.toDouble(), altGeomFt = d("alt_geom"), onGround = ground,
            gsKt = d("gs"), trackDeg = d("track"), trackRateDps = d("track_rate"), rollDeg = d("roll"),
            baroRateFpm = d("baro_rate"), geomRateFpm = d("geom_rate"),
            iasKt = d("ias"), tasKt = d("tas"), mach = d("mach"),
            magHeadingDeg = d("mag_heading"), trueHeadingDeg = d("true_heading"),
            selAltMcpFt = d("nav_altitude_mcp"), selAltFmsFt = d("nav_altitude_fms"), selHeadingDeg = d("nav_heading"),
            navQnhHpa = d("nav_qnh"), navModes = modes, oatC = d("oat"), windDirDeg = d("wd"), windKt = d("ws"),
            squawk = s("squawk"), emergency = s("emergency")?.takeIf { it != "none" }, source = s("type"), raw = raw,
        )
    }

    /** Minimal JSON reader: objects -> Map, arrays -> List, numbers -> Double, true/false/null. */
    private class Mini(private val t: String) {
        private var i = 0
        fun value(): Any? {
            ws()
            return when (val c = t[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                'n' -> { i += 4; null }
                else -> if (c == '-' || c.isDigit()) num() else error("bad json at $i")
            }
        }
        private fun ws() { while (i < t.length && t[i].isWhitespace()) i++ }
        private fun obj(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>(); i++; ws()
            if (t[i] == '}') { i++; return m }
            while (true) {
                ws(); val k = str(); ws(); i++ // ':'
                m[k] = value(); ws()
                if (t[i] == ',') { i++; continue }
                i++; return m
            }
        }
        private fun arr(): List<Any?> {
            val l = ArrayList<Any?>(); i++; ws()
            if (t[i] == ']') { i++; return l }
            while (true) {
                l += value(); ws()
                if (t[i] == ',') { i++; continue }
                i++; return l
            }
        }
        private fun str(): String {
            val sb = StringBuilder(); i++
            while (t[i] != '"') {
                val c = t[i++]
                if (c == '\\') {
                    when (val e = t[i++]) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r'); 'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                        'u' -> { sb.append(t.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> sb.append(e)
                    }
                } else sb.append(c)
            }
            i++
            return sb.toString()
        }
        private fun num(): Double {
            val s = i
            while (i < t.length && (t[i].isDigit() || t[i] in "+-.eE")) i++
            return t.substring(s, i).toDouble()
        }
    }
}
