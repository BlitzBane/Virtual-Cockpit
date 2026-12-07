package com.adityaapte.virtualcockpit

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.offline.*
import kotlin.math.pow
import android.net.Uri
import java.io.File


/**
 * Manages one-time offline tile download for the entire world.
 * Downloads tiles at a user-selected zoom level and caches them permanently.
 */
class OfflineDownloadManager(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("offline_tiles", Context.MODE_PRIVATE)
    private val FALLBACK_DOWNLOAD_STYLE =
        "https://basemaps.cartocdn.com/gl/dark-matter-gl-style/style.json"

    companion object {
        private const val KEY_DOWNLOAD_COMPLETE = "download_complete"
        private const val KEY_DOWNLOAD_ZOOM = "download_zoom"
        private const val REGION_NAME = "VC_WORLD_TILES"
        private const val ROUTE_REGION = "VC_ROUTE"
        private const val KEY_ROUTE_DONE = "route_done"

        // Zoom level configurations with estimated tile counts and sizes
        val ZOOM_CONFIGS = listOf(
            ZoomConfig(4, "~170 tiles", "~20 MB"),
            ZoomConfig(5, "~650 tiles", "~80 MB"),
            ZoomConfig(6, "~2,600 tiles", "~300 MB"),
            ZoomConfig(7, "~10,000 tiles", "~1.2 GB"),
            ZoomConfig(8, "~40,000 tiles", "~4.5 GB")
        )
    }

    data class ZoomConfig(
        val zoom: Int,
        val tileCount: String,
        val estimatedSize: String
    )

    data class DownloadProgress(
        val completedResources: Long,
        val requiredResources: Long,
        val percentComplete: Int,
        val isComplete: Boolean
    )

    /**
     * Check if offline tiles have been downloaded for any zoom level
     */
    fun isDownloadComplete(): Boolean {
        return prefs.getBoolean(KEY_DOWNLOAD_COMPLETE, false)
    }

    /**
     * Get the zoom level of the downloaded tiles
     */
    fun getDownloadedZoom(): Int {
        return prefs.getInt(KEY_DOWNLOAD_ZOOM, 0)
    }

    /**
     * Mark download as complete
     */
    private fun markDownloadComplete(zoom: Int) {
        prefs.edit()
            .putBoolean(KEY_DOWNLOAD_COMPLETE, true)
            .putInt(KEY_DOWNLOAD_ZOOM, zoom)
            .apply()
    }

    /**
     * Reset download state (for re-downloading at different zoom)
     */
    fun resetDownload() {
        prefs.edit()
            .putBoolean(KEY_DOWNLOAD_COMPLETE, false)
            .putInt(KEY_DOWNLOAD_ZOOM, 0)
            .apply()
    }

    /**
     * Delete existing offline region if it exists
     */
    fun deleteExistingRegion(onComplete: (Boolean) -> Unit) {
        try {
            val mgr = OfflineManager.getInstance(context)

            mgr.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    if (offlineRegions.isNullOrEmpty()) {
                        onComplete(false)
                        return
                    }

                    val regionsToDelete = offlineRegions.filter {
                        try {
                            String(it.metadata, Charsets.UTF_8).startsWith(REGION_NAME)
                        } catch (e: Exception) {
                            false
                        }
                    }

                    if (regionsToDelete.isEmpty()) {
                        onComplete(false)
                        return
                    }

                    var remainingDeletions = regionsToDelete.size
                    var anyDeleted = false

                    val deleteCallback = object : OfflineRegion.OfflineRegionDeleteCallback {
                        override fun onDelete() {
                            anyDeleted = true
                            remainingDeletions--
                            if (remainingDeletions == 0) {
                                onComplete(anyDeleted)
                            }
                        }

                        override fun onError(error: String) {
                            // Log or handle error
                            remainingDeletions--
                            if (remainingDeletions == 0) {
                                onComplete(anyDeleted)
                            }
                        }
                    }

                    regionsToDelete.forEach { region ->
                        region.delete(deleteCallback)
                    }
                }

                override fun onError(error: String) {
                    onComplete(false)
                }
            })
        } catch (e: Exception) {
            onComplete(false)
        }
    }

    /**
     * Start downloading world tiles at the specified zoom level
     */
    fun startWorldDownload(
        pixelRatio: Float,
        styleUri: String,
        maxZoom: Int,
        onProgress: (DownloadProgress) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit
    ) {
        // World bounds
        val bounds = LatLngBounds.Builder()
            .include(LatLng(85.0, -180.0))  // North-West (max latitude for Web Mercator)
            .include(LatLng(-85.0, 180.0))   // South-East
            .build()

        val styleForDownload = styleUriForOffline(styleUri)

        val definition: OfflineRegionDefinition = OfflineTilePyramidRegionDefinition(
            styleForDownload,
            bounds,
            0.0,
            maxZoom.toDouble(),
            pixelRatio
        )


        val metadata = "${REGION_NAME}_zoom${maxZoom}_${System.currentTimeMillis()}"
            .toByteArray(Charsets.UTF_8)

        val mgr = OfflineManager.getInstance(context)

        mgr.createOfflineRegion(definition, metadata,
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(region: OfflineRegion) {
                    var lastProgress = DownloadProgress(0, 0, 0, false)
                    var isFinished = false


                    // Add these:
                    var retryCount = 0
                    val maxRetries = 100
                    val retryDelayMs = 100L
                    val handler = android.os.Handler(android.os.Looper.getMainLooper())

                    region.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            val isPrecise = status.isRequiredResourceCountPrecise

                            val req = if (isPrecise) status.requiredResourceCount else 0L
                            val done = status.completedResourceCount

                            val pct = if (isPrecise && req > 0L) {
                                ((done.toDouble() / req.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                            } else 0

                            val progress = DownloadProgress(
                                completedResources = done,
                                requiredResources = req,
                                percentComplete = pct,
                                isComplete = status.isComplete
                            )

                            // Improve reporting: update if counts change (not only percent)
                            if (progress.percentComplete != lastProgress.percentComplete ||
                                progress.isComplete != lastProgress.isComplete ||
                                progress.completedResources != lastProgress.completedResources ||
                                progress.requiredResources != lastProgress.requiredResources
                            ) {
                                lastProgress = progress
                                onProgress(progress)
                            }

                            if (status.isComplete && !isFinished) {
                                isFinished = true
                                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                markDownloadComplete(maxZoom)
                                onComplete()
                            }
                        }

                        override fun onError(error: OfflineRegionError) {
                            val msg = (error.message ?: "Unknown offline download error").trim()
                            val looksLikeTimeout = msg.contains("timeout", ignoreCase = true) ||
                                    msg.contains("timed out", ignoreCase = true)

                            // If it's a timeout, DON'T fail the whole job—retry
                            if (!isFinished && looksLikeTimeout && retryCount < maxRetries) {
                                retryCount++

                                // Keep region alive; restart after a short delay
                                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                handler.postDelayed({
                                    if (!isFinished) region.setDownloadState(OfflineRegion.STATE_ACTIVE)
                                }, retryDelayMs)

                                // Tell UI it's retrying (so you can see it immediately)
                                onError("timeout (retry $retryCount/$maxRetries in ${retryDelayMs}ms)")
                                return
                            }

                            // Non-timeout (or too many retries): stop and fail
                            region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            onError("Offline download error: $msg")
                        }

                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            onError("Tile count limit exceeded: $limit tiles")
                        }
                    })

                    region.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }


                override fun onError(error: String) {
                    onError("Failed to create offline region: $error")
                }
            })
    }

    /**
     * Calculate approximate tile count for a zoom level (whole world)
     */
    fun estimateTileCount(zoom: Int): Long {
        // For Web Mercator: tiles at zoom level z = 4^z
        // (2^z tiles horizontally × 2^z tiles vertically)
        return 4.0.pow(zoom).toLong()
    }



    private fun styleUriForOffline(styleUri: String): String {
        return if (styleUri.startsWith("asset://") || styleUri.startsWith("asset:///") ||
            styleUri.startsWith("file://")) {
            FALLBACK_DOWNLOAD_STYLE
        } else {
            styleUri
        }
    }



    // ------------------------------------------------------------------
    // Route corridor: the map along From -> To, so the moving map works in airplane mode.
    // ------------------------------------------------------------------

    data class RouteProgress(
        val segment: Int,
        val segments: Int,
        val percentOfSegment: Int,
        val completedTiles: Long,
        val isComplete: Boolean
    ) {
        val overallPercent: Int
            get() = if (segments == 0) 0 else
                (((segment.toDouble() + percentOfSegment / 100.0) / segments) * 100).toInt().coerceIn(0, 100)
    }

    fun routeDownloadLabel(): String? = prefs.getString(KEY_ROUTE_DONE, null)

    /** Corridor boxes along the great circle, each segment <= [segNm] long, widened by [marginDeg]. */
    fun routeBoxes(
        fromLat: Double, fromLon: Double, toLat: Double, toLon: Double,
        segNm: Double = 120.0, marginDeg: Double = 0.75
    ): List<LatLngBounds> {
        val total = com.adityaapte.virtualcockpit.navmath.distanceNm(fromLat, fromLon, toLat, toLon)
        val n = kotlin.math.max(1, kotlin.math.ceil(total / segNm).toInt())
        val out = ArrayList<LatLngBounds>(n)
        var prev = fromLat to fromLon
        for (i in 1..n) {
            val next = com.adityaapte.virtualcockpit.navmath.intermediatePoint(fromLat, fromLon, toLat, toLon, i.toDouble() / n)
            val s = kotlin.math.min(prev.first, next.first) - marginDeg
            val nn = kotlin.math.max(prev.first, next.first) + marginDeg
            val w = kotlin.math.min(prev.second, next.second) - marginDeg
            val e = kotlin.math.max(prev.second, next.second) + marginDeg
            out += LatLngBounds.from(nn.coerceAtMost(85.0), e.coerceAtMost(180.0), s.coerceAtLeast(-85.0), w.coerceAtLeast(-180.0))
            prev = next
        }
        return out
    }

    /** Rough tile count for boxes over a zoom range (overlaps counted twice, so an upper bound). */
    fun estimateTiles(boxes: List<LatLngBounds>, minZoom: Int, maxZoom: Int): Long {
        fun tx(lon: Double, z: Int) = ((lon + 180.0) / 360.0 * (1 shl z)).toLong()
        fun ty(lat: Double, z: Int): Long {
            val r = Math.toRadians(lat)
            return ((1.0 - kotlin.math.ln(kotlin.math.tan(r) + 1.0 / kotlin.math.cos(r)) / Math.PI) / 2.0 * (1 shl z)).toLong()
        }
        var total = 0L
        for (b in boxes) for (z in minZoom..maxZoom) {
            total += (tx(b.longitudeEast, z) - tx(b.longitudeWest, z) + 1) *
                (ty(b.latitudeSouth, z) - ty(b.latitudeNorth, z) + 1)
        }
        return total
    }

    /**
     * Downloads the corridor one segment at a time (zoom 0..maxZoom), plus a wide low-zoom box
     * around the whole route for context. Tiles shared between segments are stored once.
     */
    fun startRouteDownload(
        label: String,
        pixelRatio: Float,
        fromLat: Double, fromLon: Double, toLat: Double, toLon: Double,
        maxZoom: Int,
        onProgress: (RouteProgress) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit
    ) {
        val wide = routeBoxes(fromLat, fromLon, toLat, toLon, segNm = 100000.0, marginDeg = 3.0)
        val jobs: List<Pair<LatLngBounds, Int>> =
            wide.map { it to kotlin.math.min(7, maxZoom) } +
                routeBoxes(fromLat, fromLon, toLat, toLon).map { it to maxZoom }
        val style = FALLBACK_DOWNLOAD_STYLE
        val mgr = OfflineManager.getInstance(context)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        prefs.edit().remove(KEY_ROUTE_DONE).apply()

        fun runJob(i: Int) {
            if (i >= jobs.size) {
                prefs.edit().putString(KEY_ROUTE_DONE, label).apply()
                onProgress(RouteProgress(jobs.size, jobs.size, 0, 0, true))
                onComplete()
                return
            }
            val (bounds, z) = jobs[i]
            val def = OfflineTilePyramidRegionDefinition(style, bounds, 0.0, z.toDouble(), pixelRatio)
            val meta = "${ROUTE_REGION}_${label}_$i".toByteArray(Charsets.UTF_8)
            mgr.createOfflineRegion(def, meta, object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(region: OfflineRegion) {
                    var done = false
                    var retries = 0
                    region.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            val req = status.requiredResourceCount
                            val pct = if (req > 0) ((status.completedResourceCount * 100) / req).toInt().coerceIn(0, 100) else 0
                            onProgress(RouteProgress(i, jobs.size, pct, status.completedTileCount, false))
                            if (status.isComplete && !done) {
                                done = true
                                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                handler.post { runJob(i + 1) }
                            }
                        }

                        override fun onError(error: OfflineRegionError) {
                            if (done) return
                            region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            if (retries < 20) {
                                retries++
                                onError("Network hiccup, retrying (${retries}/20): ${error.message}")
                                handler.postDelayed({ if (!done) region.setDownloadState(OfflineRegion.STATE_ACTIVE) }, 2000)
                            } else {
                                done = true
                                onError("Route map download failed: ${error.message}")
                            }
                        }

                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            done = true
                            region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            onError("Tile limit exceeded ($limit). Try a lower detail level.")
                        }
                    })
                    region.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }

                override fun onError(error: String) {
                    onError("Could not start the route map download: $error")
                }
            })
        }
        runJob(0)
    }
}


