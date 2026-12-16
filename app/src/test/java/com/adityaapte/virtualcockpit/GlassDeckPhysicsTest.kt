package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.ui.reimagined.HingeSplit
import com.adityaapte.virtualcockpit.ui.reimagined.hud.HudFormat
import com.adityaapte.virtualcockpit.ui.reimagined.sheet.SheetPhysics
import com.adityaapte.virtualcockpit.ui.reimagined.state.SheetDetent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GlassDeckPhysicsTest {
    private val c = 2000f; private val peek = 288f; private val d = 3f

    @Test fun sheetSnapsToNearestProjectedDetent() {
        assertEquals(SheetDetent.HALF, SheetPhysics.settle(1050f, 0f, c, peek, d))
        assertEquals(SheetDetent.FULL, SheetPhysics.settle(1300f, 3000f, c, peek, d))   // +540 px projection
        assertEquals(SheetDetent.PEEK, SheetPhysics.settle(500f, -600f, c, peek, d))
    }

    @Test fun fastDownFlingFromLowDismisses() {
        assertNull(SheetPhysics.settle(400f, -1300f * d, c, peek, d))
        assertEquals(SheetDetent.HALF, SheetPhysics.settle(1800f, -1300f * d, c, peek, d))
    }

    @Test fun hingeSplitDetentsAndCollapse() {
        assertNull(HingeSplit.settle(0.2f)); assertEquals(0.33f, HingeSplit.settle(0.25f)!!, 0f)
        assertEquals(0.5f, HingeSplit.settle(0.45f)!!, 0f); assertEquals(0.67f, HingeSplit.settle(0.75f)!!, 0f)
        assertEquals(HingeSplit.LEFT_FULL, HingeSplit.settle(0.8f)!!, 0f)
    }

    @Test fun hudFormatting() {
        assertEquals("FL350", HudFormat.alt(35_000.0)); assertEquals("4,500", HudFormat.alt(4_500.0)); assertEquals("----", HudFormat.alt(null))
        assertEquals("005°", HudFormat.hdg(365.0)); assertEquals("+1,500", HudFormat.vs(1_496.0)); assertEquals("−800", HudFormat.vs(-803.0))
    }
}
