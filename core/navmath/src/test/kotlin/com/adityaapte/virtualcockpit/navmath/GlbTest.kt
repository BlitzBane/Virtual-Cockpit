package com.adityaapte.virtualcockpit.navmath

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GlbTest {
    /** The repository's scenery kit, found by walking up from the working directory. */
    private fun kit(): File? {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) { File(d, "assets/kit/manifest.json").takeIf { it.isFile }?.let { return it.parentFile }; d = d.parentFile }
        return null
    }

    @Test fun parsesEveryKitModel() {
        val k = kit() ?: return   // kit not in this checkout
        val files = k.walkTopDown().filter { it.extension == "glb" }.toList()
        assertTrue(files.isNotEmpty())
        for (f in files) {
            val m = Glb.parse(f.readBytes())
            assertTrue(m.vertexCount > 0 && m.idx.size % 3 == 0, f.name)
            assertTrue(m.imageUri?.startsWith("../atlas/") == true, f.name)
            if (f.name.endsWith("_lod0.glb")) assertEquals(0f, m.min[1], 0.05f, "${f.name} base not on y = 0")
        }
    }
}
