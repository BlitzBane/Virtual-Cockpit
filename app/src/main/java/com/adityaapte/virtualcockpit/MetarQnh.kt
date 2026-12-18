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

    /** (ICAO, hPa) from the cached METAR of a plan airport within [MAX_NM] of [nav], fetched in the last 3 h. */
    fun pick(ctx: Context, nav: NavData, nowMs: Long = System.currentTimeMillis()): Pair<String, Double>? {
        val lat = nav.lat ?: return null; val lon = nav.lon ?: return null
        return listOfNotNull(nav.directTo.from, nav.directTo.to).filter { it.ident != "POS" }
            .sortedBy { distanceNm(lat, lon, it.lat, it.lon) }
            .firstNotNullOfOrNull { w ->
                if (distanceNm(lat, lon, w.lat, w.lon) > MAX_NM) return@firstNotNullOfOrNull null
                val wx = WeatherStore.airport(ctx, w.ident) ?: return@firstNotNullOfOrNull null
                if (nowMs - wx.fetchedMs > MAX_AGE_MS) return@firstNotNullOfOrNull null
                wx.metar?.let(::parse)?.let { w.ident to it }
            }
    }
}

/** Checks once a minute on the ground; never overrides a QNH set by hand or by the GPS auto-QNH. */
@Composable
fun MetarQnhEffect(ctx: Context, flight: FlightDataSource, nav: NavData) {
    val latest by rememberUpdatedState(nav)
    LaunchedEffect(flight) {
        while (true) {
            val n = latest
            val ground = (n.groundSpeedKt ?: 0.0) < 40.0
            if (ground && !n.isDemo && (n.qnhSource == "STORED" || n.qnhSource == "METAR")) {
                withContext(Dispatchers.IO) { MetarQnh.pick(ctx, n) }?.let { (icao, q) -> flight.applyMetarQnh(q, icao) }
            }
            delay(60_000)
        }
    }
}
