package com.adityaapte.virtualcockpit

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Offline basemap packs: PMTiles extracts of the Protomaps OpenStreetMap build, published as
 * assets of this app's "basemap-packs" GitHub release (see .github/workflows/basemap.yml) and
 * downloaded once over Wi-Fi. MapLibre reads them straight from the file (pmtiles://file://),
 * so the map needs no network at all in flight. Map data © OpenStreetMap contributors, ODbL.
 */
object BasemapPacks {
    private const val BASE = "https://github.com/BlitzBane/Virtual-Cockpit/releases/download/basemap-packs"
    private const val PREFS = "basemap_packs"

    data class Pack(val id: String, val name: String, val approxMb: Int, val west: Double, val south: Double, val east: Double, val north: Double) {
        val url get() = "$BASE/$id.pmtiles"
        fun covers(lat: Double, lon: Double) = lat in south..north && lon in west..east
    }

    /** Order matters: later packs draw on top (detail over the world overview). */
    val PACKS = listOf(
        Pack("world-low", "World overview (zoom 0-6)", 45, -180.0, -85.0, 180.0, 85.0),
        Pack("india", "India (zoom 0-13)", 1420, 67.5, 5.5, 98.0, 37.5),
        Pack("us-northeast", "US Northeast · New York (zoom 0-12)", 287, -80.5, 38.5, -69.5, 45.5)
    )

    /** Free space where packs are stored, bytes. */
    fun freeBytes(ctx: Context): Long = runCatching { android.os.StatFs(dir(ctx).absolutePath).availableBytes }.getOrDefault(0L)

    fun dir(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "basemaps").apply { mkdirs() }
    fun file(ctx: Context, p: Pack) = File(dir(ctx), "${p.id}.pmtiles")
    private fun partFile(ctx: Context, p: Pack) = File(dir(ctx), "${p.id}.pmtiles.download")

    /** A complete PMTiles v3 file starts with the bytes "PMTiles". */
    fun isInstalled(ctx: Context, p: Pack): Boolean {
        val f = file(ctx, p)
        if (!f.isFile || f.length() < 127) return false
        val head = runCatching { f.inputStream().use { s -> ByteArray(7).also { s.read(it) } } }.getOrNull() ?: return false
        return String(head) == "PMTiles"
    }

    fun installed(ctx: Context) = PACKS.filter { isInstalled(ctx, it) }

    fun enabled(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()

    // ---------------- downloads (Android DownloadManager: survives app restarts, resumes) ----------------

    private fun dm(ctx: Context) = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private fun idKey(p: Pack) = "dl_${p.id}"

    fun startDownload(ctx: Context, p: Pack, wifiOnly: Boolean = true) {
        partFile(ctx, p).delete()
        val req = DownloadManager.Request(Uri.parse(p.url))
            .setTitle("Virtual Cockpit map: ${p.name}")
            .setDescription("Offline basemap (OpenStreetMap)")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(partFile(ctx, p)))
            .setAllowedOverMetered(!wifiOnly)
            .setAllowedOverRoaming(false)
        val id = dm(ctx).enqueue(req)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(idKey(p), id).apply()
    }

    fun cancel(ctx: Context, p: Pack) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getLong(idKey(p), -1)
        if (id >= 0) runCatching { dm(ctx).remove(id) }
        prefs.edit().remove(idKey(p)).apply()
        partFile(ctx, p).delete()
    }

    fun delete(ctx: Context, p: Pack) { cancel(ctx, p); file(ctx, p).delete() }

    sealed class State {
        object NotInstalled : State()
        data class Downloading(val done: Long, val total: Long, val paused: Boolean, val reason: String?) : State()
        data class Failed(val reason: String) : State()
        data class Installed(val bytes: Long) : State()
    }

    /** Polls the download; moves a finished download into place. Call from a background thread. */
    fun state(ctx: Context, p: Pack): State {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getLong(idKey(p), -1)
        if (id < 0) return if (isInstalled(ctx, p)) State.Installed(file(ctx, p).length()) else State.NotInstalled
        val c = dm(ctx).query(DownloadManager.Query().setFilterById(id)) ?: return State.NotInstalled
        c.use {
            if (!it.moveToFirst()) { prefs.edit().remove(idKey(p)).apply(); return State.NotInstalled }
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            return when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val part = partFile(ctx, p)
                    val head = runCatching { part.inputStream().use { s -> ByteArray(7).also { b -> s.read(b) } } }.getOrNull()
                    prefs.edit().remove(idKey(p)).apply()
                    if (head != null && String(head) == "PMTiles") {
                        file(ctx, p).delete()
                        part.renameTo(file(ctx, p))
                        State.Installed(file(ctx, p).length())
                    } else {
                        part.delete()
                        State.Failed("The pack is not published yet, or the file was damaged. Try again later.")
                    }
                }
                DownloadManager.STATUS_FAILED -> {
                    prefs.edit().remove(idKey(p)).apply()
                    partFile(ctx, p).delete()
                    State.Failed(if (reason == 404) "Not published yet (the pack build may still be running)." else "Download failed (code $reason).")
                }
                DownloadManager.STATUS_PAUSED -> State.Downloading(done, total, true, when (reason) {
                    DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "waiting for Wi-Fi"
                    DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "waiting for network"
                    DownloadManager.PAUSED_WAITING_TO_RETRY -> "retrying"
                    else -> "paused"
                })
                else -> State.Downloading(done, total, false, null)
            }
        }
    }

    // ---------------- style ----------------

    /**
     * A dark, aviation-friendly MapLibre style over every installed pack, or null when none is
     * installed (the app then falls back to the CARTO style and its cached route corridor).
     */
    fun styleJson(ctx: Context): String? {
        if (!enabled(ctx)) return null
        val packs = installed(ctx)
        if (packs.isEmpty()) return null
        val sources = JSONObject()
        packs.forEach { p ->
            sources.put("pm_${p.id}", JSONObject()
                .put("type", "vector")
                .put("url", "pmtiles://file://${file(ctx, p).absolutePath}")
                .put("attribution", "© OpenStreetMap contributors · Protomaps"))
        }
        val layers = JSONArray()
        layers.put(JSONObject("""{"id":"bg","type":"background","paint":{"background-color":"#0b1a2a"}}"""))
        // Each layer template is repeated for every pack, in pack order, so detail draws over overview.
        for (t in LAYER_TEMPLATES) {
            packs.forEach { p ->
                val l = JSONObject(t)
                l.put("id", l.getString("id") + "_" + p.id)
                l.put("source", "pm_${p.id}")
                layers.put(l)
            }
        }
        return JSONObject()
            .put("version", 8)
            .put("name", "Virtual Cockpit dark (Protomaps)")
            .put("glyphs", "asset://fonts/{fontstack}/{range}.pbf")
            .put("sources", sources)
            .put("layers", layers)
            .toString()
    }

    private const val NAME = """["coalesce",["get","name:en"],["get","name"]]"""

    /** Protomaps basemap tile schema v4: earth, landcover, landuse, water, roads, boundaries, places, pois. */
    private val LAYER_TEMPLATES = listOf(
        """{"id":"earth","type":"fill","source-layer":"earth","paint":{"fill-color":"#141a21"}}""",
        """{"id":"landcover","type":"fill","source-layer":"landcover","filter":["in",["get","kind"],["literal",["forest","wood","scrub","grassland"]]],"paint":{"fill-color":"#16221b","fill-opacity":0.6}}""",
        """{"id":"urban","type":"fill","source-layer":"landcover","filter":["==",["get","kind"],"urban_area"],"paint":{"fill-color":"#1d232c"}}""",
        """{"id":"landuse_aero","type":"fill","source-layer":"landuse","filter":["in",["get","kind"],["literal",["aerodrome","airfield","military"]]],"paint":{"fill-color":"#232838"}}""",
        """{"id":"landuse_runway","type":"fill","source-layer":"landuse","filter":["in",["get","kind"],["literal",["runway","taxiway"]]],"paint":{"fill-color":"#59606b"}}""",
        """{"id":"water","type":"fill","source-layer":"water","filter":["==",["geometry-type"],"Polygon"],"paint":{"fill-color":"#0b1a2a"}}""",
        """{"id":"rivers","type":"line","source-layer":"water","filter":["==",["geometry-type"],"LineString"],"paint":{"line-color":"#1c3a57","line-width":["interpolate",["linear"],["zoom"],6,0.5,12,2]}}""",
        """{"id":"boundary_region","type":"line","source-layer":"boundaries","filter":["==",["get","kind"],"region"],"paint":{"line-color":"#3b4a5e","line-width":0.8,"line-dasharray":[3,2]}}""",
        """{"id":"boundary_country","type":"line","source-layer":"boundaries","filter":["==",["get","kind"],"country"],"paint":{"line-color":"#6d7f96","line-width":1.4,"line-dasharray":[4,2]}}""",
        """{"id":"roads_minor","type":"line","source-layer":"roads","minzoom":11,"filter":["==",["get","kind"],"minor_road"],"paint":{"line-color":"#2a313b","line-width":["interpolate",["linear"],["zoom"],11,0.5,15,3]}}""",
        """{"id":"roads_major","type":"line","source-layer":"roads","minzoom":7,"filter":["==",["get","kind"],"major_road"],"paint":{"line-color":"#3a434f","line-width":["interpolate",["linear"],["zoom"],7,0.4,12,1.6,15,5]}}""",
        """{"id":"roads_highway","type":"line","source-layer":"roads","minzoom":5,"filter":["==",["get","kind"],"highway"],"paint":{"line-color":"#5a4a2e","line-width":["interpolate",["linear"],["zoom"],5,0.5,12,2.2,15,7]}}""",
        """{"id":"rail","type":"line","source-layer":"roads","minzoom":9,"filter":["==",["get","kind"],"rail"],"paint":{"line-color":"#3a3f48","line-width":1,"line-dasharray":[2,2]}}""",
        """{"id":"buildings","type":"fill","source-layer":"buildings","minzoom":14,"paint":{"fill-color":"#222a35"}}""",
        """{"id":"label_water","type":"symbol","source-layer":"water","filter":["all",["has","name"],["in",["get","kind"],["literal",["ocean","sea","bay","lake"]]]],"layout":{"text-field":$NAME,"text-font":["Noto Sans Italic"],"text-size":12,"symbol-placement":"point"},"paint":{"text-color":"#4f7aa3"}}""",
        """{"id":"label_country","type":"symbol","source-layer":"places","maxzoom":7,"filter":["==",["get","kind"],"country"],"layout":{"text-field":$NAME,"text-font":["Noto Sans Medium"],"text-size":["interpolate",["linear"],["zoom"],2,11,6,16],"text-transform":"uppercase","text-letter-spacing":0.1},"paint":{"text-color":"#9fb0c4","text-halo-color":"#05070a","text-halo-width":1.5}}""",
        """{"id":"label_region","type":"symbol","source-layer":"places","minzoom":4,"maxzoom":9,"filter":["==",["get","kind"],"region"],"layout":{"text-field":$NAME,"text-font":["Noto Sans Regular"],"text-size":11,"text-transform":"uppercase","text-letter-spacing":0.08},"paint":{"text-color":"#66778c","text-halo-color":"#05070a","text-halo-width":1.2}}""",
        """{"id":"label_city","type":"symbol","source-layer":"places","filter":["==",["get","kind"],"locality"],"layout":{"text-field":$NAME,"text-font":["Noto Sans Medium"],"symbol-sort-key":["-",0,["coalesce",["get","population_rank"],0]],"text-size":["interpolate",["linear"],["coalesce",["get","population_rank"],5],5,11,15,17],"text-anchor":"bottom","text-offset":[0,-0.3]},"paint":{"text-color":"#e8edf4","text-halo-color":"#05070a","text-halo-width":1.6}}""",
        """{"id":"city_dot","type":"circle","source-layer":"places","filter":["==",["get","kind"],"locality"],"paint":{"circle-radius":2.5,"circle-color":"#d7dee8","circle-stroke-color":"#05070a","circle-stroke-width":1}}""",
        """{"id":"label_aerodrome","type":"symbol","source-layer":"pois","minzoom":9,"filter":["==",["get","kind"],"aerodrome"],"layout":{"text-field":$NAME,"text-font":["Noto Sans Italic"],"text-size":11,"text-anchor":"top","text-offset":[0,0.4]},"paint":{"text-color":"#3fd6ff","text-halo-color":"#05070a","text-halo-width":1.4}}"""
    )
}
