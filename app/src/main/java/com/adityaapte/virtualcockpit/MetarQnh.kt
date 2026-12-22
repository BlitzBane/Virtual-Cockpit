package com.adityaapte.virtualcockpit

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.distanceNm
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * QNH from the METAR of the airport the phone is at, as a pilot sets it from ATIS. Indoors and at the gate
 * the GPS vertical accuracy is rarely good enough for the GPS auto-QNH, so the altimeter stayed on 1013 and
 * read -7 ft at VOMM (Fold test build 271). Order: a QNH set by hand > GPS auto-QNH > METAR > stored.
 */
object MetarQnh {
    private val Q = Regex("""(?:^|\s)Q(\d{4})(?=\s|$)""")
    private val A = Regex("""(?:^|\s)A(\d{4})(?=\s|$)""")
    const val MAX_AGE_MS = 3 * 3600_000L
    const val MAX_NM = 16.0 // about 30 km

    /** hPa from a METAR's Qxxxx (hPa) or Axxxx (inHg x 100) group. */
    fun parse(metar: String): Double? {
        Q.find(metar)?.let { return it.groupValues[1].toDouble().takeIf { q -> q in 900.0..1100.0 } }
        A.find(metar)?.let { return (it.groupValues[1].toDouble() / 100.0 * 33.8639).takeIf { q -> q in 900.0..1100.0 } }
        return null
    }

    /** After landing the METAR must be newer than this: one saved before the departure is not the arrival's. */
    const val MAX_AGE_ARRIVAL_MS = 60 * 60_000L

    /** Plan airports within [MAX_NM] of [nav], nearest first. */
    fun nearPlanAirports(nav: NavData): List<com.adityaapte.virtualcockpit.flightdata.Waypoint> {
        val lat = nav.lat ?: return emptyList(); val lon = nav.lon ?: return emptyList()
        return listOfNotNull(nav.directTo.from, nav.directTo.to).filter { it.ident != "POS" }
            .filter { distanceNm(lat, lon, it.lat, it.lon) <= MAX_NM }
            .sortedBy { distanceNm(lat, lon, it.lat, it.lon) }
    }

    /** (ICAO, hPa) from the cached METAR of a plan airport within [MAX_NM] of [nav], fetched in the last [maxAgeMs]. */
    fun pick(ctx: Context, nav: NavData, nowMs: Long = System.currentTimeMillis(), maxAgeMs: Long = MAX_AGE_MS): Pair<String, Double>? {
        val lat = nav.lat ?: return null; val lon = nav.lon ?: return null
        return listOfNotNull(nav.directTo.from, nav.directTo.to).filter { it.ident != "POS" }
            .sortedBy { distanceNm(lat, lon, it.lat, it.lon) }
            .firstNotNullOfOrNull { w ->
                if (distanceNm(lat, lon, w.lat, w.lon) > MAX_NM) return@firstNotNullOfOrNull null
                val wx = WeatherStore.airport(ctx, w.ident) ?: return@firstNotNullOfOrNull null
                if (nowMs - wx.fetchedMs > maxAgeMs) return@firstNotNullOfOrNull null
                wx.metar?.let(::parse)?.let { w.ident to it }
            }
    }
}

/**
 * Checks once a minute on the ground; never overrides a QNH set by hand. Before departure a GPS auto-QNH wins
 * over the METAR. After landing, while the QNH is still the departure's ([NavData.qnhStale]), it fetches the
 * arrival METAR again when online (every 10 min at most) and applies it, and tells [FlightDataSource] the
 * arrival field and its elevation for the field-elevation QNH.
 */
@Composable
fun MetarQnhEffect(ctx: Context, flight: FlightDataSource, nav: NavData) {
    val latest by rememberUpdatedState(nav)
    LaunchedEffect(flight) {
        var lastFetchMs = 0L
        while (true) {
            val n = latest
            val ground = (n.groundSpeedKt ?: 0.0) < 40.0
            if (ground && !n.isDemo && n.qnhStale) {
                // Read off the main thread, apply on it: FlightDataSource state belongs to the main thread.
                val (field, metar) = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    if (now - lastFetchMs > 10 * 60_000L) {
                        MetarQnh.nearPlanAirports(n).firstOrNull()?.let { WeatherStore.fetchMetar(ctx, it.ident) }
                        lastFetchMs = now
                    }
                    ArrivalField.find(ctx, n) to
                        (if (n.qnhSource != "MANUAL") MetarQnh.pick(ctx, n, maxAgeMs = MetarQnh.MAX_AGE_ARRIVAL_MS) else null)
                }
                field?.let { f -> flight.setArrivalField(f.icao, f.lat, f.lon, f.elevM, f.source) }
                metar?.let { (icao, q) -> flight.applyMetarQnh(q, icao) }
            } else if (ground && !n.isDemo && (n.qnhSource == "STORED" || n.qnhSource == "METAR")) {
                withContext(Dispatchers.IO) { MetarQnh.pick(ctx, n) }?.let { (icao, q) -> flight.applyMetarQnh(q, icao) }
            }
            delay(if (n.qnhStale) 30_000 else 60_000)
        }
    }
}

/**
 * The airport the phone is at, with its elevation, for the field-elevation QNH after landing: a plan airport within
 * 3 NM, else the nearest large or medium airport within 3 NM. Elevation from its AIP (AD 2) when saved, else the
 * saved high-resolution terrain patch at the airport reference point. Null when neither is on the phone (the QNH
 * then comes from the METAR or GPS). Call off the main thread.
 */
object ArrivalField {
    data class Found(val icao: String, val lat: Double, val lon: Double, val elevM: Double, val source: String)

    private const val MAX_NM = 3.0

    suspend fun find(ctx: Context, nav: NavData): Found? {
        val lat = nav.lat ?: return null; val lon = nav.lon ?: return null
        val plan = listOfNotNull(nav.directTo.to, nav.directTo.from).filter { it.ident != "POS" }
            .filter { distanceNm(lat, lon, it.lat, it.lon) <= MAX_NM }
            .minByOrNull { distanceNm(lat, lon, it.lat, it.lon) }
        val (icao, aLat, aLon) = plan?.let { Triple(it.ident, it.lat, it.lon) } ?: runCatching {
            AirportRepository.get(ctx).nearestAirports(lat, lon, count = 1, radiusDeg = 0.06, types = setOf("large_airport", "medium_airport"))
                .firstOrNull()?.first
        }.getOrNull()?.let { a -> a.icao?.let { Triple(it, a.lat, a.lon) } }?.takeIf { distanceNm(lat, lon, it.second, it.third) <= MAX_NM }
            ?: return null
        runCatching { AipStore.load(ctx, icao)?.data?.elevationFt }.getOrNull()?.let {
            return Found(icao, aLat, aLon, it * 0.3048, "AIP")
        }
        val patchM = runCatching {
            val id = TerrainDetail.idFor(ctx, icao, aLat, aLon, network = false) ?: return@runCatching null
            if (!TerrainDetail.has(ctx, id)) return@runCatching null
            TerrainDetail.load(ctx, id)?.near?.sample(aLat, aLon)
        }.getOrNull()
        return patchM?.let { Found(icao, aLat, aLon, it, "DEM") }
    }
}
