package com.adityaapte.virtualcockpit

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface AirportDao {

    // Airports
    @Query("SELECT COUNT(*) FROM airports")
    suspend fun countAirports(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAirports(items: List<AirportEntity>)

    @Query("""
        SELECT * FROM airports
        WHERE lat BETWEEN :south AND :north
          AND lon BETWEEN :west AND :east
        LIMIT :limit
    """)
    suspend fun inBounds(
        south: Double,
        north: Double,
        west: Double,
        east: Double,
        limit: Int
    ): List<AirportEntity>

    /** Visible airports of the given types, biggest first (so a limit drops small fields, not a whole region). */
    @Query("""
        SELECT * FROM airports
        WHERE lat BETWEEN :south AND :north
          AND lon BETWEEN :west AND :east
          AND type IN (:types)
        ORDER BY CASE type WHEN 'large_airport' THEN 0 WHEN 'medium_airport' THEN 1 WHEN 'small_airport' THEN 2 ELSE 3 END
        LIMIT :limit
    """)
    suspend fun inBoundsTyped(
        south: Double, north: Double, west: Double, east: Double, types: List<String>, limit: Int
    ): List<AirportEntity>

    /** Every airport of the given types (large + medium is ~5,000 rows: cached for zoomed-out maps). */
    @Query("SELECT * FROM airports WHERE type IN (:types)")
    suspend fun byTypes(types: List<String>): List<AirportEntity>

    @Query("SELECT * FROM airports WHERE icao = :icao LIMIT 1")
    suspend fun airportByIcao(icao: String): AirportEntity?

    @Query("""
        SELECT * FROM airports
        WHERE type IN ('large_airport', 'medium_airport', 'small_airport')
          AND icao IS NOT NULL
          AND (icao LIKE :q || '%' OR iata LIKE :q || '%' OR name LIKE '%' || :q || '%' OR municipality LIKE '%' || :q || '%')
        ORDER BY
          CASE WHEN icao = :q OR iata = :q THEN 0 WHEN icao LIKE :q || '%' THEN 1 ELSE 2 END,
          CASE type WHEN 'large_airport' THEN 0 WHEN 'medium_airport' THEN 1 ELSE 2 END,
          name
        LIMIT :limit
    """)
    suspend fun search(q: String, limit: Int): List<AirportEntity>

    @Query("SELECT * FROM airports WHERE iata = :iata LIMIT 1")
    suspend fun airportByIata(iata: String): AirportEntity?

    // Runways
    @Query("SELECT COUNT(*) FROM runways")
    suspend fun countRunways(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRunways(items: List<RunwayEntity>)

    @Query("""
        SELECT * FROM runways
        WHERE airport_ident = :icao
        ORDER BY length_ft DESC
    """)
    suspend fun runwaysByAirport(icao: String): List<RunwayEntity>

    // Frequencies
    @Query("SELECT COUNT(*) FROM airport_frequencies")
    suspend fun countFrequencies(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFrequencies(items: List<AirportFrequencyEntity>)

    @Query("""
        SELECT * FROM airport_frequencies
        WHERE airport_ident = :icao
        ORDER BY type ASC, frequency_mhz ASC
    """)
    suspend fun freqsByAirport(icao: String): List<AirportFrequencyEntity>

    // Navaids
    @Query("SELECT COUNT(*) FROM navaids")
    suspend fun countNavaids(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNavaids(items: List<NavaidEntity>)

    @Query("""
        SELECT * FROM navaids
        WHERE associated_airport = :icao
        ORDER BY type ASC, ident ASC
        LIMIT 50
    """)
    suspend fun navaidsByAssociatedAirport(icao: String): List<NavaidEntity>

    @Query("""
        SELECT * FROM navaids
        WHERE latitude_deg BETWEEN :south AND :north AND longitude_deg BETWEEN :west AND :east
          AND type IN ('VOR', 'VOR-DME', 'VORTAC')
    """)
    suspend fun vorsInBox(south: Double, north: Double, west: Double, east: Double): List<NavaidEntity>
}
