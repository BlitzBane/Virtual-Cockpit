package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.destinationPoint
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.initialBearingDeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Starts the ground demo (taxi, take-off roll, climb) at the departure airport of the active route, else at the
 * airport nearest the last position. The runway comes from the saved OpenStreetMap ground data (exact
 * centreline), else from the airport database (reference point and runway heading, so the roll may run beside
 * the real runway). Field elevation comes from the terrain tiles when they are on the phone.
 * Returns a short description for a toast, or null when no airport was found.
 */
object GroundDemo {
    /** Ground height (m) the running APPROACH DEMO aims at, from the drawn terrain; shown in the PAPI readout. */
    @Volatile var aimGroundM: Double? = null
    /** [approach]: a 3 deg straight-in to the same runway's first end instead (landing towards its far end). */
    suspend fun start(ctx: Context, flight: FlightDataSource, nav: NavData, approach: Boolean = false): String? = withContext(Dispatchers.IO) {
        val repo = AirportRepository.get(ctx)
        val icao = nav.directTo.from?.ident?.takeIf { it != "POS" }
            ?: FlightPlanStore.all(ctx).firstOrNull { it.to.ident == nav.directTo.to?.ident }?.from?.ident
            ?: run {
                val la = nav.lat; val lo = nav.lon
                if (la == null || lo == null) null
                else repo.nearestAirports(la, lo, count = 1, radiusDeg = 1.0).firstOrNull()?.first?.icao
            }
            ?: return@withContext null

        // 1. OSM runway centreline from the Flight Pack: longest one, start at its first point.
        val osm = runCatching { GroundStore.load(ctx, icao) }.getOrNull()?.features
            ?.filter { it.kind == "runway" && !it.closed && it.pts.size >= 2 }
            ?.maxByOrNull { distanceNm(it.pts.first().first, it.pts.first().second, it.pts.last().first, it.pts.last().second) }
        var start: Pair<Double, Double>? = null
        var hdg = 0.0
        var src = ""
        if (osm != null) {
            val a = osm.pts.first(); val b = osm.pts.last()
            start = a; hdg = initialBearingDeg(a.first, a.second, b.first, b.second)
            src = "runway ${osm.ref ?: ""}".trim()
        } else {
            val d = repo.getDetailsByIcao(icao) ?: return@withContext null
            val rwy = d.runways.firstOrNull { it.closed != 1 && it.le_heading_degT != null }
            hdg = rwy?.le_heading_degT ?: 0.0
            val halfM = (rwy?.length_ft ?: 6000) * 0.3048 / 2
            val p = destinationPoint(d.airport.lat, d.airport.lon, hdg + 180.0, halfM)
            start = p.lat to p.lon
            src = rwy?.le_ident?.let { "runway $it (approx.)" } ?: "airport reference point"
        }
        val s = start ?: return@withContext null
        // Field height as the 3D view draws it (despiked 1' mesh), so the demo sits on the drawn runway and its
        // 3 deg path matches the drawn PAPI; the raw tile value is the fallback.
        // Aim where the PAPI and aiming point are: 400 m in on runways of 2,400 m or more, else 300 m.
        val lenM = osm?.let { distanceNm(it.pts.first().first, it.pts.first().second, it.pts.last().first, it.pts.last().second) * 1852.0 }
        val aimM = if ((lenM ?: 3000.0) >= 2400.0) 400.0 else 300.0
        // For the approach, the ground is taken at the aiming point (abeam the PAPI), where the 3 deg path ends;
        // the threshold can sit a metre or two higher or lower on a sloping runway.
        val g = if (approach) destinationPoint(s.first, s.second, hdg, aimM).let { it.lat to it.lon } else s
        val elevM = runCatching { meshElevM(ctx, g.first, g.second) }.getOrNull()
            ?: runCatching { DemTiles.elevationsFt(ctx, listOf(g))?.firstOrNull() }.getOrNull()?.let { it * 0.3048 } ?: 0.0
        // The path ends on the ground the 3D view actually draws at the aiming point (its terrain mesh), so the
        // drawn PAPI reads 2 red / 2 white all the way down; the tile height above is the fallback (build 250 read
        // 3.35 deg on short final with the separate 7x7 sample).
        aimGroundM = null
        val groundAt: (() -> Double?)? = if (approach) ({
            SpotRenderer.drawnGround?.invoke(g.first, g.second)?.also { aimGroundM = it }
        }) else null
        val glideAt: ((Double, Double) -> Double?)? = if (approach) ({ la, lo -> AirportLayer.glideRef?.invoke(la, lo) }) else null
        withContext(Dispatchers.Main) { flight.startGroundDemo(s.first, s.second, elevM, hdg, approach, aimM, groundAt, glideAt) }
        (if (approach) "APPROACH DEMO · " else "GROUND DEMO · ") + "$icao $src"
    }

    private fun meshElevM(ctx: Context, lat: Double, lon: Double): Double? {
        val step = 1.0 / 60; val n = 7
        val north = Math.round((lat + 3 * step) * 60) / 60.0; val west = Math.round((lon - 3 * step) * 60) / 60.0
        val raw = DemTiles.gridM(ctx, north, west, n, n, step) ?: return null
        val h = com.adityaapte.virtualcockpit.navmath.SpotGround.despike(raw, n)
        return com.adityaapte.virtualcockpit.navmath.SpotGround.meshHeight(h, n, north, west, step, lat, lon)
    }
}
