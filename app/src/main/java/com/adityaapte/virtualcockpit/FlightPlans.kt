package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One saved trip. Flight number, date and seat come from a boarding pass or are typed in. */
data class FlightPlan(
    val id: String,
    val from: Waypoint,
    val to: Waypoint,
    val flight: String? = null,
    val date: String? = null,      // yyyy-MM-dd, local date of departure
    val seat: String? = null,
    val passenger: String? = null,
    /** ICAO aircraft type (A20N, B77W ...), picks the 3D model; null = generic. */
    val aircraft: String? = null,
    val createdMs: Long = System.currentTimeMillis(),
    val routeMapDone: Boolean = false,
    /** Airway fixes between the airports (Waypoint.name = airway flown to the fix, "DCT" if none). */
    val via: List<Waypoint> = emptyList(),
    /** An airway route was looked for (empty [via] then means none was found). */
    val airwaysChecked: Boolean = false,
    /** Fly the airway route (true) or a straight line (false). Superseded by [routeMode] once set. */
    val useAirways: Boolean = true,
    /** Path this flight number actually flew recently (adsb.lol): points WP01.., Waypoint.name = "DCT". */
    val asFlown: List<Waypoint> = emptyList(),
    /** "IGO2341 · 7 Dec" for the as-flown path; null if none was looked for or found. */
    val asFlownInfo: String? = null,
    /** "AWY", "FLOWN" or "DCT"; null = from [useAirways]. */
    val routeMode: String? = null,
) {
    val title: String get() = "${from.ident} → ${to.ident}"
    val mode: String get() = routeMode?.takeIf { (it == "AWY" && via.isNotEmpty()) || (it == "FLOWN" && asFlown.isNotEmpty()) || it == "DCT" }
        ?: when { useAirways && via.isNotEmpty() -> "AWY"; useAirways && asFlown.isNotEmpty() -> "FLOWN"; else -> "DCT" }
    /** The fixes GPS NAV flies: the airway route or the as-flown path when chosen, else none (straight line). */
    val activeVia: List<Waypoint> get() = when (mode) { "AWY" -> via; "FLOWN" -> asFlown; else -> emptyList() }
    /** "VOMM DCT RINTO Q23 IBANI ... DCT VICG" */
    val routeText: String? get() = if (via.isEmpty()) null else buildString {
        append(from.ident).append(" DCT")
        var i = 0
        while (i < via.size) {
            val a = via[i].name
            if (i > 0 && a != "DCT") {
                var j = i
                while (j + 1 < via.size && via[j + 1].name == a) j++
                append(' ').append(a).append(' ').append(via[j].ident); i = j + 1; continue
            }
            append(' ').append(via[i].ident); i++
        }
        append(" DCT ").append(to.ident)
    }
}

/** Saved trips in files/plans.json (small, kept on the phone only). */
object FlightPlanStore {
    private val lock = Any()
    private val _plans = MutableStateFlow<List<FlightPlan>?>(null)

    private fun file(ctx: Context) = File(ctx.filesDir, "plans.json")

    fun plans(ctx: Context): StateFlow<List<FlightPlan>?> {
        if (_plans.value == null) synchronized(lock) { if (_plans.value == null) _plans.value = read(ctx) }
        return _plans.asStateFlow()
    }

    fun all(ctx: Context): List<FlightPlan> = plans(ctx).value.orEmpty()
    fun get(ctx: Context, id: String): FlightPlan? = all(ctx).firstOrNull { it.id == id }

    /** Adds a plan, or returns the existing one for the same route and date (no duplicates). */
    fun add(ctx: Context, p: FlightPlan): FlightPlan = synchronized(lock) {
        val list = all(ctx)
        list.firstOrNull { it.from.ident == p.from.ident && it.to.ident == p.to.ident && it.date == p.date && it.flight == p.flight }
            ?.let { old ->
                // Keep what is already known, fill in what the new one adds (e.g. seat from a boarding pass).
                val merged = old.copy(seat = p.seat ?: old.seat, passenger = p.passenger ?: old.passenger)
                write(ctx, list.map { if (it.id == old.id) merged else it }); return merged
            }
        write(ctx, listOf(p) + list)
        FlightPackDownloader.requestAuto(ctx, p.id)
        p
    }

