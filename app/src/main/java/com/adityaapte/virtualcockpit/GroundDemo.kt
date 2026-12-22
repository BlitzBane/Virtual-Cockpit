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
    suspend fun start(ctx: Context, flight: FlightDataSource, nav: NavData, approach: Boolean = false, icaoOverride: String? = null): String? = withContext(Dispatchers.IO) {
        val repo = AirportRepository.get(ctx)
        val icao = icaoOverride ?: nav.directTo.from?.ident?.takeIf { it != "POS" }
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
        val glideAt: ((Double, Double) -> Double?)? = if (approach) ({ la, lo -> AirportGlide.ref?.invoke(la, lo) }) else null
        withContext(Dispatchers.Main) { flight.startGroundDemo(s.first, s.second, elevM, hdg, approach, aimM, groundAt, glideAt) }
        (if (approach) "APPROACH DEMO · " else "GROUND DEMO · ") + "$icao $src"
    }

    enum class Kind(val label: String) { DEPARTURE("Taxi & take-off"), SCENIC("Scenic flight"), ARRIVAL("Landing & taxi in") }

    /**
     * The three demos (Aditya, 16 Dec) at the plan's departure airport (else the nearest one), on its real
     * OpenStreetMap taxiways when the Flight Pack has them. Without taxi data, take-off and landing fall back
     * to the straight runway demos above and the scenic flight uses the runway from the airport database.
     * Returns a toast text, or null when no airport was found.
     */
    suspend fun startFlight(ctx: Context, flight: FlightDataSource, nav: NavData, kind: Kind, icaoOverride: String? = null): String? = withContext(Dispatchers.IO) {
        val repo = AirportRepository.get(ctx)
        val icao = icaoOverride ?: nav.directTo.from?.ident?.takeIf { it != "POS" }
            ?: FlightPlanStore.all(ctx).firstOrNull { it.to.ident == nav.directTo.to?.ident }?.from?.ident
            ?: run {
                val la = nav.lat; val lo = nav.lon
                if (la == null || lo == null) null
                else repo.nearestAirports(la, lo, count = 1, radiusDeg = 1.0).firstOrNull()?.first?.icao
            }
            ?: return@withContext null
        val gd = runCatching { GroundStore.load(ctx, icao) }.getOrNull()
        val layout = gd?.let { g ->
            com.adityaapte.virtualcockpit.navmath.DemoLayout(
                g.lat, g.lon,
                runways = g.features.filter { it.kind == "runway" && !it.closed && it.pts.size >= 2 }.map { it.pts },
                taxiways = g.features.filter { (it.kind == "taxiway" || it.kind == "taxilane") && it.pts.size >= 2 }.map { it.pts },
                gates = contactStands(g),
            )
        }
        val rwy = layout?.runways?.maxByOrNull { distanceNm(it.first().first, it.first().second, it.last().first, it.last().second) }
        val mid = rwy?.let { ((it.first().first + it.last().first) / 2) to ((it.first().second + it.last().second) / 2) }
        val fieldM = mid?.let { m -> runCatching { meshElevM(ctx, m.first, m.second) }.getOrNull()
            ?: runCatching { DemTiles.elevationsFt(ctx, listOf(m))?.firstOrNull() }.getOrNull()?.let { it * 0.3048 } } ?: 0.0
        val df = com.adityaapte.virtualcockpit.navmath.DemoFlights
        val wind = layout?.let { df.windFor(it) }
        val lenM = rwy?.let { distanceNm(it.first().first, it.first().second, it.last().first, it.last().second) * 1852.0 }
        val aimM = if ((lenM ?: 3000.0) >= 2400.0) 400.0 else 300.0
        val traj = layout?.let {
            runCatching {
                when (kind) {
                    Kind.DEPARTURE -> df.departure(it, fieldM, wind)
                    Kind.SCENIC -> df.scenic(it.copy(via = LandmarkStore.showcase(ctx, it.refLat, it.refLon)), fieldM, wind)
                    Kind.ARRIVAL -> df.arrival(it, fieldM, wind, aimM = aimM)
                }
            }.onFailure { e -> android.util.Log.w("GroundDemo", "demo build failed", e) }.getOrNull()
        }
        if (BuildConfig.DEBUG) android.util.Log.i("VCSmoke", "demo $kind $icao rwys=${layout?.runways?.size} taxi=${layout?.taxiways?.size} " +
            "gates=${layout?.gates?.size} field=${"%.0f".format(fieldM)} m -> ${traj?.let { "%.0f s, %s".format(it.durationS, it.notes) } ?: "none"}")
        if (traj == null) {
            // No taxi data: the straight runway demos (scenic needs only a runway, from the airport database).
            if (kind == Kind.SCENIC) {
                val d = repo.getDetailsByIcao(icao) ?: return@withContext null
                val r = d.runways.firstOrNull { it.closed != 1 && it.le_heading_degT != null } ?: return@withContext null
                val hdg = r.le_heading_degT ?: 0.0
                val half = (r.length_ft ?: 8000) * 0.3048 / 2
                val a = destinationPoint(d.airport.lat, d.airport.lon, hdg + 180.0, half)
                val b = destinationPoint(d.airport.lat, d.airport.lon, hdg, half)
                val l = com.adityaapte.virtualcockpit.navmath.DemoLayout(d.airport.lat, d.airport.lon,
                    listOf(listOf(a.lat to a.lon, b.lat to b.lon)), emptyList(), emptyList(),
                    via = LandmarkStore.showcase(ctx, d.airport.lat, d.airport.lon))
                val elev = runCatching { meshElevM(ctx, d.airport.lat, d.airport.lon) }.getOrNull() ?: 0.0
                val tr = df.scenic(l, elev, df.windFor(l)) ?: return@withContext null
                withContext(Dispatchers.Main) { flight.startTrajectoryDemo(tr) }
                return@withContext "${kind.label.uppercase()} · $icao (runway from the airport database)"
            }
            val msg = start(ctx, flight, nav, approach = kind == Kind.ARRIVAL, icaoOverride = icao) ?: return@withContext null
            return@withContext "$msg · no taxi data: download the Flight Pack for the full demo"
        }
        aimGroundM = null
        val aim = rwy?.let { r -> destinationPoint(r.first().first, r.first().second,
            initialBearingDeg(r.first().first, r.first().second, r.last().first, r.last().second), aimM) }
        val groundAt: () -> Double? = {
            val la = aim?.lat; val lo = aim?.lon
            if (la != null && lo != null) SpotRenderer.drawnGround?.invoke(la, lo)?.also { aimGroundM = it } else null
        }
        val glideAt: (Double, Double) -> Double? = { la, lo -> AirportGlide.ref?.invoke(la, lo) }
        withContext(Dispatchers.Main) { flight.startTrajectoryDemo(traj, groundAt, if (kind == Kind.ARRIVAL) glideAt else null) }
        "${kind.label.uppercase()} · $icao · ${traj.notes}"
    }

    private fun meshElevM(ctx: Context, lat: Double, lon: Double): Double? {
        val step = 1.0 / 60; val n = 7
        val north = Math.round((lat + 3 * step) * 60) / 60.0; val west = Math.round((lon - 3 * step) * 60) / 60.0
        val raw = DemTiles.gridM(ctx, north, west, n, n, step) ?: return null
        val h = com.adityaapte.virtualcockpit.navmath.SpotGround.despike(raw, n)
        return com.adityaapte.virtualcockpit.navmath.SpotGround.meshHeight(h, n, north, west, step, lat, lon)
    }

    /**
     * Stands for the demos: contact stands first (a building centroid within 150 m, where the 3D scene puts a jet
     * bridge; the arrival always parked at one remote stand, Fold test build 286), else every stand.
     */
    private fun contactStands(g: GroundData): List<Pair<Double, Double>> {
        val pp = g.features.filter { it.kind == "parking_position" && it.pts.size == 1 }
            .ifEmpty { g.features.filter { it.kind == "gate" && it.pts.size == 1 } }.map { it.pts[0] }
        val kx = 111_320.0 * kotlin.math.cos(Math.toRadians(g.lat)); val kz = 110_574.0
        val bld = g.features.filter { it.closed && it.pts.size >= 4 && it.kind in setOf("terminal", "hangar", "building", "cargo", "storage_tank") }
            .map { f -> val r = f.pts.dropLast(1); r.sumOf { it.first } / r.size to r.sumOf { it.second } / r.size }
        val contact = pp.filter { s -> bld.any { b -> kotlin.math.hypot((b.first - s.first) * kz, (b.second - s.second) * kx) < 150.0 } }
        return contact.ifEmpty { pp }
    }
}
