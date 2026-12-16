package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Parser for the text of an ICAO-format AIP aerodrome entry (AD 2), as published by the Airports
 * Authority of India eAIP and extracted from its PDF by PDFBox (unsorted text order).
 *
 * Only facts needed by the app are taken: reference point, elevation, magnetic variation (2.2),
 * runway physical data (2.12), declared distances (2.13), ATS frequencies (2.18) and radio aids
 * (2.19). Every value is checked for plausibility; anything doubtful is dropped and reported in
 * [Ad2Data.warnings] rather than guessed. The raw AIP text is never stored by the app, only these
 * parsed values.
 */

data class GeoPoint(val lat: Double, val lon: Double)

data class Ad2Runway(
    val designator: String,
    val trueBearingDeg: Double,
    val lengthM: Int?,
    val widthM: Int?,
    val surface: String?,
    val threshold: GeoPoint?,
    val end: GeoPoint?,
    val thrElevFt: Double?,
    val tdzElevFt: Double?,
    val tora: Int?,
    val toda: Int?,
    val asda: Int?,
    val lda: Int?,
    val displacedM: Int?,
)

data class Ad2Frequency(val service: String, val callsign: String, val mhz: Double)

data class Ad2Navaid(
    /** LOC, GP, DME, VOR, DVOR, VOR/DME, DVOR/DME, NDB, TACAN, MKR ... */
    val type: String,
    /** For ILS components: the runway they serve. */
    val runway: String?,
    val ident: String?,
    /** MHz for VHF/UHF aids, kHz for NDB (see [freqUnit]). */
    val freq: Double?,
    val freqUnit: String?,
    val channel: String?,
    val category: String?,
    val position: GeoPoint?,
    val elevationFt: Double?,
    /** Glide path angle stated in the AIP remarks, degrees. */
    val glideAngleDeg: Double?,
    /** Operational remarks from AD 2.19 (restrictions, coverage), routine admin remarks removed. */
    val remarks: List<String> = emptyList(),
) {
    val isIlsPart get() = runway != null && (type == "LOC" || type == "GP" || type == "DME")
}

data class Ad2Data(
    val icao: String,
    val arp: GeoPoint?,
    val elevationFt: Double?,
    /** Magnetic variation at [magVarYear], degrees, east positive. */
    val magVarDeg: Double?,
    val magVarYear: Int?,
    /** Annual change, degrees per year, east positive. */
    val magVarAnnualDeg: Double?,
    val runways: List<Ad2Runway>,
    val frequencies: List<Ad2Frequency>,
    val navaids: List<Ad2Navaid>,
    val warnings: List<String>,
) {
    /** Magnetic variation extrapolated to [year] with the published annual change. */
    fun magVarAt(year: Double): Double? {
        val v = magVarDeg ?: return null
        val y0 = magVarYear ?: return v
        return v + (magVarAnnualDeg ?: 0.0) * (year - y0)
    }

    fun runway(designator: String) = runways.firstOrNull { it.designator == designator }

    /** The ILS of a runway: localizer plus its glide path and DME, when published. */
    fun ils(rwy: String): Triple<Ad2Navaid, Ad2Navaid?, Ad2Navaid?>? {
        val loc = navaids.firstOrNull { it.type == "LOC" && it.runway == rwy } ?: return null
        val gp = navaids.firstOrNull { it.type == "GP" && it.runway == rwy }
        val dme = navaids.firstOrNull { it.type == "DME" && it.runway == rwy }
        return Triple(loc, gp, dme)
    }

    val ilsRunways: List<String> get() = navaids.filter { it.type == "LOC" && it.runway != null }.map { it.runway!! }.distinct()
}

