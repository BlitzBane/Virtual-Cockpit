package com.adityaapte.virtualcockpit

import android.Manifest
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import org.maplibre.android.MapLibre
import org.maplibre.android.WellKnownTileServer

class MainActivity : ComponentActivity() {

    private lateinit var flight: FlightDataSource
    private var hasPermission by mutableStateOf(false)
    private var askedLocationMs = 0L

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            hasPermission = flight.hasLocationPermission()
            // Refused and no longer explainable: Android will not show the prompt again.
            LocationAccess.blocked = !hasPermission && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
            // Answered without a prompt on screen: go to Android's settings now, instead of asking for a second tap.
            if (LocationAccess.blocked && android.os.SystemClock.uptimeMillis() - askedLocationMs < 500) LocationAccess.openAppSettings(this)
            if (hasPermission) flight.start()
        }

    private val updateFlow =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            AppUpdates.onFlowResult(this, it.resultCode)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppUpdates.attach(this, updateFlow)

        MapLibre.getInstance(applicationContext, "unused", WellKnownTileServer.MapLibre)

        flight = (application as VirtualCockpitApp).flight
        hasPermission = flight.hasLocationPermission()

        WindowCompat.setDecorFitsSystemWindows(window, true)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.BLACK
        window.isStatusBarContrastEnforced = false
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false

        // Keep-screen-on and dim-when-idle follow the switches on Stats for nerds › CONTROLS.
        Features.load(this)
        FirstOfficer.start(application as VirtualCockpitApp)
        AvThemeState.load(this)
        ScreenIdle.onChange = { restartDimTimer() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Features.off.collect { applyScreenPolicy() }
            }
        }

        UiShell.load(this)
        LocationAccess.load(this)
        if (savedInstanceState == null) TestHooks.apply(this, intent)
        setContent {
            AvTheme(mode = AvThemeState.mode) {
                // System bars follow the theme (dark icons on DAYLIGHT's light background).
                val barColors = LocalAvColors.current
                androidx.compose.runtime.SideEffect {
                    @Suppress("DEPRECATION")
                    window.statusBarColor = barColors.bg.toArgb()
                    WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = barColors.isLight
                }
                Surface(color = LocalAvColors.current.bg) {
                    // Settings › Interface picks the shell: 205 layout (default) or GLASS DECK.
                    val glassDeck by UiShell.glassDeck.collectAsState()
                    val root: @androidx.compose.runtime.Composable (FlightDataSource, Boolean, () -> Unit) -> Unit =
                        if (glassDeck) { f, p, r -> com.adityaapte.virtualcockpit.ui.reimagined.GlassDeckRoot(f, p, r) }
                        else { f, p, r -> AppRoot(f, p, r) }
                    val withoutLocation = !hasPermission && LocationAccess.skipped
                    Column(Modifier.fillMaxSize()) {
                        val stripInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                        if (withoutLocation) NoLocationStrip(::askForLocation, Modifier.windowInsetsPadding(stripInsets))
                        // The strip already took the top inset, so the shell below must not add it again.
                        val shell = if (withoutLocation) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)) else Modifier
                        Box(shell.weight(1f).fillMaxWidth()) {
                            root(flight, hasPermission || LocationAccess.skipped, ::askForLocation)
                        }
                    }
                }
            }
        }
    }

    private fun askForLocation() {
        if (LocationAccess.blocked) { LocationAccess.openAppSettings(this); return }
        askedLocationMs = android.os.SystemClock.uptimeMillis()
        requestPermissions.launch(
            buildList {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                // The recording notification needs this on Android 13+.
                if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }.toTypedArray()
        )
    }

    // Rotation 90 <-> 270 does not raise a configuration change, so listen to the display itself.
    private val displayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        // Not applyScreenPolicy() here: brightness changes also raise display events, which would undo the dim.
        override fun onDisplayChanged(displayId: Int) = pushDisplayRotation()
    }

    @Suppress("DEPRECATION")
    private fun pushDisplayRotation() {
        flight.setDisplayRotation(windowManager.defaultDisplay.rotation)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        pushDisplayRotation()
        applyScreenPolicy()   // fold/unfold moves the window to the other panel: re-assert and brighten
    }

    override fun onResume() {
        super.onResume()
        pushDisplayRotation()
        getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.registerDisplayListener(displayListener, null)
        applyScreenPolicy()
        hasPermission = flight.hasLocationPermission()
        flight.setUiVisible(true)
        askNotificationPermissionOnce()
        AppUpdates.refresh(this)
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
        dimHandler.removeCallbacks(dimRunnable)
        // Privacy: never keep the microphone open behind the user's back.
        CabinSensors.setSound(this, false)
        // Sensors keep running while a flight is being recorded (foreground service).
        flight.setUiVisible(false)
    }

    // ---------------- screen on / dim when idle ----------------

    private val dimHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var dimmed = false
    private val dimRunnable = Runnable { setDimmed(true) }

    private fun setDimmed(on: Boolean) {
        if (dimmed == on) return
        dimmed = on
        window.attributes = window.attributes.apply {
            screenBrightness = if (on) 0.08f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    /** Applies the keep-screen-on switch (the window flag plus the view flag, so dialogs keep it too) and restarts the idle-dim timer. */
    private fun applyScreenPolicy() {
        val keep = Features.isOn(AppFeature.KEEP_SCREEN_ON)
        if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.keepScreenOn = keep
        // Folding a Samsung Fold sends apps to the cover-screen lock unless "Continue apps on cover screen"
        // is set; showing over the lock screen keeps the cockpit (and its screen-on flag) up when folded.
        // Unlocking is still needed to leave the app.
        setShowWhenLocked(keep)
        restartDimTimer()
    }

    private fun restartDimTimer() {
        dimHandler.removeCallbacks(dimRunnable)
        setDimmed(false)
        if (Features.isOn(AppFeature.KEEP_SCREEN_ON) && Features.isOn(AppFeature.SCREEN_DIM) && ScreenIdle.holds == 0)
            dimHandler.postDelayed(dimRunnable, 120_000L)
    }

    private var swallowGesture = false

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            // The first touch on a dimmed screen only brightens it (the whole gesture is swallowed).
            swallowGesture = dimmed
            restartDimTimer()
        }
        if (swallowGesture) {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_UP || ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL) swallowGesture = false
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        super.onDestroy()
        AppUpdates.detach(updateFlow)
        // The FlightDataSource belongs to the process (VirtualCockpitApp), not to this activity.
    }
}

/** Full-screen dialogs (own window, touches bypass the activity) hold off the idle dim while open. */
object ScreenIdle {
    @Volatile var holds = 0
        private set
    var onChange: (() -> Unit)? = null
    fun hold(on: Boolean) { holds = (holds + if (on) 1 else -1).coerceAtLeast(0); onChange?.invoke() }
}