    fun update(ctx: Context, p: FlightPlan) {
        val old = synchronized(lock) {
            val o = get(ctx, p.id)
            write(ctx, all(ctx).map { if (it.id == p.id) p else it })
            o
        }
        // New airports or flight on a plan: its pack starts by itself, whether or not its card is selected.
        if (old == null || old.from.ident != p.from.ident || old.to.ident != p.to.ident || old.flight != p.flight)
            FlightPackDownloader.requestAuto(ctx, p.id)
    }
    fun delete(ctx: Context, id: String) = synchronized(lock) {
        get(ctx, id)?.let { log(ctx, "delete $id ${it.from.ident}-${it.to.ident} ${it.flight.orEmpty()}") }
        WeatherStore.deletePlan(ctx, id)
        TerrainStore.deletePlan(ctx, id)
        write(ctx, all(ctx).filterNot { it.id == id })
    }

    private fun write(ctx: Context, list: List<FlightPlan>) {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id); put("from", wpJson(p.from)); put("to", wpJson(p.to))
                p.flight?.let { put("flight", it) }; p.date?.let { put("date", it) }
                p.seat?.let { put("seat", it) }; p.passenger?.let { put("passenger", it) }; p.aircraft?.let { put("aircraft", it) }
                put("created", p.createdMs); put("routeMap", p.routeMapDone)
                if (p.via.isNotEmpty()) put("via", JSONArray().apply { p.via.forEach { put(wpJson(it)) } })
                put("awyChecked", p.airwaysChecked); put("useAirways", p.useAirways)
                if (p.asFlown.isNotEmpty()) put("asFlown", JSONArray().apply { p.asFlown.forEach { put(wpJson(it)) } })
                p.asFlownInfo?.let { put("asFlownInfo", it) }; p.routeMode?.let { put("routeMode", it) }
            })
        }
        val f = file(ctx)
        // Safety net: the previous file is kept as plans.json.bak1..3 (newest first), and a write that
        // would drop more than one plan at once is logged, so a lost list can be found and restored.
        val before = _plans.value.orEmpty()
        if (before.size - list.size > 1) log(ctx, "WRITE DROPS ${before.size - list.size} plans: ${before.map { it.id }} -> ${list.map { it.id }}")
        if (f.isFile && f.length() > 2) runCatching {
            for (n in 3 downTo 2) File(f.parentFile, "plans.json.bak${n - 1}").takeIf { it.isFile }?.renameTo(File(f.parentFile, "plans.json.bak$n"))
            f.copyTo(File(f.parentFile, "plans.json.bak1"), overwrite = true)
        }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(f)
        _plans.value = list
    }

    /** Append-only diagnostics of plan deletions (files/plans_log.txt, small). */
    private fun log(ctx: Context, msg: String) = runCatching {
        val f = File(ctx.filesDir, "plans_log.txt")
        if (f.length() > 64_000) f.delete()
        f.appendText("${java.time.Instant.now()} $msg\n")
    }

    /**
     * Reads plans.json one plan at a time (a bad entry is skipped, not the whole list). If the file
     * cannot be parsed at all, it is kept aside as plans.json.corrupt-<time> and the newest backup is
     * used, so the next save can never overwrite the saved flights with an empty list.
     */
    private fun read(ctx: Context): List<FlightPlan> {
        val f = file(ctx)
        if (!f.isFile) return emptyList()
        parse(f)?.let { return it }
        log(ctx, "plans.json unreadable, trying backups")
        runCatching { f.copyTo(File(f.parentFile, "plans.json.corrupt-${System.currentTimeMillis()}")) }
        for (n in 1..3) parse(File(f.parentFile, "plans.json.bak$n"))?.let { log(ctx, "restored from bak$n"); return it }
        return emptyList()
    }

    private fun parse(f: File): List<FlightPlan>? = runCatching {
        if (!f.isFile) return null
        val arr = JSONArray(f.readText())
        (0 until arr.length()).mapNotNull { i -> runCatching {
            val o = arr.getJSONObject(i)
            FlightPlan(
                id = o.getString("id"),
                from = wpFrom(o.getJSONObject("from")) ?: return@mapNotNull null,
                to = wpFrom(o.getJSONObject("to")) ?: return@mapNotNull null,
                flight = o.optString("flight").ifBlank { null },
                date = o.optString("date").ifBlank { null },
                seat = o.optString("seat").ifBlank { null },
                passenger = o.optString("passenger").ifBlank { null },
                aircraft = o.optString("aircraft").ifBlank { null },
                createdMs = o.optLong("created", 0L),
                routeMapDone = o.optBoolean("routeMap", false),
                via = o.optJSONArray("via")?.let { a -> (0 until a.length()).mapNotNull { j -> wpFrom(a.getJSONObject(j)) } }.orEmpty(),
                airwaysChecked = o.optBoolean("awyChecked", false),
                useAirways = o.optBoolean("useAirways", true),
                asFlown = o.optJSONArray("asFlown")?.let { a -> (0 until a.length()).mapNotNull { j -> wpFrom(a.getJSONObject(j)) } }.orEmpty(),
                asFlownInfo = o.optString("asFlownInfo").ifBlank { null },
                routeMode = o.optString("routeMode").ifBlank { null },
            )
        }.getOrNull() }
    }.getOrNull()

    private fun wpJson(w: Waypoint) = JSONObject().put("ident", w.ident).put("name", w.name).put("lat", w.lat).put("lon", w.lon)
    private fun wpFrom(o: JSONObject): Waypoint? = runCatching {
        Waypoint(o.getString("ident"), o.optString("name"), o.getDouble("lat"), o.getDouble("lon"))
    }.getOrNull()

    fun newId(): String = java.util.UUID.randomUUID().toString().take(8)
}

