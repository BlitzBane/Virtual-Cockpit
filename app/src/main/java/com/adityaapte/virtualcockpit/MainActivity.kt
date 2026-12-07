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

        flight = (application as VirtualCockpitApp).flight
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
                                buildList {
                                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                    // The recording notification needs this on Android 13+.
                                    if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                                }.toTypedArray()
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
        flight.setUiVisible(true)
        askNotificationPermissionOnce()
    }

    private var askedNotifications = false
    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** The recording notification (and with it the Stop action) is hidden on Android 13+ until granted. */
    private fun askNotificationPermissionOnce() {
        if (askedNotifications || android.os.Build.VERSION.SDK_INT < 33 || !hasPermission) return
        askedNotifications = true
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onPause() {
        super.onPause()
        getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.unregisterDisplayListener(displayListener)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Sensors keep running while a flight is being recorded (foreground service).
        flight.setUiVisible(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        // The FlightDataSource belongs to the process (VirtualCockpitApp), not to this activity.
    }
}
