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

    /** Installed = present and complete (see [verify]); a present, verified pack is never downloaded again. */
    fun isInstalled(ctx: Context, p: Pack): Boolean = verify(file(ctx, p)) == null

    private const val HEADER = 127

    private fun u64(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }

    private fun i32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16) or (b[at + 3].toInt() shl 24)

    /**
     * Checks a PMTiles v3 header against the file length: every section the header declares
     * (directories, metadata, tile data) must lie inside the file. Catches truncated or partial
     * copies in microseconds without hashing 1.4 GB. Returns null when complete, else the reason.
     */
    fun verifyHeader(head: ByteArray, length: Long): String? {
        if (head.size < HEADER) return "file too short"
        if (String(head, 0, 7, Charsets.US_ASCII) != "PMTiles") return "not a PMTiles file"
        if (head[7].toInt() != 3) return "unsupported PMTiles version ${head[7]}"
        val end = listOf(8, 24, 40, 56).maxOf { u64(head, it) + u64(head, it + 8) }
        if (end <= HEADER) return "damaged header"
        if (length < end) return "incomplete: ${"%,d".format(length / 1_000_000)} of ${"%,d".format(end / 1_000_000)} MB"
        return null
    }

    fun verify(f: File): String? {
        if (!f.isFile) return "missing"
        val head = runCatching { f.inputStream().use { s -> ByteArray(HEADER).also { b -> var n = 0; while (n < HEADER) { val r = s.read(b, n, HEADER - n); if (r < 0) break; n += r } } } }
            .getOrNull() ?: return "unreadable"
        return verifyHeader(head, f.length())
    }

    /** Which pack a file is: by its name ("india.pmtiles", "india (1).pmtiles"), else by the bounds in its header. */
    fun packFor(name: String?, head: ByteArray): Pack? {
        val n = name?.lowercase().orEmpty()
        PACKS.firstOrNull { n.startsWith(it.id) }?.let { return it }
        if (head.size < HEADER) return null
        val w = i32(head, 102) / 1e7; val so = i32(head, 106) / 1e7; val e = i32(head, 110) / 1e7; val no = i32(head, 114) / 1e7
        return PACKS.minByOrNull { p -> kotlin.math.abs(p.west - w) + kotlin.math.abs(p.south - so) + kotlin.math.abs(p.east - e) + kotlin.math.abs(p.north - no) }
            ?.takeIf { p -> kotlin.math.abs(p.west - w) + kotlin.math.abs(p.south - so) + kotlin.math.abs(p.east - e) + kotlin.math.abs(p.north - no) < 8.0 }
    }

    /**
     * Installs a pack from a file the user picked (e.g. copied from a PC to Download/): checks the
     * header, copies it into the pack folder, verifies the copy, then swaps it in. Takes about a
     * minute for India instead of a 30-minute download. Call off the main thread.
     */
    fun importFrom(ctx: Context, uri: Uri, progress: (done: Long, total: Long) -> Unit): Pack {
        val cr = ctx.contentResolver
        var name: String? = null
        var size = -1L
        cr.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) }
                c.getColumnIndex(android.provider.OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
            }
        }
        val head = cr.openInputStream(uri)?.use { s -> ByteArray(HEADER).also { b -> var n = 0; while (n < HEADER) { val r = s.read(b, n, HEADER - n); if (r < 0) break; n += r } } }
            ?: error("cannot open the file")
        val p = packFor(name, head) ?: error("${name ?: "this file"} is not one of this app's map packs")
        if (size > 0) verifyHeader(head, size)?.let { error("${name ?: "file"}: $it") }
        if (size > 0 && freeBytes(ctx) < size + 200_000_000L) error("not enough free space for ${"%,d".format(size / 1_000_000)} MB")
        cancel(ctx, p)
        val part = partFile(ctx, p)
        cr.openInputStream(uri)?.use { input ->
            part.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                var done = 0L
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r); done += r
                    progress(done, size)
                }
            }
        } ?: error("cannot read the file")
        verify(part)?.let { part.delete(); error("copy check failed: $it") }
        file(ctx, p).delete()
        if (!part.renameTo(file(ctx, p))) { part.delete(); error("could not move the pack into place") }
        changed.value++
        return p
    }

    fun installed(ctx: Context) = PACKS.filter { isInstalled(ctx, it) }

    /** Bumps when a pack is installed in the background (the map re-applies its style). */
    val changed = kotlinx.coroutines.flow.MutableStateFlow(0)

    /**
     * The world overview (zoom 0-6) ships inside the app (assets/basemaps, fetched in CI), so the
     * map works offline from the first launch. Copied once into the pack folder, where MapLibre
     * reads it like a downloaded pack. Runs off the main thread; safe to call on every start.
     */
    @Synchronized
    fun ensureBundled(ctx: Context) {
        val p = PACKS.first { it.id == "world-low" }
        if (isInstalled(ctx, p)) return
        val asset = "basemaps/${p.id}.pmtiles"
        val tmp = File(dir(ctx), "${p.id}.pmtiles.bundled")
        val ok = runCatching {
            ctx.assets.open(asset).use { input -> tmp.outputStream().use { out -> input.copyTo(out, 1 shl 20) } }
        }.isSuccess
        if (!ok || verify(tmp) != null) { tmp.delete(); return }   // not bundled in this build
        file(ctx, p).delete()
        if (tmp.renameTo(file(ctx, p))) changed.value++ else tmp.delete()
    }

    /**
     * Versions before 2.22 saved online map tiles (CARTO) along the route. Its terms do not allow keeping them,
     * so they are deleted once. Call on the main thread.
     */
    fun clearOldOnlineTiles(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("online_tiles_cleared", false)) return
        org.maplibre.android.offline.OfflineManager.getInstance(ctx).resetDatabase(
            object : org.maplibre.android.offline.OfflineManager.FileSourceCallback {
                override fun onSuccess() { prefs.edit().putBoolean("online_tiles_cleared", true).apply() }
                override fun onError(message: String) { android.util.Log.w("BasemapPacks", "old tiles not cleared: $message") }
            })
    }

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
        if (id < 0) {
            val f = file(ctx, p)
            val why = verify(f)
            return when (why) {
                null -> State.Installed(f.length())
                "missing" -> State.NotInstalled
                // A file is there but the app cannot use it (e.g. copied in by adb with other
                // ownership, or cut short): say so instead of silently showing DOWNLOAD again.
                else -> State.Failed("${f.name} is on the phone but $why. Use INSTALL FROM A FILE, or DOWNLOAD again.")
            }
        }
        val c = dm(ctx).query(DownloadManager.Query().setFilterById(id)) ?: return State.NotInstalled
        c.use {
            if (!it.moveToFirst()) { prefs.edit().remove(idKey(p)).apply(); return State.NotInstalled }
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            return when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> synchronized(this) { finishDownload(ctx, p, id) }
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

    /**
     * Moves a finished download into place. The download service writes the file, and on some
     * Android versions the app cannot open a file another process created in its folder, so when
     * the direct check fails the bytes are copied through the download service's own handle into
     * a file this app owns, then verified. Never deletes a good pack without saying why.
     */
    private fun finishDownload(ctx: Context, p: Pack, id: Long): State {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(idKey(p), -1) != id) return if (isInstalled(ctx, p)) State.Installed(file(ctx, p).length()) else State.NotInstalled
        val part = partFile(ctx, p)
        val target = file(ctx, p)
        val direct = verify(part)
        if (direct == null) {
            target.delete()
            if (part.renameTo(target) && verify(target) == null) {
                prefs.edit().remove(idKey(p)).apply()
                changed.value++
                return State.Installed(target.length())
            }
        }
        // Copy through the download service's file descriptor.
        val tmp = File(dir(ctx), "${p.id}.pmtiles.copy")
        val copied = runCatching {
            dm(ctx).openDownloadedFile(id).use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).use { input -> tmp.outputStream().use { out -> input.copyTo(out, 1 shl 20) } }
            }
        }
        val why = if (copied.isSuccess) verify(tmp) else "could not be read (${copied.exceptionOrNull()?.message})"
        prefs.edit().remove(idKey(p)).apply()
        runCatching { dm(ctx).remove(id) }   // also removes the service's copy
        part.delete()
        return if (why == null) {
            target.delete()
            if (tmp.renameTo(target)) { changed.value++; State.Installed(target.length()) }
            else { tmp.delete(); State.Failed("Downloaded, but could not move the pack into place.") }
        } else {
            tmp.delete()
            State.Failed("Downloaded, but the file check failed: $why${direct?.let { " / direct: $it" } ?: ""}. Try again.")
        }
    }

    // ---------------- style ----------------

    /**
     * A dark, aviation-friendly MapLibre style over every installed pack. With no pack it is a plain
     * background, so the route, airports and aircraft still draw; there is no online tile fallback.
     */
    fun styleJson(ctx: Context): String {
        val packs = installed(ctx)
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
        // Airports (OpenStreetMap aeroways): airport area, then paved areas; runway/taxiway centrelines are in "roads".
        """{"id":"landuse_aero","type":"fill","source-layer":"landuse","filter":["in",["get","kind"],["literal",["aerodrome","airfield"]]],"paint":{"fill-color":"#26324a","fill-opacity":["interpolate",["linear"],["zoom"],8,0.5,12,0.9]}}""",
        """{"id":"landuse_aero_edge","type":"line","source-layer":"landuse","minzoom":9,"filter":["in",["get","kind"],["literal",["aerodrome","airfield"]]],"paint":{"line-color":"#3f5878","line-width":1}}""",
        """{"id":"landuse_runway","type":"fill","source-layer":"landuse","filter":["in",["get","kind"],["literal",["runway","taxiway","apron"]]],"paint":{"fill-color":"#4a5260"}}""",
        """{"id":"water","type":"fill","source-layer":"water","filter":["==",["geometry-type"],"Polygon"],"paint":{"fill-color":"#0b1a2a"}}""",
        """{"id":"rivers","type":"line","source-layer":"water","filter":["==",["geometry-type"],"LineString"],"paint":{"line-color":"#1c3a57","line-width":["interpolate",["linear"],["zoom"],6,0.5,12,2]}}""",
        """{"id":"boundary_region","type":"line","source-layer":"boundaries","filter":["==",["get","kind"],"region"],"paint":{"line-color":"#3b4a5e","line-width":0.8,"line-dasharray":[3,2]}}""",
        """{"id":"boundary_country","type":"line","source-layer":"boundaries","filter":["==",["get","kind"],"country"],"paint":{"line-color":"#6d7f96","line-width":1.4,"line-dasharray":[4,2]}}""",
        """{"id":"roads_minor","type":"line","source-layer":"roads","minzoom":11,"filter":["==",["get","kind"],"minor_road"],"paint":{"line-color":"#2a313b","line-width":["interpolate",["linear"],["zoom"],11,0.5,15,3]}}""",
        """{"id":"roads_major","type":"line","source-layer":"roads","minzoom":7,"filter":["==",["get","kind"],"major_road"],"paint":{"line-color":"#3a434f","line-width":["interpolate",["linear"],["zoom"],7,0.4,12,1.6,15,5]}}""",
        """{"id":"roads_highway","type":"line","source-layer":"roads","minzoom":5,"filter":["==",["get","kind"],"highway"],"paint":{"line-color":"#5a4a2e","line-width":["interpolate",["linear"],["zoom"],5,0.5,12,2.2,15,7]}}""",
        """{"id":"rail","type":"line","source-layer":"roads","minzoom":9,"filter":["==",["get","kind"],"rail"],"paint":{"line-color":"#3a3f48","line-width":1,"line-dasharray":[2,2]}}""",
        """{"id":"aeroway_taxiway","type":"line","source-layer":"roads","minzoom":11,"filter":["==",["get","kind_detail"],"taxiway"],"layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"#5f6876","line-width":["interpolate",["exponential",2],["zoom"],11,0.6,13,1.2,16,10,18,40]}}""",
        """{"id":"aeroway_runway","type":"line","source-layer":"roads","minzoom":8,"filter":["==",["get","kind_detail"],"runway"],"layout":{"line-cap":"butt","line-join":"round"},"paint":{"line-color":"#9aa3b0","line-width":["interpolate",["exponential",2],["zoom"],8,1,11,2,13,5,16,36,18,140]}}""",
        """{"id":"aeroway_runway_cl","type":"line","source-layer":"roads","minzoom":14,"filter":["==",["get","kind_detail"],"runway"],"paint":{"line-color":"#ffffff","line-width":1,"line-dasharray":[6,6]}}""",
        """{"id":"label_runway","type":"symbol","source-layer":"roads","minzoom":13,"filter":["all",["==",["get","kind_detail"],"runway"],["any",["has","ref"],["has","name"]]],"layout":{"text-field":["coalesce",["get","ref"],["get","name"]],"text-font":["Noto Sans Medium"],"text-size":12,"symbol-placement":"line-center","text-rotation-alignment":"viewport"},"paint":{"text-color":"#ffffff","text-halo-color":"#05070a","text-halo-width":1.6}}""",
        """{"id":"label_taxiway","type":"symbol","source-layer":"roads","minzoom":15,"filter":["all",["==",["get","kind_detail"],"taxiway"],["any",["has","ref"],["has","name"]]],"layout":{"text-field":["coalesce",["get","ref"],["get","name"]],"text-font":["Noto Sans Medium"],"text-size":11,"symbol-placement":"line","text-max-angle":30},"paint":{"text-color":"#ffd34d","text-halo-color":"#05070a","text-halo-width":1.4}}""",
        """{"id":"buildings","type":"fill","source-layer":"buildings","minzoom":14,"paint":{"fill-color":"#222a35"}}""",
        """{"id":"label_water","type":"symbol","source-layer":"water","filter":["all",["has","name"],["in",["get","kind"],["literal",["ocean","sea","bay","lake"]]]],"layout":{"text-field":$NAME,"text-font":["Noto Sans Italic"],"text-size":12,"symbol-placement":"point"},"paint":{"text-color":"#4f7aa3"}}""",
        """{"id":"label_country","type":"symbol","source-layer":"places","maxzoom":7,"filter":["==",["get","kind"],"country"],"layout":{"text-field":$NAME,"text-font":["Noto Sans Medium"],"text-size":["interpolate",["linear"],["zoom"],2,11,6,16],"text-transform":"uppercase","text-letter-spacing":0.1},"paint":{"text-color":"#9fb0c4","text-halo-color":"#05070a","text-halo-width":1.5}}""",
        """{"id":"label_region","type":"symbol","source-layer":"places","minzoom":4,"maxzoom":9,"filter":["==",["get","kind"],"region"],"layout":{"text-field":$NAME,"text-font":["Noto Sans Regular"],"text-size":11,"text-transform":"uppercase","text-letter-spacing":0.08},"paint":{"text-color":"#66778c","text-halo-color":"#05070a","text-halo-width":1.2}}""",
        """{"id":"label_city","type":"symbol","source-layer":"places","filter":["==",["get","kind"],"locality"],"layout":{"text-field":$NAME,"text-font":["Noto Sans Medium"],"symbol-sort-key":["-",0,["coalesce",["get","population_rank"],0]],"text-size":["interpolate",["linear"],["coalesce",["get","population_rank"],5],5,11,15,17],"text-anchor":"bottom","text-offset":[0,-0.3]},"paint":{"text-color":"#e8edf4","text-halo-color":"#05070a","text-halo-width":1.6}}""",
        """{"id":"city_dot","type":"circle","source-layer":"places","filter":["==",["get","kind"],"locality"],"paint":{"circle-radius":2.5,"circle-color":"#d7dee8","circle-stroke-color":"#05070a","circle-stroke-width":1}}""",
        """{"id":"label_aerodrome","type":"symbol","source-layer":"pois","minzoom":9,"filter":["==",["get","kind"],"aerodrome"],"layout":{"text-field":$NAME,"text-font":["Noto Sans Italic"],"text-size":11,"text-anchor":"top","text-offset":[0,0.4]},"paint":{"text-color":"#3fd6ff","text-halo-color":"#05070a","text-halo-width":1.4}}"""
    )
}
