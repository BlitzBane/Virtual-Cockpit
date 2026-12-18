package com.adityaapte.virtualcockpit

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        AirportEntity::class,
        RunwayEntity::class,
        AirportFrequencyEntity::class,
        NavaidEntity::class
    ],
    version = AirportDatabase.VERSION, // 3: airports.municipality (search by city); 4: cleaned runways (Grok assets2 8b)
    exportSchema = false
)
abstract class AirportDatabase : RoomDatabase() {
    abstract fun dao(): AirportDao

    companion object {
        const val VERSION = 4
        @Volatile private var INSTANCE: AirportDatabase? = null

        fun get(context: Context): AirportDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AirportDatabase::class.java,
                    "airports.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
