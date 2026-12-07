package com.adityaapte.virtualcockpit

import android.Manifest
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import org.maplibre.android.MapLibre
import org.maplibre.android.WellKnownTileServer

class MainActivity : ComponentActivity() {

    private lateinit var flight: FlightDataSource
    private var hasPermission by mutableStateOf(false)

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            hasPermission = flight.hasLocationPermission()
            if (hasPermission) flight.start()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        MapLibre.getInstance(applicationContext, "unused", WellKnownTileServer.MapLibre)

        flight = FlightDataSource(this)
        hasPermission = flight.hasLocationPermission()

        WindowCompat.setDecorFitsSystemWindows(window, true)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.BLACK
        window.isStatusBarContrastEnforced = false
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false

        setContent {
            MaterialTheme {
                Surface(color = Color.Black) {
                    AppRoot(
                        flight = flight,
                        hasPermission = hasPermission,
                        onRequestPermission = {
                            requestPermissions.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        }
                    )
                }
            }
        }
    }

    // Rotation 90 <-> 270 does not raise a configuration change, so listen to the display itself.
    private val displayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) = pushDisplayRotation()
    }

    @Suppress("DEPRECATION")
    private fun pushDisplayRotation() {
        flight.setDisplayRotation(windowManager.defaultDisplay.rotation)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        pushDisplayRotation()
    }

    override fun onResume() {
        super.onResume()
        pushDisplayRotation()
        getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.registerDisplayListener(displayListener, null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hasPermission = flight.hasLocationPermission()
        flight.start()
    }

    override fun onPause() {
        super.onPause()
        getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.unregisterDisplayListener(displayListener)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        flight.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        flight.close()
    }
}
