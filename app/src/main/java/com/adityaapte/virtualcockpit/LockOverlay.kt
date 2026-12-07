package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val HOLD_MS = 1200L

/**
 * Touch lock for hand-held use: swallows every touch so a thumb cannot change a setting.
 * The instruments keep updating underneath. Unlock by holding the pill for 1.2 s.
 */
@Composable
fun LockOverlay(onUnlock: () -> Unit) {
    val unlock by rememberUpdatedState(onUnlock)
    val scope = rememberCoroutineScope()
    var progress by remember { mutableFloatStateOf(0f) }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                // Consume everything that reaches the overlay.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    do {
                        val e = awaitPointerEvent()
                        e.changes.forEach { it.consume() }
                    } while (e.changes.any { it.pressed })
                }
            }
    ) {
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                // Sit above the softkey row so the keys stay visible (they are locked anyway).
                .padding(bottom = 72.dp)
                .size(width = 240.dp, height = 52.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Av.panel)
                .border(1.dp, Av.amber, RoundedCornerShape(26.dp))
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val job = scope.launch {
                            val steps = 24
                            for (i in 1..steps) {
                                delay(HOLD_MS / steps)
                                progress = i / steps.toFloat()
                            }
                            unlock()
                        }
                        do {
                            val e = awaitPointerEvent()
                            e.changes.forEach { it.consume() }
                        } while (e.changes.any { it.pressed })
                        job.cancel()
                        progress = 0f
                    }
                }
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(progress)
                    .background(Av.amber.copy(alpha = 0.35f))
            )
            Text(
                "LOCKED · HOLD TO UNLOCK",
                color = Av.amber, fontSize = 13.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}
