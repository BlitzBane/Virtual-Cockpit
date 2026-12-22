package com.adityaapte.virtualcockpit

import android.app.Application
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import org.maplibre.android.MapLibre
import org.maplibre.android.WellKnownTileServer

class VirtualCockpitApp : Application() {

    /** One flight-data source for the whole process, so a recording survives the activity. */
    val flight: FlightDataSource by lazy {
        FlightDataSource(this).also { f ->
            // Location foreground service while recording, DEMO or an active route needs the
            // process alive in the background (app switch, screen off).
            // Changes are coalesced (250 ms) so a quick start-then-stop never reaches Android: stopping
            // a service before its startForeground() crashes the app (build 194).
            f.onRecordingError = { msg -> android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show() }
            f.onKeepAliveChanged = { keep, recording ->
                wanted = keep to recording
                handler.removeCallbacks(applyKeepAlive)
                handler.postDelayed(applyKeepAlive, 250)
            }
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var wanted: Pair<Boolean, Boolean> = false to false
    private var applied: Pair<Boolean, Boolean>? = null
    private val applyKeepAlive = Runnable {
        val w = wanted
        if (w == applied && (w.first == RecordingService.isRunning)) return@Runnable
        // A location foreground service can't be started from the background: wait for the UI.
        if (w.first && !RecordingService.isRunning && !flight.uiShown) { applied = null; return@Runnable }
        // Without the location permission startForeground(location) throws, and a foreground start that never
        // reaches startForeground() crashes the app.
        if (w.first && !flight.hasLocationPermission()) { applied = null; return@Runnable }
        applied = w
        if (w.first) RecordingService.start(this, w.second) else RecordingService.stop(this)
    }

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this, "DUMMY_KEY", WellKnownTileServer.MapLibre)
        runCatching { BasemapPacks.clearOldOnlineTiles(this) }
        // Bundled world overview map: copy into place once (about a second), off the main thread.
        Thread({ runCatching { BasemapPacks.ensureBundled(this) } }, "bundled-map").start()
    }
}
