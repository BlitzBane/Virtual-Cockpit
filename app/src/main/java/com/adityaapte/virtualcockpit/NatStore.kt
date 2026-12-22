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
            // The NMS feed is a JSON list holding the eastbound and the westbound message: parse each
            // and keep the one valid now (else the one valid latest), so the tracks and times match.
            val candidates = runCatching {
                val a = org.json.JSONArray(body.trim())
                (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("condition_message")?.takeIf { m -> m.isNotBlank() } }
            }.getOrNull()?.takeIf { it.isNotEmpty() }
                ?: listOf(body.replace("\\r\\n", "\n").replace("\\n", "\n").replace(Regex("<[^>]+>"), "\n"))
            val now = System.currentTimeMillis()
            // A message can come in several parts (PART ONE/TWO/THREE OF THREE), each a separate list
            // entry with a share of the tracks (feed checked 10 Dec: V,W / X,Y / Z + TMI): join the parts
            // of the same validity window first.
            val parsed = candidates.map { it to NatTracks.parse(it) }.filter { it.second.tracks.isNotEmpty() }
                .groupBy { (_, pm) -> pm.validFromUtcMs to pm.validToUtcMs }   // the TMI is only in the last part
                .map { (_, parts) -> parts.joinToString("\n") { it.first }.let { t -> t to NatTracks.parse(t) } }
            val pick = parsed.firstOrNull { (_, pm) -> (pm.validFromUtcMs ?: 0) <= now + 3 * 3_600_000L && now < (pm.validToUtcMs ?: Long.MAX_VALUE) }
                ?: parsed.maxByOrNull { it.second.validToUtcMs ?: 0L }
            if (pick != null) { text = pick.first; m = pick.second; break }
        }
        if (text == null || m == null) error("No NAT tracks found at the FAA")
        file(ctx).writeTextAtomic(text)
        val status = natStatus(m.validFromUtcMs, m.validToUtcMs)
        return "${m.tracks.size} tracks (${m.tracks.joinToString("") { it.letter }})" +
            (m.validToUtcMs?.let { " valid ${m.validFromUtcMs?.let { f -> fmtUtcDay(f) } ?: "?"}–${fmtUtcDay(it)}" } ?: "") +
            " · " + (status ?: "validity unknown") + " at ${fmtUtc(System.currentTimeMillis())}" +
            (if (status == "EXPIRED") " (next message not out yet)" else "")
    }

    /** Pack row text for the saved message, with its status now (not at fetch time). */
    fun summary(ctx: Context): String? = load(ctx)?.let { m ->
        "${m.tracks.size} tracks (${m.tracks.joinToString("") { it.letter }})" +
            (m.validToUtcMs?.let { " valid ${m.validFromUtcMs?.let { f -> fmtUtcDay(f) } ?: "?"}–${fmtUtcDay(it)}" } ?: "") +
            " · " + (natStatus(m.validFromUtcMs, m.validToUtcMs) ?: "validity unknown")
    }

    fun load(ctx: Context): NatTracks.Message? = runCatching { NatTracks.parse(file(ctx).readText()) }.getOrNull()?.takeIf { it.tracks.isNotEmpty() }
}
