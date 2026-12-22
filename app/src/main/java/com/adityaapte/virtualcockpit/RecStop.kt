package com.adityaapte.virtualcockpit

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource

/**
 * REC button press. Starting is one tap; STOPPING needs a second tap within 4 s (12 Dec: a stray tap,
 * likely as the tabletop layout flickered, stopped the recording 86 s after take-off).
 */
object RecStop {
    private var armedAt = 0L

    fun press(ctx: Context, flight: FlightDataSource) {
        if (!flight.nav.value.recording) {
            armedAt = 0L
            // Nothing would be recorded: the sensors and GPS only run with the location permission.
            if (!flight.hasLocationPermission() && !flight.nav.value.isDemo)
                Toast.makeText(ctx, "Recording needs location access", Toast.LENGTH_LONG).show()
            else flight.startRecording("user")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - armedAt < 4000L) {
            armedAt = 0L
            flight.stopRecording("user")
        } else {
            armedAt = now
            Toast.makeText(ctx, "Tap again to stop recording", Toast.LENGTH_SHORT).show()
        }
    }
}