object Ad2Parser {
    private val SECTION = Regex("""^\s*(?:AIP)?\s*([A-Z]{4})\s+AD\s*2\.(\d{1,2})\s+[A-Z]""")
    private val LAT = Regex("""(?<![\d.])(\d{2})(\d{2})(\d{2}(?:\.\d+)?)\s?([NS])\b""")
    private val LON = Regex("""(?<![\d.])(\d{3})(\d{2})(\d{2}(?:\.\d+)?)\s?([EW])\b""")
    private val RWY_HEAD = Regex("""^\s*(\d{2}[LRC]?)\s+(\d{1,3}(?:\.\d+)?)\s*(?:DEG|°)(.*)$""")
    private val DIMS = Regex("""(\d{3,5})\s*[xX×]\s*(\d{2,3})\s*M\b""")
    private val THR_ELEV = Regex("""THR:\s*(-?\d+(?:\.\d+)?)\s*FT""")
    private val TDZ_ELEV = Regex("""TDZ:\s*(-?\d+(?:\.\d+)?)\s*FT""")
    private val TDZ_ANY = Regex("""TDZ:""")
    private val DECLARED = Regex("""^\s*(\d{2}[LRC]?)\s+(\d{3,5}|NIL)\s+(\d{3,5}|NIL)\s+(\d{3,5}|NIL)\s+(\d{3,5}|NIL)\b(.*)$""")
    private val DISPLACED = Regex("""displaced\s+by\s+(\d{2,4})\s*M""", RegexOption.IGNORE_CASE)
    private val MHZ = Regex("""(\d{2,3}\.\d{1,3})\s*MHZ""", RegexOption.IGNORE_CASE)
    private val SERVICE = Regex("""^\s*(TWR|APP|ACC|ATIS|SMC|GND|GMC|DEL|CLD|OTHER|SAR|ALRS|FIS|AFIS|RADAR|PAR|DATIS|D-ATIS|VOLMET|AMC|ASR|APRON|FIC|AFS|DIR|DEP|ARR)\b(.*)$""")
    private val AID_ROW = Regex("""^\s*(LOC|LLZ|GP|DME ILS|ILS/DME|DME|DVOR/DME|VOR/DME|DVOR|VOR|NDB|TACAN|VORTAC|OM|MM|IM|MKR|LOCATOR)\b(.*)$""")
    private val RWY_DESIG = Regex("""\b(?:RWY\s*)?(\d{2}[LRC]?)\b""")
    private val CHANNEL = Regex("""\bCH\s?(\d{1,3}[XY])\b""")
    private val FREQ = Regex("""(\d{2,4}(?:\.\d{1,3})?)\s*(MHZ|KHZ)\b""", RegexOption.IGNORE_CASE)
    private val CATEGORY = Regex("""\bCAT\s*(I{1,3}|II|III[ABC]?|[123])\b""")
    private val IDENT = Regex("""^[A-Z]{2,4}$""")
    private val ELEV_LINE = Regex("""^\s*(-?\d{1,5}(?:\.\d+)?)\s*FT\b""")
    private val GLIDE = Regex("""(?<![\d.])(\d(?:\.\d{1,2})?)\s*(?:DEG|°|DEGREE)""", RegexOption.IGNORE_CASE)
    private val NOT_IDENT = setOf("CAT", "MHZ", "KHZ", "H24", "HJ", "HN", "NIL", "LOC", "GP", "DME", "ILS", "VOR", "DVOR", "NDB", "RWY", "AND", "THE", "FOR", "AS", "HO", "UNS", "OUT", "II", "III", "IIIA", "IIIB", "IIIC")

    /** Splits the document into AD 2 subsections (all occurrences of each joined, in order). */
    fun sections(text: String, icao: String): Map<Int, List<String>> {
        val out = LinkedHashMap<Int, MutableList<String>>()
        var cur: Int? = null
        for (raw in text.lines()) {
            val line = raw.trimEnd()
            val m = SECTION.find(line)
            if (m != null && m.groupValues[1] == icao.uppercase()) {
                cur = m.groupValues[2].toInt()
                out.getOrPut(cur) { ArrayList() }
                continue
            }
            cur?.let { out.getValue(it) += line }
        }
        return out
    }

    fun parseLat(s: String): Double? = LAT.find(s)?.let { latOf(it) }
    fun parseLon(s: String): Double? = LON.find(s)?.let { lonOf(it) }

