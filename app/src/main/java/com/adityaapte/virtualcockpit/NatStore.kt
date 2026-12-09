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
    private const val URL_NAT = "https://www.notams.faa.gov/common/nat.html"
    private fun file(ctx: Context) = File(File(ctx.filesDir, "nat").apply { mkdirs() }, "nat.txt")
    fun has(ctx: Context) = file(ctx).isFile

    fun fetch(ctx: Context): String {
        val c = (URL(URL_NAT).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000; setRequestProperty("User-Agent", "VirtualCockpit/2")
        }
        val html = try {
            if (c.responseCode != 200) error("FAA HTTP ${c.responseCode}")
            c.inputStream.bufferedReader().readText()
        } finally { c.disconnect() }
        val text = html.replace(Regex("<[^>]+>"), "\n")
        val m = NatTracks.parse(text)
        if (m.tracks.isEmpty()) error("No tracks in the FAA message")
        file(ctx).writeText(text)
        return "${m.tracks.size} tracks (${m.tracks.joinToString("") { it.letter }})" + (m.validToUtcMs?.let { " valid to ${fmtUtc(it)}" } ?: "")
    }

    fun load(ctx: Context): NatTracks.Message? = runCatching { NatTracks.parse(file(ctx).readText()) }.getOrNull()?.takeIf { it.tracks.isNotEmpty() }
}
