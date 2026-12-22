package com.adityaapte.virtualcockpit

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * The aircraft trail drawn on the map. It is fed from the app root for every GPS fix, so it keeps
 * growing while another pane is shown and survives a pane switch or a process restart (Aditya, 15 Dec:
 * "if we switch tabs and return to the map the trail is lost"). A trail older than [MAX_GAP_MS]
 * (a new flight) starts fresh, and so does a different flight plan ([onRoute]), taxiing out again after parking
 * at a stand (RouteController) and "Clear trail" in the map's LAYERS menu.
 */
object TrailStore {
    private const val MAX_POINTS = 3000
    private const val MIN_STEP_DEG2 = 1e-8          // ~10 m: no points while standing still
    private const val MAX_GAP_MS = 6 * 3600_000L
    private const val SAVE_EVERY_MS = 60_000L

    private val _points = MutableStateFlow<List<Pair<Double, Double>>>(emptyList())
    /** (lat, lon), oldest first. */
    val points: StateFlow<List<Pair<Double, Double>>> = _points

    private var lastAddMs = 0L
    private var lastSaveMs = 0L
    private var loaded = false

    private fun file(ctx: Context) = File(ctx.filesDir, "trail.txt")

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val f = file(ctx)
            if (!f.exists() || System.currentTimeMillis() - f.lastModified() > MAX_GAP_MS) return
            _points.value = f.readLines().mapNotNull { l ->
                val p = l.split(','); if (p.size != 2) null else p[0].toDoubleOrNull()?.let { a -> p[1].toDoubleOrNull()?.let { a to it } }
            }.takeLast(MAX_POINTS)
            lastAddMs = System.currentTimeMillis()
        }
    }

    /** The real trail while a demo runs, null otherwise. */
    private var real: List<Pair<Double, Double>>? = null

    /**
     * A demo draws its own trail and never touches the real one, which comes back when the demo stops. Demo points
     * used to be saved with it and pushed out the oldest real ones (Fold test, build 368).
     */
    fun setDemo(on: Boolean) {
        val r = real
        if (on && r == null) { real = _points.value; _points.value = emptyList() }
        else if (!on && r != null) { _points.value = r; real = null }
    }

    fun add(ctx: Context, lat: Double, lon: Double) {
        val now = System.currentTimeMillis()
        if (append(lat, lon, now) && real == null && now - lastSaveMs > SAVE_EVERY_MS) { lastSaveMs = now; save(ctx) }
    }

    /** Adds a point to the trail shown; false when the aircraft has not moved. */
    internal fun append(lat: Double, lon: Double, now: Long): Boolean {
        if (real == null && lastAddMs != 0L && now - lastAddMs > MAX_GAP_MS) _points.value = emptyList()
        val last = _points.value.lastOrNull()
        if (last != null) {
            val dy = last.first - lat; val dx = last.second - lon
            if (dx * dx + dy * dy < MIN_STEP_DEG2) return false
        }
        if (real == null) lastAddMs = now
        _points.value = _points.value.takeLast(MAX_POINTS - 1) + (lat to lon)
        return true
    }

    fun save(ctx: Context) = runCatching {
        file(ctx).writeTextAtomic((real ?: _points.value).joinToString("\n") { "%.6f,%.6f".format(java.util.Locale.US, it.first, it.second) })
    }

    /** Clears the trail shown: during a demo only the demo's own. */
    fun clear(ctx: Context) {
        _points.value = emptyList()
        if (real == null) runCatching { file(ctx).delete() }
    }

    /**
     * Activating a different flight plan (other departure or destination) starts a fresh trail. The plan key is
     * kept on disk, so reopening the app on the same plan keeps the trail (Aditya 16 Dec: when does it reset?).
     */
    fun onRoute(ctx: Context, key: String?) {
        if (key == null) return
        val prefs = ctx.getSharedPreferences("trail", Context.MODE_PRIVATE)
        val old = prefs.getString("route", null)
        if (old == key) return
        if (old != null) {
            if (real != null) { real = emptyList(); runCatching { file(ctx).delete() } } else clear(ctx)
        }
        prefs.edit().putString("route", key).apply()
    }
}
