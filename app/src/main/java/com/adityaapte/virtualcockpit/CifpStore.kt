package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.Arinc424
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * US terminal procedures (SIDs, STARs, approaches) from the FAA CIFP (ARINC 424, public domain).
 * The cycle's zip is streamed on the phone; only the lines of the trip's airports and the fixes
 * they use are kept (files/cifp/<ICAO>.txt). Not for navigation.
 */
object CifpStore {
    private const val INDEX = "https://www.faa.gov/air_traffic/flight_info/aeronav/digital_products/cifp/download/"
    fun isUs(icao: String) = icao.length == 4 && icao[0] == 'K'
    private fun file(ctx: Context, icao: String) = File(File(ctx.filesDir, "cifp").apply { mkdirs() }, "${icao.uppercase()}.txt")
    fun has(ctx: Context, icao: String) = file(ctx, icao).isFile

    /** Procedure picked on the FMS PROC page, drawn on the map. */
    val selected = MutableStateFlow<Pair<Arinc424.Procedure, Map<String, Arinc424.Fix>>?>(null)

    private fun get(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20000; readTimeout = 120000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "VirtualCockpit/2 (Android flight companion)")
    }

    /** Current cycle's zip URL from the FAA download page (the latest dated on or before today). */
    private fun currentZip(): String {
        val c = get(INDEX)
        val html = try { if (c.responseCode !in 200..299) error("FAA HTTP ${c.responseCode}"); c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
        val today = java.text.SimpleDateFormat("yyMMdd", java.util.Locale.US).format(java.util.Date())
        val links = Regex("""https://[^"']+CIFP_(\d{6})\.zip""").findAll(html).map { it.value to it.groupValues[1] }.distinct().toList()
        return (links.filter { it.second <= today }.maxByOrNull { it.second } ?: links.minByOrNull { it.second })?.first
            ?: error("no CIFP download link on the FAA page")
    }

    fun fetch(ctx: Context, icaos: List<String>, progress: (String) -> Unit): String {
        val want = icaos.map { it.uppercase() }.toSet()
        val url = currentZip()
        progress("Reading FAA CIFP ${url.substringAfterLast('_').removeSuffix(".zip")}…")
        val apLines = want.associateWith { mutableListOf<String>() }
        val fixLines = ArrayList<String>(60000)
        val c = get(url)
        try {
            if (c.responseCode !in 200..299) error("FAA HTTP ${c.responseCode}")
            ZipInputStream(c.inputStream.buffered()).use { z ->
                var e = z.nextEntry
                while (e != null && !e.name.startsWith("FAACIFP")) e = z.nextEntry
                e ?: error("FAACIFP file not in the zip")
                z.bufferedReader().lineSequence().forEach { l ->
                    if (l.length < 13 || l[0] != 'S') return@forEach
                    if (l[4] == 'P') { val ap = l.substring(6, 10).trim(); apLines[ap]?.add(l) }
                    else if ((l[4] == 'E' && l[5] == 'A') || l[4] == 'D') fixLines += l
                }
            }
        } finally { c.disconnect() }
        val out = StringBuilder()
        for ((ap, lines) in apLines) {
            if (lines.isEmpty()) { out.append("$ap: not in CIFP. "); continue }
            val used = Arinc424.procedures(lines.asSequence()).flatMap { p -> p.legs.mapNotNull { it.fix } }.toSet()
            val f = file(ctx, ap)
            f.writeTextAtomic((lines + fixLines.filter { l -> Arinc424.parseFix(l)?.ident in used }).joinToString("\n"))
            val n = Arinc424.procedures(lines.asSequence()).groupBy { it.kind }
            out.append("$ap: ${n['D']?.map { it.ident }?.distinct()?.size ?: 0} SIDs, ${n['E']?.map { it.ident }?.distinct()?.size ?: 0} STARs, ${n['F']?.map { it.ident }?.distinct()?.size ?: 0} approaches. ")
        }
        return out.toString().trim()
    }

    data class AirportProcs(val procedures: List<Arinc424.Procedure>, val fixes: Map<String, Arinc424.Fix>)

    fun load(ctx: Context, icao: String): AirportProcs? = runCatching {
        val lines = file(ctx, icao).readLines()
        val fixes = HashMap<String, Arinc424.Fix>()
        // Airport-scoped fixes (terminal waypoints, runways) win over enroute ones of the same name.
        lines.mapNotNull { Arinc424.parseFix(it) }.sortedBy { if (it.airport != null) 1 else 0 }.forEach { fixes[it.ident] = it }
        AirportProcs(Arinc424.procedures(lines.asSequence()), fixes)
    }.getOrNull()
}
