package com.adityaapte.virtualcockpit.ui.reimagined.sheet

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.ui.reimagined.state.SheetDetent
import com.adityaapte.virtualcockpit.ui.reimagined.theme.*
import kotlinx.coroutines.launch
import kotlin.math.abs


/** Pure detent physics (SPEC §5A.3), JVM-tested. Heights are the visible sheet height in px. */
object SheetPhysics {
    const val PROJECTION_S = 0.18f
    const val DISMISS_VELOCITY_DP = 1200f

    fun heightOf(d: SheetDetent, containerPx: Float, peekPx: Float): Float = when (d) {
        SheetDetent.PEEK -> peekPx
        SheetDetent.HALF -> containerPx * 0.5f
        SheetDetent.FULL -> containerPx * 0.92f
    }

    /**
     * Where a released sheet settles: project the visible height forward by velocity x 0.18 s and snap
     * to the nearest detent; a downward fling faster than 1200 dp/s from (near) PEEK dismisses (null).
     * [velocityUp] is px/s, positive when the sheet grows.
     */
    fun settle(heightPx: Float, velocityUp: Float, containerPx: Float, peekPx: Float, density: Float): SheetDetent? {
        val vDp = velocityUp / density
        if (vDp < -DISMISS_VELOCITY_DP && heightPx <= heightOf(SheetDetent.HALF, containerPx, peekPx)) return null
        if (heightPx < peekPx * 0.6f && vDp <= 0f) return null
        val target = heightPx + velocityUp * PROJECTION_S
        return SheetDetent.entries.minBy { abs(heightOf(it, containerPx, peekPx) - target) }
    }
}

/**
 * Frosted avionics sheet: bottom sheet with spring detents (or a 400 dp right rail when [rail]).
 * The grabber row owns the drag, so map/SPOT gestures underneath and scroll gestures in the content
 * never fight it.
 */
@Composable
fun GlassSheet(
    title: String,
    detent: SheetDetent,
    onDetent: (SheetDetent) -> Unit,
    onDismiss: () -> Unit,
    rail: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val t = G.t
    if (rail) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            Column(
                Modifier.padding(GlassTouch.edgeInset).width(400.dp).fillMaxHeight()
                    .glass(GlassShapes.sheetSide, GlassElevation.E3, strong = true)
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                SheetHeader(title, onDismiss)
                Box(Modifier.weight(1f).fillMaxWidth()) { Column(Modifier.fillMaxSize(), content = content) }
            }
        }
        return
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val container = constraints.maxHeight.toFloat()
        val peek = with(density) { 96.dp.toPx() }
        val h = remember { Animatable(0f) }
        val scope = rememberCoroutineScope()
        val spec = spring<Float>(dampingRatio = 0.82f, stiffness = 380f)
        LaunchedEffect(detent, container) { h.animateTo(SheetPhysics.heightOf(detent, container, peek), spec) }
        val tracker = remember { VelocityTracker() }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .height(with(density) { h.value.coerceAtLeast(0f).toDp() })
                .glass(GlassShapes.sheet, GlassElevation.E3, strong = true)
                .pointerInput(Unit) { detectTapGestures { } }
        ) {
            Column(
                Modifier.fillMaxWidth().pointerInput(container) {
                    detectVerticalDragGestures(
                        onDragStart = { tracker.resetTracking() },
                        onVerticalDrag = { change, dy ->
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            scope.launch { h.snapTo((h.value - dy).coerceIn(0f, container * 0.95f)) }
                        },
                        onDragEnd = {
                            val vUp = -tracker.calculateVelocity().y
                            val d = SheetPhysics.settle(h.value, vUp, container, peek, density.density)
                            if (d == null) scope.launch { h.animateTo(0f, spec); onDismiss() }
                            else scope.launch { h.animateTo(SheetPhysics.heightOf(d, container, peek), spec); onDetent(d) }
                        },
                    )
                }
            ) {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(44.dp, 5.dp).background(t.inkFaint, RoundedCornerShape(3.dp)))
                }
                SheetHeader(title, onDismiss)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) { Column(Modifier.fillMaxSize(), content = content) }
        }
    }
}

@Composable
private fun SheetHeader(title: String, onDismiss: () -> Unit) {
    val t = G.t
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title.uppercase(), style = GlassType.label, color = t.inkDim, modifier = Modifier.weight(1f))
        Box(
            Modifier.size(GlassTouch.min).clickable(remember { MutableInteractionSource() }, null) { onDismiss() }
                .semantics { contentDescription = "Close $title" },
            contentAlignment = Alignment.Center
        ) { Text("✕", style = GlassType.title, color = t.inkDim) }
    }
}