/**
 * One tap downloads everything a trip needs for airplane mode: AAI AD 2 (India), OSM taxi maps for
 * both airports, and the route map (unless an offline basemap pack already covers the route).
 * Runs in an app-wide scope, so it carries on when the user leaves the screen. Each step is
 * retried with back-off; anything already on the phone is skipped.
 */
object FlightPackDownloader {
    enum class St { WAITING, RUNNING, DONE, SKIPPED, FAILED }
    data class Step(val key: String, val title: String, val st: St = St.WAITING, val detail: String? = null)
    data class PackState(val planId: String, val steps: List<Step>, val running: Boolean) {
        val failed get() = steps.count { it.st == St.FAILED }
        val done get() = steps.count { it.st == St.DONE || it.st == St.SKIPPED }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()
    private val _state = MutableStateFlow<Map<String, PackState>>(emptyMap())
    val state: StateFlow<Map<String, PackState>> = _state.asStateFlow()

    /** Back-off between attempts: 3 s, 10 s, 30 s (4 attempts in all). */
    private val BACKOFF_MS = longArrayOf(3_000, 10_000, 30_000)

    fun isRunning(planId: String) = jobs[planId]?.isActive == true

    private val autoStarted = HashSet<String>()
    /** True the first time it is asked for [planId] in this app run (the automatic pack start runs once). */
    @Synchronized fun autoStartOnce(planId: String): Boolean = autoStarted.add(planId)

    fun packKey(p: FlightPlan) = "${p.id}|${p.from.ident}|${p.to.ident}|${p.flight}"

    /**
     * Background auto-start of a new or changed plan's pack, on Wi-Fi only, without its card being selected
     * (VOMM-VOCB sat at PACK 4/10 for ~10 min until the card was tapped, Fold test build 250: the start lived in
     * the selected card's UI). Off Wi-Fi it waits and re-checks every minute.
     */
    private val pending = LinkedHashSet<String>()
    private var watcher: Job? = null
    fun requestAuto(ctx: Context, planId: String) {
        val app = ctx.applicationContext
        synchronized(pending) {
            pending += planId
            if (watcher?.isActive == true) return
            watcher = scope.launch {
                while (true) {
                    tryPending(app)
                    if (synchronized(pending) { pending.isEmpty() }) break
                    delay(60_000)
                }
            }
        }
    }

    private fun tryPending(ctx: Context) {
        if (!unmeteredNetwork(ctx)) return
        for (id in synchronized(pending) { pending.toList() }) {
            synchronized(pending) { pending -= id }
            val p = FlightPlanStore.get(ctx, id) ?: continue
            if (isRunning(id)) continue
            val st = status(ctx, p)
            if (st.done >= st.steps.size) continue
            if (autoStartOnce(packKey(p))) start(ctx, p)
        }
    }

