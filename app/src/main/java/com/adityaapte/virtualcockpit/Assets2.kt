package com.adityaapte.virtualcockpit

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * On-demand files from Grok's assets2 delivery (night lights, sky, thresholds), fetched from the repo at a
 * pinned commit and kept in files/assets2. Nothing ships in the APK. A file the server does not have
 * (404, e.g. a night-lights block over open ocean) is remembered as absent, so it is not asked for again.
 * Call [get] off the main thread.
 */
object Assets2 {
    /** grok/assets2 e92faf3 (16 Dec 2026): pinned so a later push cannot change what the app reads. */
    const val REV = "e92faf312918fd9ddac37490bcf58b0d47ed03d4"
    private const val BASE = "https://raw.githubusercontent.com/BlitzBane/Virtual-Cockpit/$REV/"

    fun local(ctx: Context, path: String) = File(ctx.filesDir, "assets2/$path")

    /** Cached file, downloading it first if needed; null when absent upstream or offline. */
    fun get(ctx: Context, path: String): File? {
        val f = local(ctx, path)
        if (f.isFile) return f
        val none = File(f.path + ".none")
        if (none.isFile) return null
        return runCatching {
            f.parentFile?.mkdirs()
            val c = URL(BASE + path).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            try {
                when (c.responseCode) {
                    200 -> {
                        // Own temporary file per call: two threads may fetch the same asset at once.
                        val tmp = File.createTempFile("asset", ".part", f.parentFile)
                        try {
                            c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                            if (tmp.renameTo(f)) f else null
                        } finally { tmp.delete() }
                    }
                    404 -> { none.writeText(""); null }
                    else -> null
                }
            } finally { c.disconnect() }
        }.getOrNull()
    }
}
