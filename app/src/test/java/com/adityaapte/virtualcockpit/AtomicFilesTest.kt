package com.adityaapte.virtualcockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AtomicFilesTest {
    @Test fun replacesTheFileAndLeavesNoTemporaryFile() {
        val dir = Files.createTempDirectory("atomic").toFile()
        try {
            val f = File(dir, "sub/a.json")
            f.writeTextAtomic("first, longer text")
            f.writeTextAtomic("second")
            assertEquals("second", f.readText())
            assertEquals(listOf("a.json"), f.parentFile!!.list()!!.toList())
        } finally { dir.deleteRecursively() }
    }

    @Test fun aFailedWriteKeepsWhatWasThere() {
        val dir = Files.createTempDirectory("atomic").toFile()
        try {
            val target = File(dir, "busy").apply { mkdirs() }
            File(target, "kept").writeText("x")   // a non-empty folder cannot be replaced by a file
            assertTrue(runCatching { target.writeTextAtomic("y") }.isFailure)
            assertEquals("x", File(target, "kept").readText())
            assertEquals(listOf("busy"), dir.list()!!.toList())
        } finally { dir.deleteRecursively() }
    }
}
