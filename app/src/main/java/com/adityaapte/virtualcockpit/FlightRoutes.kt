package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.navmath.FlightNumbers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.zip.GZIPInputStream

/**
 * Flight number -> From/To, offline, from the bundled Virtual Radar Server standing data
 * (CC0, crowd-sourced; built in CI into assets/routes). No schedule or dates: a suggestion only.
 */
object FlightRoutes {
    data class Leg(val callsign: String, val from: Waypoint, val to: Waypoint)
    sealed interface Result {
        data class Found(val legs: List<Leg>) : Result
        data class Unresolved(val callsign: String, val codes: List<String>) : Result
        object NotFound : Result
        object Invalid : Result
        object NoData : Result
    }

    @Volatile private var airlines: Map<String, List<String>>? = null

    /** Gzip ".bin" asset; falls back to a plain copy (older builds' asset merger un-gzipped "*.gz"). */
    private fun lines(ctx: Context, name: String): Sequence<String>? = runCatching {
        GZIPInputStream(ctx.assets.open("routes/$name"), 64 * 1024).bufferedReader().lineSequence()
    }.getOrNull() ?: runCatching {
        ctx.assets.open("routes/" + name.removeSuffix(".bin")).bufferedReader().lineSequence()
    }.getOrNull()

    private fun icaoForIata(ctx: Context): Map<String, List<String>> = airlines ?: run {
        val m = HashMap<String, MutableList<String>>()
        lines(ctx, "airlines.csv.bin")?.forEach { l ->
            val p = l.split(',')
            if (p.size >= 2 && p[1].isNotBlank()) m.getOrPut(p[1]) { mutableListOf() }.add(p[0])
        }
        m.also { airlines = it }
    }

    /** ICAO callsigns a flight number is flown under ("6E 2341" -> IGO2341), for the as-flown route lookup. */
    fun callsigns(ctx: Context, flight: String): List<String> {
        val parsed = FlightNumbers.parse(flight) ?: return emptyList()
        val map = icaoForIata(ctx)
        return FlightNumbers.callsigns(parsed) { map[it].orEmpty() }
    }

    fun available(ctx: Context): Boolean = listOf("routes.csv.bin", "routes.csv").any { n ->
        runCatching { ctx.assets.open("routes/$n").close(); true }.getOrDefault(false) }

    suspend fun lookup(ctx: Context, flight: String): Result = withContext(Dispatchers.IO) {
        val parsed = FlightNumbers.parse(flight) ?: return@withContext Result.Invalid
        if (!available(ctx)) return@withContext Result.NoData
        val map = icaoForIata(ctx)
        val wanted = FlightNumbers.callsigns(parsed) { map[it].orEmpty() }
        val seq = lines(ctx, "routes.csv.bin") ?: return@withContext Result.NoData
        val hits = FlightNumbers.lookup(seq, wanted)
        if (hits.isEmpty()) return@withContext Result.NotFound
        val repo = AirportRepository.get(ctx)
        val legs = mutableListOf<Leg>()
        var unresolved: Result.Unresolved? = null
        for ((cs, codes) in hits) {
            val wps = codes.map { repo.findWaypoint(it) }
            if (wps.any { it == null }) { unresolved = Result.Unresolved(cs, codes); continue }
            wps.map { it!! }.zipWithNext().forEach { (a, b) -> legs += Leg(cs, a, b) }
        }
        if (legs.isNotEmpty()) Result.Found(legs) else unresolved ?: Result.NotFound
    }
}
