package com.adityaapte.virtualcockpit

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.roundToInt

data class AirportDetails(
    val airport: AirportEntity,
    val runways: List<RunwayEntity>,
    val frequencies: List<AirportFrequencyEntity>,
    val navaids: List<NavaidEntity>
)

class AirportRepository private constructor(
    private val context: Context,
    private val dao: AirportDao
) {
    companion object {
        @Volatile private var INSTANCE: AirportRepository? = null

        fun get(context: Context): AirportRepository =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: AirportRepository(
                    context.applicationContext,
                    AirportDatabase.get(context).dao()
                ).also { INSTANCE = it }
            }
    }

    private val seedLock = kotlinx.coroutines.sync.Mutex()
    private val prefs = context.getSharedPreferences("airport_db", Context.MODE_PRIVATE)
    /** Marker written only after every table is fully seeded; tied to the DB schema version. */
    private val seedKey = "seed_complete_v${AirportDatabase.VERSION}"
    // Checked against the tables once per process: the marker alone can outlive the tables. A debug
    // build with an older schema in between (4 -> 3 -> 4) leaves seed_complete_v4 set while Room's
    // destructive migration empties every table, and search then finds no airport at all.
    @Volatile private var seeded = false

    /**
     * Builds the airport database from the bundled CSVs. A seed cut short (app killed, phone call)
     * leaves no "complete" marker, so the next call wipes the partial tables and seeds again;
     * callers wait for the seed rather than reading half a table.
     */
    suspend fun ensureSeededFromAssets() = withContext(Dispatchers.IO) {
        if (seeded) return@withContext
        seedLock.withLock {
            if (seeded) return@withLock
            if (prefs.getBoolean(seedKey, false) && dao.countAirports() > 0 && dao.countRunways() > 0) {
                seeded = true
                return@withLock
            }
            prefs.edit().clear().commit()
            AirportDatabase.get(context).clearAllTables()
            seedAirportsIfNeeded()
            seedRunwaysIfNeeded()
            seedFrequenciesIfNeeded()
            seedNavaidsIfNeeded()
            prefs.edit().putBoolean(seedKey, true).commit()
            seeded = true
        }
    }

    suspend fun queryVisible(
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        zoom: Double
    ): List<AirportEntity> = withContext(Dispatchers.IO) {

        // Declutter by size as the map zooms out. Without a type filter and order, the row limit used
        // to keep whichever rows the lat index returned first: every dot bunched on one side.
        val (types, limit) = when {
            zoom < 5.0 -> listOf("large_airport") to 400
            zoom < 7.0 -> listOf("large_airport", "medium_airport") to 600
            zoom < 9.0 -> listOf("large_airport", "medium_airport", "small_airport") to 900
            else -> listOf("large_airport", "medium_airport", "small_airport", "heliport", "seaplane_base") to 1500
        }

        // Zoomed out, the bounds cover most of the table: a scan + sort took long enough that the
        // next camera move cancelled it, so only the last zoomed-in result (VOMM) stayed on screen.
        // Large and medium airports are kept in memory and filtered here instead.
        if (zoom < 7.0) {
            val big = bigAirports ?: dao.byTypes(listOf("large_airport", "medium_airport")).sortedBy {
                if (it.type == "large_airport") 0 else 1
            }.also { bigAirports = it }
            fun inLon(lon: Double) = if (west <= east) lon in west..east else lon >= west || lon <= east
            return@withContext big.asSequence()
                .filter { it.type in types && it.lat in south..north && inLon(it.lon) }
                .take(limit).toList()
        }

        if (west <= east) {
            dao.inBoundsTyped(south, north, west, east, types, limit)
        } else {
            val left = dao.inBoundsTyped(south, north, west, 180.0, types, limit)
            val right = dao.inBoundsTyped(south, north, -180.0, east, types, limit)
            (left + right).distinctBy { it.id }.take(limit)
        }
    }

    @Volatile private var bigAirports: List<AirportEntity>? = null

    suspend fun getDetailsByIcao(icao: String): AirportDetails? = withContext(Dispatchers.IO) {
        val airport = dao.airportByIcao(icao) ?: return@withContext null
        val runways = dao.runwaysByAirport(icao)
        val freqs = dao.freqsByAirport(icao)
        val navaids = dao.navaidsByAssociatedAirport(icao)
        AirportDetails(airport, runways, freqs, navaids)
    }

    /** Airport by ICAO (or IATA) code, as a route waypoint. Seeds the database first if needed. */
    suspend fun findWaypoint(code: String): com.adityaapte.virtualcockpit.flightdata.Waypoint? = withContext(Dispatchers.IO) {
        ensureSeededFromAssets()
        val c = code.trim().uppercase()
        val a = dao.airportByIcao(c) ?: (if (c.length == 3) dao.airportByIata(c) else null) ?: return@withContext null
        com.adityaapte.virtualcockpit.flightdata.Waypoint(a.icao ?: c, a.name, a.lat, a.lon)
    }

    /** Airport by IATA code only (boarding passes carry IATA codes). */
    suspend fun findByIata(iata: String): com.adityaapte.virtualcockpit.flightdata.Waypoint? = withContext(Dispatchers.IO) {
        ensureSeededFromAssets()
        val a = dao.airportByIata(iata.trim().uppercase()) ?: return@withContext null
        com.adityaapte.virtualcockpit.flightdata.Waypoint(a.icao ?: iata, a.name, a.lat, a.lon)
    }

    /**
     * Airports matching what the user is typing: ICAO/IATA prefix, or any part of the name or city.
     * Exact codes first, then big airports before small ones.
     */
    suspend fun searchAirports(query: String, limit: Int = 8): List<AirportEntity> = withContext(Dispatchers.IO) {
        ensureSeededFromAssets()
        val q = query.trim()
        if (q.length < 2) return@withContext emptyList()
        dao.search(q.uppercase(), limit)
    }

    /**
     * Nearest airport to a point, preferring airports with scheduled-size types, within [radiusDeg].
     * Returns the airport and its distance in NM, or null.
     */
    suspend fun nearestAirports(
        lat: Double, lon: Double, count: Int = 5, radiusDeg: Double = 1.5,
        types: Set<String> = setOf("large_airport", "medium_airport", "small_airport")
    ): List<Pair<AirportEntity, Double>> = withContext(Dispatchers.IO) {
        ensureSeededFromAssets()
        // Degrees of longitude shrink towards the poles, and the box may cross the 180 degree meridian.
        val dLon = radiusDeg * maxOf(1.2, 1.0 / maxOf(kotlin.math.cos(Math.toRadians(lat)), 0.05))
        val w = lon - dLon; val e = lon + dLon
        val rows = when {
            w < -180 -> dao.inBounds(lat - radiusDeg, lat + radiusDeg, -180.0, e, 4000) + dao.inBounds(lat - radiusDeg, lat + radiusDeg, w + 360, 180.0, 4000)
            e > 180 -> dao.inBounds(lat - radiusDeg, lat + radiusDeg, w, 180.0, 4000) + dao.inBounds(lat - radiusDeg, lat + radiusDeg, -180.0, e - 360, 4000)
            else -> dao.inBounds(lat - radiusDeg, lat + radiusDeg, w, e, 4000)
        }
        rows.distinctBy { it.id }
            .filter { it.type in types && !it.icao.isNullOrBlank() }
            .map { it to com.adityaapte.virtualcockpit.navmath.distanceNm(lat, lon, it.lat, it.lon) }
            .sortedBy { it.second }
            .take(count)
    }

    // ------------------ Seeding ------------------

    private suspend fun seedAirportsIfNeeded() {
        if (dao.countAirports() > 0) return

        context.assets.open("airports.csv").use { input ->
            BufferedReader(InputStreamReader(input)).use { br ->
                val header = br.readLine() ?: return
                val idx = header.splitCsv().withIndex().associate { it.value.trim() to it.index }
                fun col(name: String) = idx[name] ?: -1

                val iId = col("id")
                val iType = col("type")
                val iName = col("name")
                val iLat = col("latitude_deg")
                val iLon = col("longitude_deg")
                val iIata = col("iata_code")
                val iIdent = col("ident")
                val iCountry = col("iso_country")
                val iCity = col("municipality")

                val batch = ArrayList<AirportEntity>(2000)

                while (true) {
                    val line = br.readLine() ?: break
                    val parts = line.splitCsv()
                    if (parts.size < 10) continue

                    val id = parts.getOrNull(iId)?.toLongOrNull() ?: continue
                    val type = parts.getOrNull(iType).orEmpty()
                    if (!type.contains("airport", ignoreCase = true)) continue

                    val lat = parts.getOrNull(iLat)?.toDoubleOrNull() ?: continue
                    val lon = parts.getOrNull(iLon)?.toDoubleOrNull() ?: continue

                    batch.add(
                        AirportEntity(
                            id = id,
                            type = type,
                            name = parts.getOrNull(iName).orEmpty(),
                            lat = lat,
                            lon = lon,
                            iata = parts.getOrNull(iIata)?.trim()?.takeIf { it.isNotEmpty() },
                            icao = parts.getOrNull(iIdent)?.trim()?.takeIf { it.isNotEmpty() },
                            country = parts.getOrNull(iCountry)?.trim(),
                            municipality = parts.getOrNull(iCity)?.trim()?.takeIf { it.isNotEmpty() }
                        )
                    )

                    if (batch.size >= 2000) {
                        dao.insertAirports(batch)
                        batch.clear()
                    }
                }

                if (batch.isNotEmpty()) dao.insertAirports(batch)
            }
        }
    }

    private suspend fun seedRunwaysIfNeeded() {
        if (dao.countRunways() > 0) return

        context.assets.open("runways.csv").use { input ->
            BufferedReader(InputStreamReader(input)).use { br ->
                val header = br.readLine() ?: return
                val idx = header.splitCsv().withIndex().associate { it.value.trim() to it.index }
                fun col(name: String) = idx[name] ?: -1

                val iId = col("id")
                val iAirportRef = col("airport_ref")
                val iAirportIdent = col("airport_ident")
                val iLen = col("length_ft")
                val iWid = col("width_ft")
                val iSurface = col("surface")
                val iLighted = col("lighted")
                val iClosed = col("closed")
                val iLeIdent = col("le_ident")
                val iLeHdg = col("le_heading_degT")
                val iHeIdent = col("he_ident")
                val iHeHdg = col("he_heading_degT")

                val batch = ArrayList<RunwayEntity>(3000)

                while (true) {
                    val line = br.readLine() ?: break
                    val p = line.splitCsv()
                    val id = p.getOrNull(iId)?.toLongOrNull() ?: continue

                    batch.add(
                        RunwayEntity(
                            id = id,
                            airport_ref = p.getOrNull(iAirportRef)?.toLongOrNull(),
                            airport_ident = p.getOrNull(iAirportIdent)?.trim()?.takeIf { it.isNotEmpty() },
                            length_ft = p.getOrNull(iLen)?.toDoubleOrNull()?.roundToInt(),
                            width_ft = p.getOrNull(iWid)?.toDoubleOrNull()?.roundToInt(),
                            surface = p.getOrNull(iSurface)?.trim(),
                            lighted = p.getOrNull(iLighted)?.toIntOrNull(),
                            closed = p.getOrNull(iClosed)?.toIntOrNull(),
                            le_ident = p.getOrNull(iLeIdent)?.trim(),
                            le_heading_degT = p.getOrNull(iLeHdg)?.toDoubleOrNull(),
                            he_ident = p.getOrNull(iHeIdent)?.trim(),
                            he_heading_degT = p.getOrNull(iHeHdg)?.toDoubleOrNull()
                        )
                    )

                    if (batch.size >= 3000) {
                        dao.insertRunways(batch)
                        batch.clear()
                    }
                }

                if (batch.isNotEmpty()) dao.insertRunways(batch)
            }
        }
    }

    private suspend fun seedFrequenciesIfNeeded() {
        if (dao.countFrequencies() > 0) return

        context.assets.open("airport-frequencies.csv").use { input ->
            BufferedReader(InputStreamReader(input)).use { br ->
                val header = br.readLine() ?: return
                val idx = header.splitCsv().withIndex().associate { it.value.trim() to it.index }
                fun col(name: String) = idx[name] ?: -1

                val iId = col("id")
                val iAirportRef = col("airport_ref")
                val iAirportIdent = col("airport_ident")
                val iType = col("type")
                val iDesc = col("description")
                val iFreq = col("frequency_mhz")

                val batch = ArrayList<AirportFrequencyEntity>(3000)

                while (true) {
                    val line = br.readLine() ?: break
                    val p = line.splitCsv()
                    val id = p.getOrNull(iId)?.toLongOrNull() ?: continue

                    batch.add(
                        AirportFrequencyEntity(
                            id = id,
                            airport_ref = p.getOrNull(iAirportRef)?.toLongOrNull(),
                            airport_ident = p.getOrNull(iAirportIdent)?.trim()?.takeIf { it.isNotEmpty() },
                            type = p.getOrNull(iType)?.trim(),
                            description = p.getOrNull(iDesc)?.trim(),
                            frequency_mhz = p.getOrNull(iFreq)?.toDoubleOrNull()
                        )
                    )

                    if (batch.size >= 3000) {
                        dao.insertFrequencies(batch)
                        batch.clear()
                    }
                }

                if (batch.isNotEmpty()) dao.insertFrequencies(batch)
            }
        }
    }

    private suspend fun seedNavaidsIfNeeded() {
        if (dao.countNavaids() > 0) return

        context.assets.open("navaids.csv").use { input ->
            BufferedReader(InputStreamReader(input)).use { br ->
                val header = br.readLine() ?: return
                val idx = header.splitCsv().withIndex().associate { it.value.trim() to it.index }
                fun col(name: String) = idx[name] ?: -1

                val iId = col("id")
                val iIdent = col("ident")
                val iName = col("name")
                val iType = col("type")
                val iFreq = col("frequency_khz")
                val iLat = col("latitude_deg")
                val iLon = col("longitude_deg")
                val iAssoc = col("associated_airport")

                val batch = ArrayList<NavaidEntity>(3000)

                while (true) {
                    val line = br.readLine() ?: break
                    val p = line.splitCsv()
                    val id = p.getOrNull(iId)?.toLongOrNull() ?: continue

                    batch.add(
                        NavaidEntity(
                            id = id,
                            ident = p.getOrNull(iIdent)?.trim(),
                            name = p.getOrNull(iName)?.trim(),
                            type = p.getOrNull(iType)?.trim(),
                            frequency_khz = p.getOrNull(iFreq)?.toDoubleOrNull(),
                            latitude_deg = p.getOrNull(iLat)?.toDoubleOrNull(),
                            longitude_deg = p.getOrNull(iLon)?.toDoubleOrNull(),
                            associated_airport = p.getOrNull(iAssoc)?.trim()?.takeIf { it.isNotEmpty() }
                        )
                    )

                    if (batch.size >= 3000) {
                        dao.insertNavaids(batch)
                        batch.clear()
                    }
                }

                if (batch.isNotEmpty()) dao.insertNavaids(batch)
            }
        }
    }
}

private fun String.splitCsv(): List<String> {
    val out = ArrayList<String>()
    val sb = StringBuilder()
    var inQuotes = false
    var i = 0

    while (i < length) {
        val ch = this[i]
        when (ch) {
            '"' -> {
                if (inQuotes && i + 1 < length && this[i + 1] == '"') {
                    sb.append('"'); i++
                } else inQuotes = !inQuotes
            }
            ',' -> if (inQuotes) sb.append(ch) else {
                out.add(sb.toString()); sb.setLength(0)
            }
            else -> sb.append(ch)
        }
        i++
    }
    out.add(sb.toString())
    return out
}