    private fun latOf(m: MatchResult): Double? {
        val d = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt(); val se = m.groupValues[3].toDouble()
        if (d > 90 || mi >= 60 || se >= 60.0) return null
        val v = d + mi / 60.0 + se / 3600.0
        return if (m.groupValues[4] == "S") -v else v
    }

    private fun lonOf(m: MatchResult): Double? {
        val d = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt(); val se = m.groupValues[3].toDouble()
        if (d > 180 || mi >= 60 || se >= 60.0) return null
        val v = d + mi / 60.0 + se / 3600.0
        return if (m.groupValues[4] == "W") -v else v
    }

    /** Every latitude followed by a longitude in [lines], in order, with the line index where the pair ends. */
    private fun coordPairs(lines: List<String>): List<Pair<GeoPoint?, Int>> {
        val out = ArrayList<Pair<GeoPoint?, Int>>()
        var pendingLat: Double? = null
        var pendingValid = true
        for ((i, l) in lines.withIndex()) {
            // Tokens in reading order on the line.
            val toks = (LAT.findAll(l).map { it.range.first to it }.map { Triple(it.first, true, it.second) } +
                LON.findAll(l).map { Triple(it.range.first, false, it) }).sortedBy { it.first }
            for ((_, isLat, m) in toks) {
                if (isLat) {
                    pendingLat = latOf(m); pendingValid = pendingLat != null
                    if (pendingLat == null) pendingLat = Double.NaN
                } else if (pendingLat != null) {
                    val lo = lonOf(m)
                    out += (if (pendingValid && lo != null && !pendingLat.isNaN()) GeoPoint(pendingLat, lo) else null) to i
                    pendingLat = null
                }
            }
        }
        return out
    }

