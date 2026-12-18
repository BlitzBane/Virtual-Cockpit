package com.adityaapte.virtualcockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class PlaneMeshTest {
    private fun check(m: FloatArray, label: String) {
        assertTrue("$label empty", m.isNotEmpty())
        assertEquals("$label stride", 0, m.size % 27)
        assertTrue("$label finite", m.all { it.isFinite() })
        var vol = 0.0; var agree = 0; var faces = 0
        var i = 0
        while (i < m.size) {
            val a = DoubleArray(3) { m[i + it].toDouble() }
            val b = DoubleArray(3) { m[i + 9 + it].toDouble() }
            val c = DoubleArray(3) { m[i + 18 + it].toDouble() }
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            val fx = uy * vz - uz * vy; val fy = uz * vx - ux * vz; val fz = ux * vy - uy * vx
            vol += a[0] * (b[1] * c[2] - b[2] * c[1]) - a[1] * (b[0] * c[2] - b[2] * c[0]) + a[2] * (b[0] * c[1] - b[1] * c[0])
            val area = sqrt(fx * fx + fy * fy + fz * fz)
            if (area > 1e-6) {
                faces++
                val n = DoubleArray(3) { k -> (m[i + 6 + k] + m[i + 15 + k] + m[i + 24 + k]).toDouble() }
                if (fx * n[0] + fy * n[1] + fz * n[2] > 0) agree++
            }
            for (k in 0..2) {
                val o = i + k * 9 + 6
                val len = sqrt((m[o] * m[o] + m[o + 1] * m[o + 1] + m[o + 2] * m[o + 2]).toDouble())
                assertTrue("$label normal length $len", abs(len - 1.0) < 1e-3)
            }
            i += 27
        }
        // Outward CCW winding overall (closed parts): positive enclosed volume.
        assertTrue("$label volume $vol", vol > 0)
        // Winding agrees with the shading normals, so back-face culling keeps the visible side.
        assertTrue("$label winding/normal agreement ${agree.toDouble() / faces}", agree.toDouble() / faces > 0.97)
    }

    @Test fun everyClassBuildsAWatertightOutwardMesh() {
        for (s in SpotView.Shape.entries) for (gear in listOf(false, true)) check(PlaneMesh.build(s, gear), "$s gear=$gear")
    }

    @Test fun gearAddsGeometryAndLightsSitOnTheWingtips() {
        for (s in SpotView.Shape.entries) {
            assertTrue(PlaneMesh.build(s, true).size > PlaneMesh.build(s, false).size)
            val l = PlaneMesh.lights(s)
            assertTrue(l.navLeft[0] < 0 && l.navRight[0] > 0)
            assertEquals(l.span / 2, l.navRight[0], 0.01f)
            assertTrue(l.exhausts.isNotEmpty())
        }
    }

    @Test fun objParserReadsFacesNormalsAndPaint() {
        val obj = """
            v 0 0 0
            v 1 0 0
            v 0 1 0
            v 1 1 0
            vn 0 0 1
            usemtl tail
            f 1//1 2//1 4//1 3//1
        """.trimIndent()
        val m = AircraftModels.parseObj(obj)
        assertEquals(2 * 3 * 9, m.size)                    // quad -> 2 triangles
        assertEquals(0.14f, m[3], 1e-6f)                  // tail paint
        assertEquals(1f, m[8], 1e-6f)                     // normal z from vn
    }

    // ---------------- bundled Skunkworks studio models (app/src/main/assets/models) ----------------

    private val modelsDir = listOf(java.io.File("src/main/assets/models"), java.io.File("app/src/main/assets/models")).first { it.isDirectory || it.path.startsWith("app") }

    @Test fun everyBundledObjParsesToAClosedOutwardMesh() {
        val objs = modelsDir.listFiles { f -> f.name.endsWith(".obj") }.orEmpty().sortedBy { it.name }
        assertTrue("no bundled models found in ${modelsDir.absolutePath}", objs.isNotEmpty())
        for (f in objs) {
            val m = AircraftModels.parseObj(f.readText())
            check(m, f.name)                                   // non-empty, finite, unit normals, +volume, winding agrees
            assertTrue("${f.name} triangle budget", m.size / 27 in 500..20_000)
        }
        // Only the narrowbody (A320 / 737) ships a studio model now (Aditya 16 Dec), in both gear states.
        listOf("narrow.obj", "narrow_gear.obj", "narrow_metadata.json").forEach { f -> assertTrue("missing models/$f", java.io.File(modelsDir, f).isFile) }
        val names = objs.map { it.name.removeSuffix(".obj") }
        names.filter { !it.endsWith("_gear") }.forEach { n -> assertTrue("$n has no _gear twin", "${n}_gear" in names) }
    }

    @Test fun hingedGearRigLoadsEveryPart() {
        val rig = com.adityaapte.virtualcockpit.navmath.GearRig.parse(java.io.File(modelsDir, "aircraft_manifest.json").readText())
        assertTrue("narrow rig", rig != null)
        val body = AircraftModels.parseObj(java.io.File(modelsDir, rig!!.body).readText())
        check(body, "rig body")
        assertTrue("parts", rig.parts.size >= 3)
        rig.parts.forEach { pt ->
            val m = AircraftModels.parseObj(java.io.File(modelsDir, pt.file).readText())
            assertTrue("${pt.id} empty", m.size >= 27 && m.all { it.isFinite() })
        }
        // Gear down: the lowest wheel point sits on the manifest ground plane.
        var minY = 1e9f
        rig.parts.filter { it.kind == "gear" }.forEach { pt ->
            val m = AircraftModels.parseObj(java.io.File(modelsDir, pt.file).readText())
            for (i in m.indices step 9) minY = minOf(minY, com.adityaapte.virtualcockpit.navmath.GearRig.apply(pt, 0.0, floatArrayOf(m[i], m[i + 1], m[i + 2]))[1])
        }
        assertEquals(rig.groundY, minY.toDouble(), 0.05)
    }

    @Test fun studioMetadataAnchorsSitOnTheModel() {
        for (s in listOf(SpotView.Shape.NARROW)) {
            val metaFile = java.io.File(modelsDir, "${s.name.lowercase()}_metadata.json")
            if (!metaFile.isFile) continue
            val meta = AircraftModels.parseMeta(metaFile.readText())
            assertTrue("$s metadata unreadable", meta != null)
            val L = meta!!.lights
            val gearMesh = AircraftModels.parseObj(java.io.File(modelsDir, "${s.name.lowercase()}_gear.obj").readText())
            var minX = 1e9f; var maxX = -1e9f; var minY = 1e9f; var minZ = 1e9f; var maxZ = -1e9f
            for (i in gearMesh.indices step 9) {
                minX = minOf(minX, gearMesh[i]); maxX = maxOf(maxX, gearMesh[i]); minY = minOf(minY, gearMesh[i + 1])
                minZ = minOf(minZ, gearMesh[i + 2]); maxZ = maxOf(maxZ, gearMesh[i + 2])
            }
            // Wheels touch the metadata ground plane (so the aircraft neither sinks nor floats on the runway).
            assertEquals("$s gear depth", -minY.toDouble(), meta.gearDepthM!!, 0.05)
            assertEquals("$s length", (maxZ - minZ).toDouble(), meta.lengthM, 0.5)
            // Nav lights at the wingtips, red left / green right; every anchor inside the model's box.
            assertTrue(L.navLeft[0] < 0 && L.navRight[0] > 0)
            assertTrue("$s navR ${L.navRight[0]} vs tip $maxX", L.navRight[0] in maxX * 0.85f..maxX + 0.3f)
            val anchors = listOf(L.navLeft, L.navRight, L.navTail, L.beaconTop, L.beaconBottom) + L.landing + L.exhausts +
                listOfNotNull(L.strobeLeft, L.strobeRight, L.strobeTail)
            anchors.forEach { a -> assertTrue("$s anchor ${a.toList()}", a.size == 3 && a.all { it.isFinite() } && a[0] in minX - 0.5f..maxX + 0.5f && a[2] in minZ - 0.5f..maxZ + 0.5f) }
            assertTrue("$s exhausts", L.exhausts.isNotEmpty())
            assertEquals("$s landing", 2, L.landing.size)
        }
    }

    @Test fun metadataParserRejectsIncompleteFiles() {
        assertTrue(AircraftModels.parseMeta("{}") == null)
        assertTrue(AircraftModels.parseMeta("""{"light_anchors": {"nav_left_red": [-1, 0, 0]}}""") == null)
    }
}

class FleetV2Test {
    @Test fun everyTypeDrawsTheNarrowbodyAndChipsPickA320Or737() {
        for (t in listOf("C172", "B77W", "A20N", "B738", null)) assertEquals(SpotView.Shape.NARROW, SpotView.shapeFor(t))
        assertEquals("B738", AircraftType.family("B38M")); assertEquals("B738", AircraftType.family("B737"))
        assertEquals("A20N", AircraftType.family("A321"))
        assertEquals(null, AircraftType.family(null))
    }
}
