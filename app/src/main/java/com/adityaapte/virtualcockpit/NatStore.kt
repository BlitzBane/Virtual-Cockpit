package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.NatTracks
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * North Atlantic Tracks from the FAA NOTAM site (public). They change twice a day, so the Flight
 * Pack fetches them shortly before a transatlantic flight; the app shows when they expire.
 */
object NatStore {
    // FAA moved the public NAT feed in 2026; the old page is kept as a fallback.
    private val URLS = listOf("https://nms.aim.faa.gov/datanat/nat.json", "https://www.notams.faa.gov/common/nat.html")
    private fun file(ctx: Context) = File(File(ctx.filesDir, "nat").apply { mkdirs() }, "nat.txt")
    fun has(ctx: Context) = file(ctx).isFile

    private fun get(url: String): String? = runCatching {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000; setRequestProperty("User-Agent", "VirtualCockpit/2")
        }
        try { if (c.responseCode != 200) null else c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
    }.getOrNull()

    fun fetch(ctx: Context): String {
        var text: String? = null
        var m: NatTracks.Message? = null
        for (u in URLS) {
            val body = get(u) ?: continue
            val t = body.replace("\\r\\n", "\n").replace("\\n", "\n").replace(Regex("<[^>]+>"), "\n")
            val parsed = NatTracks.parse(t)
            if (parsed.tracks.isNotEmpty()) { text = t; m = parsed; break }
        }
        if (text == null || m == null) error("No NAT tracks found at the FAA")
        file(ctx).writeText(text)
        return "${m.tracks.size} tracks (${m.tracks.joinToString("") { it.letter }})" + (m.validToUtcMs?.let { " valid to ${fmtUtc(it)}" } ?: "")
    }

    fun load(ctx: Context): NatTracks.Message? = runCatching { NatTracks.parse(file(ctx).readText()) }.getOrNull()?.takeIf { it.tracks.isNotEmpty() }
}