    /** What is already on the phone for this plan, without downloading anything. */
    fun status(ctx: Context, p: FlightPlan): PackState = PackState(p.id, steps(ctx, p).map { s ->
        if (alreadyDone(ctx, p, s.key)) s.copy(st = St.DONE, detail = onPhoneDetail(ctx, p, s.key)) else s
    }, false)

    private fun onPhoneDetail(ctx: Context, p: FlightPlan, key: String): String = when (key) {
        "wx" -> wxAge(ctx, p)
        "typ" -> AdsbStore.typicalSummary(ctx, listOf(p.from.ident, p.to.ident))
        "flown" -> FlightPlanStore.get(ctx, p.id)?.asFlownInfo ?: "On this phone"
        "nat" -> NatStore.summary(ctx) ?: "On this phone"
        "orbits" -> SkyStore.ageText(ctx)?.let { "On this phone · $it" } ?: "On this phone"
        "terrain" -> TerrainStore.load(ctx, p.id)?.summary?.takeIf { it.isNotBlank() }?.let { "On this phone · $it" } ?: "On this phone"
        else -> "On this phone"
    }

    private fun wxAge(ctx: Context, p: FlightPlan): String {
        val ms = WeatherStore.route(ctx, p.id)?.fetchedMs ?: return "On this phone"
        val min = (System.currentTimeMillis() - ms) / 60_000
        return "Fetched " + when { min < 1 -> "just now"; min < 120 -> "$min min ago"; else -> "${min / 60} h ago" }
    }

    /** Refreshes only the weather of a plan (other steps untouched). */
    fun refreshWeather(ctx: Context, plan: FlightPlan) = start(ctx, plan, force = false, only = setOf("wx"))

    fun start(ctx: Context, plan: FlightPlan, force: Boolean = false, only: Set<String>? = null) {
        if (isRunning(plan.id)) return
        val app = ctx.applicationContext
        // Anything already on the phone (from this flight or another one sharing an airport)
        // is ticked before the run starts, so the count never drops and only gaps download.
        val initial = steps(app, plan).map { s ->
            if (only != null && s.key !in only) {
                if (alreadyDone(app, plan, s.key)) s.copy(st = St.DONE, detail = onPhoneDetail(app, plan, s.key)) else s
            } else if (only == null && !force && alreadyDone(app, plan, s.key) && !(s.key == "wx" && !WeatherStore.isFresh(app, plan)))
                s.copy(st = St.DONE, detail = onPhoneDetail(app, plan, s.key)) else s
        }
        publish(PackState(plan.id, initial, true))
        jobs[plan.id] = scope.launch {
            var cur = initial
            var mainDone = false
            val lock = Any()
            fun set(key: String, st: St, detail: String?) = synchronized(lock) {
                cur = cur.map { if (it.key == key) it.copy(st = st, detail = detail) else it }
                publish(PackState(plan.id, cur, !mainDone))
            }
            suspend fun runWithRetries(key: String) {
                var attempt = 0
                while (true) {
                    set(key, St.RUNNING, if (attempt == 0) null else "Retry $attempt of ${BACKOFF_MS.size}")
                    val r = runCatching { runStep(app, plan, key) { msg -> set(key, St.RUNNING, msg) } }
                    if (r.isSuccess) { val (st, d) = r.getOrThrow(); set(key, st, d); break }
                    val err = r.exceptionOrNull()?.message ?: "failed"
                    if (attempt >= BACKOFF_MS.size) { set(key, St.FAILED, err); break }
                    set(key, St.RUNNING, "Failed ($err). Retrying in ${BACKOFF_MS[attempt] / 1000} s")
                    delay(BACKOFF_MS[attempt])
                    attempt++
                }
            }
            // Independent per-airport and feed steps first, three at a time (they used to run one by one: a slow
            // Overpass taxi query held the pack at 4/10 for minutes, Fold test build 227); then the rest in order.
            val parallelKeys = initial.filter { s ->
                s.st != St.DONE && (only == null || s.key in only) &&
                    (s.key.startsWith("ad2:") || s.key.startsWith("taxi:") || s.key in setOf("typ", "cifp", "nat", "wx", "orbits", "terrain3d"))
            }.map { it.key }
            val gate = kotlinx.coroutines.sync.Semaphore(3)
            // The per-airport group runs alongside the ordered steps (airways, route, weather, terrain), so a slow
            // taxi map never holds them back (build 237: airway and terrain never started behind a stuck Overpass).
            val group = launch {
                parallelKeys.forEach { key ->
                    launch {
                        gate.acquire()
                        try {
                            if (!force && key != "wx" && alreadyDone(app, plan, key)) set(key, St.DONE, "On this phone")
                            else runWithRetries(key)
                        } finally { gate.release() }
                    }
                }
            }
            for (s in initial) {
                if (s.key in parallelKeys) continue
                if (s.st == St.DONE || (only != null && s.key !in only)) continue
                // Another flight's download may have fetched this airport since we started.
                if (!force && s.key != "wx" && alreadyDone(app, plan, s.key)) { set(s.key, St.DONE, "On this phone"); continue }
                if (s.key == "terrain" || s.key == "sat") {
                    // Terrain can be slow on long routes: it carries on in the background and the
                    // pack counts as finished without waiting for it (FMS › TERRAIN shows "loading").
                    val bgKey = "${plan.id}:${s.key}"
                    if (bgJobs[bgKey]?.isActive == true) { set(s.key, St.RUNNING, "In the background…"); continue }
                    set(s.key, St.RUNNING, "In the background…")
                    bgJobs[bgKey] = scope.launch {
                        runWithRetries(s.key)
                        synchronized(lock) { publish(PackState(plan.id, cur, !mainDone)) }
                    }
                    continue
                }
                runWithRetries(s.key)
            }
            group.join()
            synchronized(lock) { mainDone = true; publish(PackState(plan.id, cur, false)) }
        }
    }

