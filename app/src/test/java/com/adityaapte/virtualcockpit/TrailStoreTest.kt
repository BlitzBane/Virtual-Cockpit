package com.adityaapte.virtualcockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TrailStoreTest {
    @Test fun aDemoLeavesTheRealTrailAlone() {
        val t = 1_000_000L
        TrailStore.append(13.0, 80.0, t)
        TrailStore.append(13.1, 80.1, t + 1000)
        assertFalse(TrailStore.append(13.1, 80.1, t + 2000))   // not moved
        val real = TrailStore.points.value
        assertEquals(2, real.size)

        TrailStore.setDemo(true)
        assertEquals(0, TrailStore.points.value.size)
        repeat(4000) { TrailStore.append(-33.0 + it * 0.001, 151.0, t + 3000 + it) }
        assertEquals(3000, TrailStore.points.value.size)       // capped

        TrailStore.setDemo(false)
        assertEquals(real, TrailStore.points.value)
    }
}
