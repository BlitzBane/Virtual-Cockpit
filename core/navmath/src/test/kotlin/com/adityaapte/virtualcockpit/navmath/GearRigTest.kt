package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GearRigTest {
    private val json = """{"version":1,"aircraft":[{"id":"narrow","body":"aircraft/narrow/body.obj","ground_plane_y_gear_down":-3.32,"parts":[
        {"id":"gear_nose","file":"aircraft/narrow/gear_nose.obj","kind":"gear","hinge_m":[0.0,-1.35,-14.63],"axis":[1,0,0],"keys":[[0.15,0],[0.85,96]]},
        {"id":"gear_main_l","file":"aircraft/narrow/gear_main_l.obj","kind":"gear","hinge_m":[-3.8,-0.74,0.7],"axis":[0,0,1],"keys":[[0.15,0],[0.85,77]]},
        {"id":"door_main_l_inner","file":"x.obj","kind":"door","hinge_m":[-0.78,-1.9,0.71],"axis":[0,0,1],"keys":[[0,0],[0.15,90],[0.85,90],[1,0]]}]}]}"""

    @Test fun parsesAndInterpolates() {
        val rig = assertNotNull(GearRig.parse(json))
        assertEquals(3, rig.parts.size)
        assertEquals(-3.32, rig.groundY, 1e-9)
        val nose = rig.parts[0]
        assertEquals(0.0, GearRig.angle(nose.keys, 0.0), 1e-9)
        assertEquals(48.0, GearRig.angle(nose.keys, 0.5), 1e-9)
        assertEquals(96.0, GearRig.angle(nose.keys, 1.0), 1e-9)
        assertEquals(45.0, GearRig.angle(rig.parts[2].keys, 0.075), 1e-9)
    }

    @Test fun gearDownIsJustTheHingeOffsetAndNoseSwingsForward() {
        val nose = GearRig.parse(json)!!.parts[0]
        // Wheel 1.97 m below the hinge, gear down: body y = -3.32.
        val down = GearRig.apply(nose, 0.0, floatArrayOf(0f, -1.97f, 0f))
        assertEquals(-3.32f, down[1], 1e-4f); assertEquals(-14.63f, down[2], 1e-4f)
        // Retracted 96 deg about +X: the leg points forward (-Z, the nose) and slightly up.
        val up = GearRig.apply(nose, 1.0, floatArrayOf(0f, -1.97f, 0f))
        assertTrue(up[2] < -14.63f - 1.9f, "z ${up[2]}")
        assertTrue(up[1] > -1.35f, "y ${up[1]}")
    }

    @Test fun mainGearFoldsInboard() {
        val l = GearRig.parse(json)!!.parts[1]
        val up = GearRig.apply(l, 1.0, floatArrayOf(0f, -2.5f, 0f))
        assertTrue(up[0] > -3.8f + 2f, "x ${up[0]}") // left gear (x < 0) swings towards the centreline
    }

    @Test fun mainDoorsHiddenOnA737Only() {
        val door = GearRig.parse(json)!!.parts[2]
        assertTrue(GearRig.hidden(door, "B738"))
        assertTrue(GearRig.hidden(door, "B38M")); assertTrue(!GearRig.hidden(door, "B748"))
        assertTrue(!GearRig.hidden(door, "A20N"))
        assertTrue(!GearRig.hidden(GearRig.parse(json)!!.parts[0], "B738"))
    }
}
