package com.adityaapte.virtualcockpit

import android.app.Application
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import org.maplibre.android.MapLibre
import org.maplibre.android.WellKnownTileServer

class VirtualCockpitApp : Application() {

    /** One flight-data source for the whole process, so a recording survives the activity. */
    val flight: FlightDataSource by lazy {
        FlightDataSource(this).also { f ->
            f.onRecordingChanged = { on ->
                if (on) RecordingService.start(this) else RecordingService.stop(this)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this, "DUMMY_KEY", WellKnownTileServer.MapLibre)
        // Bundled world overview map: copy into place once (about a second), off the main thread.
        Thread({ runCatching { BasemapPacks.ensureBundled(this) } }, "bundled-map").start()
    }
}