    fun parse(icao: String, text: String): Ad2Data {
        val id = icao.uppercase()
        val warn = ArrayList<String>()
        val sec = sections(text, id)

        // --- AD 2.2 ---
        val s2 = sec[2].orEmpty()
        val arp = coordPairs(s2).firstOrNull()?.first
        if (arp == null) warn += "Reference point not found in AD 2.2"
        val elev = s2.joinToString(" ").let { Regex("""reference\s+temperature\s+(-?\d+(?:\.\d+)?)\s*FT""", RegexOption.IGNORE_CASE).find(it) }
            ?.groupValues?.get(1)?.toDouble()
        if (elev == null) warn += "Aerodrome elevation not found in AD 2.2"
        var magVar: Double? = null; var magYear: Int? = null; var magAnnual: Double? = null
        Regex("""(\d{1,2}(?:\.\d+)?)\s*(?:DEG|°)\s*([EW])\s*\(\s*(\d{4})\s*\)\s*/?\s*(?:(\d(?:\.\d+)?)\s*(?:DEG|°)?\s*([EW])?)?""")
            .find(s2.joinToString(" "))?.let { m ->
                val v = m.groupValues[1].toDouble()
                magVar = if (m.groupValues[2] == "W") -v else v
                magYear = m.groupValues[3].toInt()
                val a = m.groupValues[4].toDoubleOrNull()
                if (a != null) magAnnual = if (m.groupValues[5] == "W") -a else a
            }
        if (magVar == null) warn += "Magnetic variation not found in AD 2.2"
        if (magVar != null && abs(magVar!!) > 30) { warn += "Magnetic variation ${magVar} implausible; ignored"; magVar = null }

        // --- AD 2.12 runways ---
        data class RwyAcc(val des: String, val brg: Double, var len: Int?, var wid: Int?, val lines: MutableList<String>)
        val s12 = sec[12].orEmpty()
        val rwys = ArrayList<RwyAcc>()
        val elevs = ArrayList<Pair<Double?, Double?>>()
        var cur: RwyAcc? = null
        for (l in s12) {
            val h = RWY_HEAD.find(l)
            if (h != null) {
                val brg = h.groupValues[2].toDouble()
                val des = h.groupValues[1]
                if (brg in 0.0..360.0 && runwayMatchesBearing(des, brg)) {
                    val dm = DIMS.find(h.groupValues[3])
                    cur = RwyAcc(des, brg, dm?.groupValues?.get(1)?.toInt(), dm?.groupValues?.get(2)?.toInt(), arrayListOf(h.groupValues[3]))
                    rwys += cur
                    continue
                }
            }
            if (l.contains("THR elevation", true)) cur = null
            val te = THR_ELEV.find(l)
            if (te != null) { elevs += te.groupValues[1].toDouble() to null; continue }
            if (TDZ_ANY.containsMatchIn(l) && elevs.isNotEmpty() && elevs.last().second == null) {
                val tz = TDZ_ELEV.find(l)?.groupValues?.get(1)?.toDouble()
                elevs[elevs.size - 1] = elevs.last().first to tz
                continue
            }
            cur?.lines?.add(l)
        }

        // --- AD 2.13 declared distances ---
        val declared = HashMap<String, List<Int?>>()
        val displaced = HashMap<String, Int>()
        for (l in sec[13].orEmpty()) {
            val m = DECLARED.find(l) ?: continue
            val des = m.groupValues[1]
            if (rwys.none { it.des == des }) continue
            declared[des] = (2..5).map { m.groupValues[it].toIntOrNull() }
            DISPLACED.find(m.groupValues[6])?.let { displaced[des] = it.groupValues[1].toInt() }
        }

        if (elevs.isNotEmpty() && elevs.size != rwys.size) warn += "AD 2.12: ${elevs.size} threshold elevations for ${rwys.size} runways; elevations not used"
        val runways = rwys.mapIndexed { i, r ->
            val pts = coordPairs(r.lines)
            val thr = pts.getOrNull(0)?.first
            val end = pts.getOrNull(1)?.first
            val surface = r.lines.firstOrNull { it.trim().matches(Regex("""(?i)(concrete|asphalt|bitumen|grass|gravel)[\w /]*""")) }?.trim()
            val e = if (elevs.size == rwys.size) elevs[i] else null
            val d = declared[r.des]
            Ad2Runway(
                r.des, r.brg, r.len, r.wid, surface, thr, end,
                e?.first, e?.second, d?.get(0), d?.get(1), d?.get(2), d?.get(3), displaced[r.des],
            )
        }.map { checkRunway(it, arp, warn) }
        if (runways.isEmpty()) warn += "No runways found in AD 2.12"

        // --- AD 2.18 frequencies ---
        val freqs = ArrayList<Ad2Frequency>()
        var pendSvc: String? = null
        var pendText = StringBuilder()
        for (l in sec[18].orEmpty()) {
            val sv = SERVICE.find(l)
            if (sv != null) { pendSvc = sv.groupValues[1]; pendText = StringBuilder(sv.groupValues[2]) }
            else if (pendSvc != null) pendText.append(' ').append(l)
            val fm = MHZ.find(pendText) ?: continue
            val mhz = fm.groupValues[1].toDouble()
            val call = pendText.substring(0, fm.range.first).replace(Regex("""\s+"""), " ").trim().trim('-').trim()
            val junk = call.contains("H24") || call.firstOrNull()?.isLowerCase() == true || call.length > 40
            if (pendSvc != null && mhz in 108.0..137.0 && !junk) freqs += Ad2Frequency(pendSvc!!, call.ifBlank { pendSvc!! }, mhz)
            pendSvc = null; pendText = StringBuilder()
        }

        // --- AD 2.19 radio aids ---
        val navaids = parseAids(sec[19].orEmpty(), arp, runways, warn)

        return Ad2Data(id, arp, elev, magVar, magYear, magAnnual, runways, freqs, navaids, warn)
    }

    /** A runway designator must agree with its bearing to within 20 degrees (magnetic vs true). */
    fun runwayMatchesBearing(des: String, trueBrg: Double): Boolean {
        val n = des.take(2).toIntOrNull() ?: return false
        if (n !in 1..36) return false
        return abs(wrap180(n * 10.0 - trueBrg)) <= 20.0
    }