    private val bgJobs = HashMap<String, Job>()

    /** True while this plan's terrain is still being fetched in the background. */
    fun terrainLoading(planId: String): String? =
        state.value[planId]?.steps?.firstOrNull { it.key == "terrain" && it.st == St.RUNNING }?.let { it.detail ?: "Loading…" }

    // Atomic: two plans' packs (auto-start + a new plan) publish from different threads, and a plain
    // read-modify-write could put back an older map (the card badge stuck at PACK 4/10, build 240).
    private fun publish(s: PackState) { _state.update { it + (s.planId to s) } }

    private fun steps(ctx: Context, p: FlightPlan): List<Step> = buildList {
        for (w in listOf(p.from, p.to).distinctBy { it.ident }) {
            if (ChartStore.isIndian(w.ident)) add(Step("ad2:${w.ident}", "${w.ident} AD 2 (AAI eAIP)"))
            add(Step("taxi:${w.ident}", "${w.ident} taxi map (OpenStreetMap)"))
        }
        if (ChartStore.isIndian(p.from.ident) && ChartStore.isIndian(p.to.ident))
            add(Step("awy", "Airway route (AAI ENR 4.4)"))
        val us = listOf(p.from.ident, p.to.ident).filter { CifpStore.isUs(it) }
        if (!p.flight.isNullOrBlank() && Features.isOn(AppFeature.TYPICAL_TRACKS))
            add(Step("flown", "Route ${p.flight} actually flew recently (adsb.lol)"))
        if (Features.isOn(AppFeature.TYPICAL_TRACKS))
            add(Step("typ", "Typical departure/arrival tracks (adsb.lol)"))
        if (com.adityaapte.virtualcockpit.navmath.NatTracks.crossesNat(p.from.lat, p.from.lon, p.to.lat, p.to.lon) && Features.isOn(AppFeature.NAT_TRACKS))
            add(Step("nat", "North Atlantic Tracks (FAA, refresh near departure)"))
        if (us.isNotEmpty()) add(Step("cifp", "${us.joinToString(" ")} SIDs, STARs, approaches (FAA CIFP)"))
        add(Step("route", "Route map ${p.from.ident} → ${p.to.ident}"))
        // Weather first: it is small and time-critical. Terrain last, in the background.
        add(Step("wx", "Weather: METAR, TAF, winds aloft"))
        add(Step("terrain", "Terrain profile, MORA, terrain colours"))
        if (Features.isOn(AppFeature.SPOT_VIEW) && Features.isOn(AppFeature.SATELLITE))
            add(Step("sat", "Satellite imagery for the 3D view (Sentinel-2)"))
        if (Features.isOn(AppFeature.SPOT_VIEW) && Features.isOn(AppFeature.TERRAIN_3D))
            add(Step("terrain3d", "Detailed 3D terrain round ${p.from.ident} and ${p.to.ident} (Copernicus GLO-30)"))
        if (Features.isOn(AppFeature.SAT_PASSES))
            add(Step("orbits", "Satellite orbits for ISS and Starlink passes (CelesTrak, refresh near departure)"))
    }

