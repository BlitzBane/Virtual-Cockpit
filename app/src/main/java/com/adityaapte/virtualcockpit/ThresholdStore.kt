package com.adityaapte.virtualcockpit

import android.content.Context

/**
 * Runway threshold elevations worldwide (Grok's assets2 data/thresholds.csv: 39,036 thresholds sampled from the
 * Copernicus GLO-30 surface model, EGM2008 heights, so they can read high near trees or buildings). Downloaded
 * once on demand (2 MB) and used only where the official AIP gives no threshold elevation. Off the main thread.
 */
object ThresholdStore {
    private val cache = HashMap<String, Map<String, Int>>()

    /** Runway designator (e.g. "07", "25L") to threshold elevation in feet, for one airport. */
    fun forAirport(ctx: Context, icao: String): Map<String, Int> = synchronized(cache) {
        cache.getOrPut(icao.uppercase()) {
            val f = Assets2.get(ctx, "data/thresholds.csv") ?: return emptyMap()
            val key = icao.uppercase() + ","
            f.useLines { lines ->
                lines.filter { it.startsWith(key) }.mapNotNull { l ->
                    val c = l.split(','); val ft = c.getOrNull(5)?.toDoubleOrNull() ?: return@mapNotNull null
                    c[1].trim().uppercase() to Math.round(ft).toInt()
                }.toMap()
            }
        }
    }
}