    private fun checkRunway(r: Ad2Runway, arp: GeoPoint?, warn: MutableList<String>): Ad2Runway {
        var thr = r.threshold; var end = r.end
        fun far(p: GeoPoint?) = p != null && arp != null && distanceNm(p.lat, p.lon, arp.lat, arp.lon) > 4.0
        if (far(thr)) { warn += "RWY ${r.designator}: threshold coordinate is over 4 NM from the reference point; ignored"; thr = null }
        if (far(end)) { warn += "RWY ${r.designator}: runway end coordinate is over 4 NM from the reference point; ignored"; end = null }
        if (thr != null && end != null) {
            val brg = initialBearingDeg(thr.lat, thr.lon, end.lat, end.lon)
            if (abs(wrap180(brg - r.trueBearingDeg)) > 1.0) {
                warn += "RWY ${r.designator}: THR to END bearing ${"%.1f".format(brg)} differs from published ${r.trueBearingDeg}; coordinates ignored"
                thr = null; end = null
            }
        }
        if (r.thrElevFt != null && (r.thrElevFt < -1500 || r.thrElevFt > 15000)) warn += "RWY ${r.designator}: implausible THR elevation"
        return r.copy(threshold = thr, end = end)
    }

    private fun parseAids(lines: List<String>, arp: GeoPoint?, runways: List<Ad2Runway>, warn: MutableList<String>): List<Ad2Navaid> {
        // Split into row blocks (columns 1-4) and coordinate blocks (columns 5-8), page by page.
        val rowLines = ArrayList<String>()
        val coordLines = ArrayList<String>()
        var inCoords = false
        for (l in lines) {
            if (l.contains("Geographical", true)) { inCoords = true; continue }
            if (l.contains("Type of aids", true)) { inCoords = false; continue }
            if (inCoords) coordLines += l else rowLines += l
        }

        class Row(val type: String, val text: StringBuilder)
        val rows = ArrayList<Row>()
        for (l in rowLines) {
            if (isPageFurniture(l)) continue
            val m = AID_ROW.find(l)
            if (m != null) {
                var type = m.groupValues[1]
                var rest = m.groupValues[2]
                if (type == "LLZ") type = "LOC"
                if (type == "DME ILS" || type == "ILS/DME") { type = "DME"; rest = " ILS $rest" }
                if (type == "LOCATOR") type = "NDB"
                rows += Row(type, StringBuilder(rest))
            } else rows.lastOrNull()?.text?.append(' ')?.append(l)
        }

        val aids = rows.mapNotNull { r ->
            val t = r.text.toString().replace(Regex("""\s+"""), " ").trim()
            val freqM = FREQ.find(t)
            val ch = CHANNEL.find(t)?.groupValues?.get(1)
            val cat = CATEGORY.find(t)?.groupValues?.get(1)
            val isIls = r.type == "LOC" || r.type == "GP" || (r.type == "DME" && t.startsWith("ILS"))
            val rwy = if (isIls) RWY_DESIG.find(t.removePrefix("ILS").trim())?.groupValues?.get(1)?.takeIf { d -> runways.isEmpty() || runways.any { it.designator == d } } else null
            val ident = t.split(' ', '\t').map { it.trim(',', ';', ':') }.firstOrNull { tok ->
                IDENT.matches(tok) && tok !in NOT_IDENT && !tok.matches(Regex("""\d.*"""))
            }
            if (freqM == null && ch == null) return@mapNotNull null
            Ad2Navaid(
                type = r.type, runway = rwy, ident = ident,
                freq = freqM?.groupValues?.get(1)?.toDouble(), freqUnit = freqM?.groupValues?.get(2)?.uppercase(),
                channel = ch, category = cat?.let { "CAT $it" }, position = null, elevationFt = null, glideAngleDeg = null,
            )
        }

        // ILS components share the localizer ident when the GP/DME row leaves it out.
        val withIdents = aids.map { a ->
            val locIdent = aids.firstOrNull { it.type == "LOC" && it.runway == a.runway }?.ident
            if (a.runway != null && a.type != "LOC" && locIdent != null) a.copy(ident = locIdent) else a
        }

        // Coordinates, elevations and glide angles, in row order.
        val furnitureFree = coordLines.filterNot { isPageFurniture(it) }
        val pairs = coordPairs(furnitureFree)
        if (pairs.size != withIdents.size) {
            warn += "AD 2.19: ${pairs.size} positions for ${withIdents.size} aids; positions not used"
            return withIdents
        }
        val elev = arrayOfNulls<Double>(pairs.size)
        val angle = arrayOfNulls<Double>(pairs.size)
        val remarkText = Array(pairs.size) { StringBuilder() }
        var k = -1
        var next = 0
        for ((i, l) in furnitureFree.withIndex()) {
            while (next < pairs.size && pairs[next].second <= i) { k = next; next++ }
            if (k < 0) continue
            if (pairs[k].second == i) continue
            if (LAT.containsMatchIn(l) || LON.containsMatchIn(l)) continue
            val em = ELEV_LINE.find(l)
            em?.let { if (elev[k] == null) elev[k] = it.groupValues[1].toDouble() }
            remarkText[k].append(' ').append(if (em != null) l.substring(em.range.last + 1) else l)
            if (l.contains("DEG", true) || l.contains("°")) {
                GLIDE.find(l)?.groupValues?.get(1)?.toDouble()?.takeIf { it in 2.0..4.5 }?.let { if (angle[k] == null) angle[k] = it }
            }
        }
        return withIdents.mapIndexed { i, a ->
            var p = pairs[i].first
            val limitNm = if (a.isIlsPart) 6.0 else 60.0
            if (p == null) warn += "${a.label()}: position in AD 2.19 could not be read; not used"
            else if (arp != null && distanceNm(p.lat, p.lon, arp.lat, arp.lon) > limitNm) {
                warn += "${a.label()}: AD 2.19 position ${fmtDms(p)} is ${"%.0f".format(distanceNm(p.lat, p.lon, arp.lat, arp.lon))} NM from the aerodrome, so it looks like a typo in the AIP; not used"
                p = null
            }
            a.copy(position = p, elevationFt = if (a.type.contains("DME") || a.type.contains("VOR")) elev[i] else null, glideAngleDeg = if (a.type == "GP") angle[i] else null, remarks = cleanRemarks(remarkText[i].toString()))
        }
    }

