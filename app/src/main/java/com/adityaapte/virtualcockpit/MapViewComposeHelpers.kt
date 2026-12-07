@file:Suppress("unused")

package com.adityaapte.virtualcockpit

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView

@Composable
fun rememberMapViewWithLifecycle(): MapView {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Texture mode: the map draws like a normal view, so it can be clipped (HSI inset circle),
    // covered by sheets and placed side by side without SurfaceView bleed-through.
    val mapView = remember {
        MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true))
    }

    DisposableEffect(lifecycleOwner, mapView) {
        // Catch-up: if MapView is created after Activity is already RESUMED,
        // DefaultLifecycleObserver would miss ON_CREATE/ON_START/ON_RESUME.
        runCatching { mapView.onCreate(null) }

        val state = lifecycleOwner.lifecycle.currentState
        if (state.isAtLeast(Lifecycle.State.STARTED)) runCatching { mapView.onStart() }
        if (state.isAtLeast(Lifecycle.State.RESUMED)) runCatching { mapView.onResume() }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }

        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // The MapView is remembered by this composable, so it can never be reused after
            // disposal: release it fully instead of leaking a GL context each time a screen closes.
            runCatching { mapView.onPause() }
            runCatching { mapView.onStop() }
            runCatching { mapView.onDestroy() }
        }
    }

    return mapView
}