    private fun ends(p: FlightPlan) = listOf(p.from, p.to).map { Triple(it.ident, it.lat, it.lon) }

    private fun routePts(ctx: Context, p: FlightPlan) = (FlightPlanStore.get(ctx, p.id) ?: p).let { q ->
        (listOf(q.from) + q.activeVia + q.to).map { it.lat to it.lon }
    }

    private fun packCovers(ctx: Context, p: FlightPlan) = BasemapPacks.installed(ctx).filter { it.id != "world-low" }
        .any { it.covers(p.from.lat, p.from.lon) && it.covers(p.to.lat, p.to.lon) }

    private fun alreadyDone(ctx: Context, p: FlightPlan, key: String): Boolean {
        val icao = key.substringAfter(':')
        return when {
            key.startsWith("ad2:") -> AipStore.has(ctx, icao) && ChartStore.list(ctx, icao).isNotEmpty()
            key.startsWith("taxi:") -> GroundStore.has(ctx, icao)
            key == "route" -> packCovers(ctx, p) || (FlightPlanStore.get(ctx, p.id)?.routeMapDone == true)
            key == "wx" -> WeatherStore.route(ctx, p.id) != null
            key == "cifp" -> listOf(p.from.ident, p.to.ident).filter { CifpStore.isUs(it) }.all { CifpStore.has(ctx, it) }
            key == "terrain" -> (FlightPlanStore.get(ctx, p.id) ?: p).let { TerrainStore.has(ctx, it) }
            key == "sat" -> SatStore.hasRoute(ctx, routePts(ctx, p))
            key == "terrain3d" -> TerrainDetail.saved(ctx, ends(p))
            key == "awy" -> AirwayStore.has(ctx) && FlightPlanStore.get(ctx, p.id)?.airwaysChecked == true
            // Complete only with the message's last part (the TMI is in it): files saved before 2.17.1 kept
            // part one only (tracks V, W), so they are fetched again.
            key == "nat" -> NatStore.load(ctx)?.let { m -> m.tmi != null && (m.validToUtcMs ?: 0L) > System.currentTimeMillis() } == true
            key == "orbits" -> SkyStore.fresh(ctx)
            key == "typ" -> AdsbStore.typicalFresh(ctx, listOf(p.from.ident, p.to.ident))
            key == "flown" -> FlightPlanStore.get(ctx, p.id)?.asFlown?.isNotEmpty() == true
            else -> false
        }
    }

