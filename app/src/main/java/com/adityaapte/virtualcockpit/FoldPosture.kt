package com.adityaapte.virtualcockpit

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker

/** How the Fly screen arranges its panes. */
enum class FlyLayout {
    /** Cover screen or a phone: one instrument at a time. */
    SINGLE,
    /** Unfolded (or book posture): PFD on the left, MFD on the right. */
    SIDE_BY_SIDE,
    /** Tabletop: half-folded with a horizontal hinge. PFD on the upright half, MFD on the flat half. */
    TABLETOP,
    /** A phone (or the Fold's cover screen) in landscape: PFD fixed on the left, swiped MFD on the right, left rail. */
    COMPACT_LANDSCAPE
}

/** Landscape on a phone-sized screen: wide but short (under 480 dp tall). */
@Composable
fun isCompactLandscape(): Boolean {
    val c = androidx.compose.ui.platform.LocalConfiguration.current
    return c.screenWidthDp > c.screenHeightDp && c.screenHeightDp < 480
}

/** The hinge state, read from Jetpack WindowManager. Null when the device has no fold. */
@Composable
fun rememberFoldingFeature(): FoldingFeature? {
    val activity = LocalContext.current.findActivity() ?: return null
    var feature by remember { mutableStateOf<FoldingFeature?>(null) }
    LaunchedEffect(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { info ->
            feature = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
        }
    }
    return feature
}

fun flyLayoutFor(fold: FoldingFeature?, width: Dp, compactLandscape: Boolean = false): FlyLayout {
    if (fold != null && fold.state == FoldingFeature.State.HALF_OPENED &&
        fold.orientation == FoldingFeature.Orientation.HORIZONTAL
    ) return FlyLayout.TABLETOP
    if (compactLandscape) return FlyLayout.COMPACT_LANDSCAPE
    // 600 dp is Android's medium-width breakpoint: the Fold's inner screen is well above it,
    // the cover screen well below.
    return if (width >= 600.dp) FlyLayout.SIDE_BY_SIDE else FlyLayout.SINGLE
}

internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * Layout with tabletop debounce (15 Dec flight: tabletop flickered on and off near the hinge angle where
 * the Fold switches between HALF_OPENED and FLAT). Entering or leaving TABLETOP waits until the posture has
 * held for [holdMs]; other changes (fold/unfold, rotation) apply at once.
 */
@Composable
fun stableFlyLayout(raw: FlyLayout, holdMs: Long = 900L): FlyLayout {
    var shown by remember { mutableStateOf(raw) }
    LaunchedEffect(raw) {
        if (raw == shown) return@LaunchedEffect
        if (raw == FlyLayout.TABLETOP || shown == FlyLayout.TABLETOP) kotlinx.coroutines.delay(holdMs)
        shown = raw
    }
    return shown
}