    private val ROUTINE = Regex(
        """(?i)controlling\s+authority|resolution\s+of|vertical\s+datum|gravity\s+model|co-?l+ocated|glide\s+angle|gp\s+angle|egm|geoid|^\d(\.\d+)?\s*deg$|^cat\s*-?\s*i+[ab]?$|^egm|^nil$|^h24$|^\W*$"""
    )

    /** Splits "1. ... 2. ..." / "i. ... ii. ..." remark text into items and drops routine admin notes. */
    fun cleanRemarks(raw: String): List<String> {
        val t = raw.replace(Regex("""\s+"""), " ").substringBefore("Logon address").trim()
        if (t.isEmpty()) return emptyList()
        return t.split(Regex("""(?:^|\s)(?:\d{1,2}|[ivx]{1,4})\.\s?(?=[A-Za-z:(])"""))
            .map { it.trim().trimStart(':', ' ', '.').replace(Regex("""^\d{1,2}\.\s+"""), "").trim() }
            .filter { it.length >= 4 && !ROUTINE.containsMatchIn(it) }
    }

    private fun Ad2Navaid.label() = listOfNotNull(type, runway?.let { "RWY $it" }, ident).joinToString(" ")

    private fun fmtDms(p: GeoPoint) = "%.4f, %.4f".format(p.lat, p.lon)

    private fun isPageFurniture(l: String): Boolean {
        val t = l.trim()
        return t == "AIP" || t == "India" || t.contains("Airports Authority of India") || Regex("""^\d{1,2} [A-Z]{3} \d{4}$""").matches(t) ||
            Regex("""^\d( \d)+$""").matches(t)
    }

    /** Runway designator for a magnetic bearing, e.g. 70.5 -> "07". */
    fun designatorFor(magBearing: Double): String {
        var n = (wrap360(magBearing) / 10.0).roundToInt()
        if (n == 0) n = 36
        return n.toString().padStart(2, '0')
    }
}