    private suspend fun runStep(ctx: Context, p: FlightPlan, key: String, progress: (String) -> Unit): Pair<St, String?> {
        val icao = key.substringAfter(':')
        return when {
            key.startsWith("ad2:") -> {
                progress("Finding the current AAI amendment…")
                ChartStore.fetchAaiAd2(ctx, icao)
                val rec = AipStore.ensure(ctx, icao)
                St.DONE to (rec?.let { aipSummary(it.data) } ?: "Saved (runway data could not be read)")
            }
            key.startsWith("taxi:") -> {
                val w = if (p.from.ident == icao) p.from else p.to
                progress("Fetching from OpenStreetMap…")
                GroundStore.fetch(ctx, icao, w.lat, w.lon)
                St.DONE to "%.1f MB".format(GroundStore.sizeBytes(ctx, icao) / 1e6)
            }
            key == "route" -> {
                if (packCovers(ctx, p)) return St.SKIPPED to "Covered by your offline basemap pack"
                routeMap(ctx, p, progress)
                FlightPlanStore.get(ctx, p.id)?.let { FlightPlanStore.update(ctx, it.copy(routeMapDone = true)) }
                St.DONE to "Corridor ±45 NM, zoom 10"
            }
            key == "awy" -> {
                if (!AirwayStore.has(ctx)) { progress("Reading AAI ENR 4.4…"); AirwayStore.fetch(ctx) }
                progress("Finding an airway route…")
                val via = AirwayStore.route(ctx, p.from, p.to)
                val cur = FlightPlanStore.get(ctx, p.id) ?: p
                val upd = cur.copy(via = via, airwaysChecked = true)
                FlightPlanStore.update(ctx, upd)
                if (via.isEmpty()) St.DONE to "No sensible airway route found: straight line"
                else St.DONE to "${via.size} fixes · ${upd.routeText}"
            }
            key == "nat" -> { progress("Fetching the NAT message…"); St.DONE to NatStore.fetch(ctx) }
            key == "orbits" -> { progress("Fetching orbits from CelesTrak…"); St.DONE to SkyStore.fetch(ctx) }
            key == "typ" -> { progress("Downloading typical tracks…"); St.DONE to AdsbStore.fetchTypical(ctx, listOf(p.from.ident, p.to.ident)) }
            key == "flown" -> {
                progress("Looking up ${p.flight}…")
                val cs = FlightRoutes.callsigns(ctx, p.flight.orEmpty())
                val own = if (cs.isEmpty()) null else AdsbStore.fetchFlownRoute(ctx, cs, p.from.ident, p.to.ident)
                // Fallback: the latest path any airline flew on this city pair (e.g. IndiGo flies alphanumeric callsigns).
                val r = own ?: AdsbStore.fetchPairRoute(ctx, p.from.ident, p.to.ident)
                if (r == null) St.DONE to "Not seen ${p.from.ident}→${p.to.ident} in the last few days of adsb.lol data"
                else {
                    val wps = flownWaypoints(r, p)
                    val cur = FlightPlanStore.get(ctx, p.id) ?: p
                    val day = java.text.SimpleDateFormat("d MMM", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(r.t0Ms))
                    val who = if (own != null) r.callsign else "${r.callsign}, same route (${p.flight} not seen)"
                    FlightPlanStore.update(ctx, cur.copy(asFlown = wps, asFlownInfo = "$who · $day"))
                    St.DONE to "$who on $day · ${wps.size} points"
                }
            }
            key == "cifp" -> St.DONE to CifpStore.fetch(ctx, listOf(p.from.ident, p.to.ident).filter { CifpStore.isUs(it) }.distinct(), progress)
            key == "terrain" -> {
                // After the airway step, so the profile follows the route that will be flown.
                St.DONE to TerrainStore.fetch(ctx, FlightPlanStore.get(ctx, p.id) ?: p, progress)
            }
            key == "sat" -> St.DONE to SatStore.fetchRoute(ctx, routePts(ctx, p), progress)
            key == "terrain3d" -> { progress("Fetching 30 m terrain round the airports…"); St.DONE to TerrainDetail.fetchFor(ctx, ends(p)) }
            key == "wx" -> {
                progress("Fetching METAR, TAF and winds aloft…")
                St.DONE to WeatherStore.fetch(ctx, p)
            }
            else -> St.SKIPPED to null
        }
    }

    /** As-flown path as waypoints, without the points within 5 NM of either airport. */
    private fun flownWaypoints(r: AdsbStore.FlownRoute, p: FlightPlan): List<Waypoint> =
        r.pts.filter { (la, lo, _) ->
            com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, p.from.lat, p.from.lon) > 5 &&
                com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, p.to.lat, p.to.lon) > 5
        }.mapIndexed { i, (la, lo, _) -> Waypoint("WP%02d".format(i + 1), "DCT", la, lo) }

    /** Wraps the MapLibre corridor download (callback API, main thread) as a suspend call. */
    private suspend fun routeMap(ctx: Context, p: FlightPlan, progress: (String) -> Unit) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Unit> { cont ->
            val mgr = OfflineDownloadManager(ctx)
            mgr.startRouteDownload(
                label = "${p.from.ident}-${p.to.ident} z10",
                pixelRatio = ctx.resources.displayMetrics.density,
                fromLat = p.from.lat, fromLon = p.from.lon, toLat = p.to.lat, toLon = p.to.lon,
                maxZoom = 10,
                onProgress = { rp -> if (!rp.isComplete) progress("Part ${rp.segment + 1} of ${rp.segments} · ${rp.overallPercent}%") },
                onComplete = { if (cont.isActive) cont.resume(Unit) },
                onError = { msg ->
                    if (msg.startsWith("Network hiccup")) progress(msg)
                    else if (cont.isActive) cont.resumeWithException(RuntimeException(msg))
                }
            )
        }
    }
}
