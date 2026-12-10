package com.adityaapte.virtualcockpit

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.navmath.AdsbJson
import com.adityaapte.virtualcockpit.navmath.LiveFix
import com.adityaapte.virtualcockpit.navmath.LivePolicy
import com.adityaapte.virtualcockpit.navmath.distanceNm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Flight tracker: follows one aircraft that is already flying, from the free adsb.lol live API
 * (ODbL 1.0, worldwide volunteer receivers, no key needed). The reports drive the PFD, HSI, map and
 * FMS like DEMO does, through [com.adityaapte.virtualcockpit.flightdata.FlightDataSource.startLive].
 *
 * Budget: the keyless tier allows 500 requests a day per IP and refuses bursts, so polling follows
 * [LivePolicy] (10 s low / 30 s cruise / 60 s ground or stale). An optional personal key (free from
 * adsb.lol) doubles the rate. The phone's daily count is kept here so the user sees what is left.
 */
object LiveTrackStore {
    const val ATTRIBUTION = "Live data: adsb.lol (ODbL 1.0)"
    private const val BASE = "https://api.adsb.lol/v2/"
    private const val PREFS = "tracker"
    const val FREE_PER_DAY = 500

    data class State(
        val tracking: Boolean = false,
        val hex: String? = null,
        val label: String? = null,
        /** Route found for the callsign ("VOMM → VICG"), offline, from the bundled VRS standing data. */
        val route: String? = null,
        val lastFix: LiveFix? = null,
        /** elapsedRealtime of the last successful request. */
        val lastOkMs: Long = 0L,
        val nextPollMs: Long = 0L,
        val error: String? = null,
        val requestsToday: Int = 0,
        val limited: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Route of the tracked flight, for the app to load as the active route (and restore after). */
    val routeRequest = MutableStateFlow<Pair<Waypoint, Waypoint>?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pollJob: Job? = null

    class HttpError(val code: Int, val retryAfterS: Long?) : Exception("HTTP $code")

    fun online(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun apiKey(ctx: Context): String? = prefs(ctx).getString("adsblol_key", null)?.trim()?.takeIf { it.isNotEmpty() }
    fun setApiKey(ctx: Context, key: String?) { prefs(ctx).edit().putString("adsblol_key", key?.trim()).apply() }

    /** adsb.lol counts in fixed 24 h buckets aligned to the Unix epoch, so this does too. */
    private fun today() = System.currentTimeMillis() / 86_400_000L
    fun requestsToday(ctx: Context): Int {
        val p = prefs(ctx)
        return if (p.getLong("day", -1) == today()) p.getInt("count", 0) else 0
    }
    private fun countRequest(ctx: Context): Int {
        val n = requestsToday(ctx) + 1
        prefs(ctx).edit().putLong("day", today()).putInt("count", n).apply()
        _state.value = _state.value.copy(requestsToday = n)
        return n
    }

    private fun get(ctx: Context, path: String): List<LiveFix> {
        countRequest(ctx)
        val c = (URL(BASE + path).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("User-Agent", "VirtualCockpit/2 (Android flight tracker)")
            setRequestProperty("Accept", "application/json")
            apiKey(ctx)?.let { setRequestProperty("x-api-key", it) }
        }
        try {
            val code = c.responseCode
            if (code != 200) throw HttpError(code, c.getHeaderField("Retry-After")?.trim()?.toLongOrNull())
            val body = c.inputStream.bufferedReader().use { it.readText() }
            return AdsbJson.parse(body, SystemClock.elapsedRealtime() / 1000.0)
        } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private val hexRe = Regex("^~?[0-9A-F]{6}$")
    private val regRe = Regex("^([A-Z0-9]{1,2}-[A-Z0-9]{2,5}|N[0-9][0-9A-Z]{1,4})$")

    sealed interface Search {
        data class Found(val aircraft: List<LiveFix>) : Search
        data class Failed(val message: String) : Search
    }

    /**
     * Finds airborne aircraft by flight number ("6E 2098" or "IGO2098"), callsign, registration
     * ("VT-IJK") or ICAO hex ("800C1B"). At most 3 requests.
     */
    suspend fun search(ctx: Context, query: String): Search = withContext(Dispatchers.IO) {
        val raw = query.trim().uppercase()
        val q = raw.replace(" ", "")
        if (q.length < 2) return@withContext Search.Failed("Type a flight number, callsign, registration or hex code.")
        val paths = buildList {
            if (hexRe.matches(q)) add("hex/" + q.lowercase())
            if (regRe.matches(q)) add("reg/" + enc(q))
            FlightRoutes.callsigns(ctx, q).take(2).forEach { add("callsign/" + enc(it)) }
            if (q.length in 3..8 && q.all { it.isLetterOrDigit() }) add("callsign/" + enc(q))
        }.distinct().take(3)
        if (paths.isEmpty()) return@withContext Search.Failed("\"$raw\" doesn't look like a flight number, callsign, registration or hex code.")
        val found = LinkedHashMap<String, LiveFix>()
        var err: String? = null
        for (p in paths) {
            try { get(ctx, p).forEach { found.putIfAbsent(it.hex, it) } }
            catch (e: HttpError) { err = httpMessage(e) }
            catch (e: Exception) { err = "No connection to adsb.lol (${e.javaClass.simpleName})." }
        }
        if (found.isNotEmpty()) Search.Found(found.values.sortedBy { it.onGround })
        else Search.Failed(err ?: "$raw isn't being received right now. It may be on the ground, outside receiver coverage, or flying under another callsign.")
    }

    /** Aircraft within [radiusNm] of a point, nearest first (one request). */
    suspend fun nearby(ctx: Context, lat: Double, lon: Double, radiusNm: Int = 100): Search = withContext(Dispatchers.IO) {
        try {
            val l = get(ctx, "point/%.4f/%.4f/%d".format(java.util.Locale.US, lat, lon, radiusNm))
            if (l.isEmpty()) Search.Failed("No aircraft received within $radiusNm NM.")
            else Search.Found(l.sortedWith(compareBy<LiveFix> { it.onGround }.thenBy { distanceNm(lat, lon, it.lat, it.lon) }).take(60))
        } catch (e: HttpError) { Search.Failed(httpMessage(e)) }
        catch (e: Exception) { Search.Failed("No connection to adsb.lol (${e.javaClass.simpleName}).") }
    }

    private fun httpMessage(e: HttpError) = when (e.code) {
        429 -> "adsb.lol's free limit is used up for now" + (e.retryAfterS?.let { " (try again in ${it / 60 + 1} min)" } ?: "") +
            ". Mobile networks share one address between many users; Wi-Fi or a free personal key helps."
        401, 403 -> "adsb.lol refused the request (HTTP ${e.code}). If you set a personal key, check it."
        else -> "adsb.lol answered HTTP ${e.code}."
    }

    /** Starts following [first] (from a search): instruments switch to it until [stop]. */
    fun start(ctx: Context, first: LiveFix) {
        val app = ctx.applicationContext
        val flight = (app as VirtualCockpitApp).flight
        pollJob?.cancel()
        routeRequest.value = null
        val label = first.callsign ?: first.reg ?: first.hex.uppercase()
        _state.value = State(tracking = true, hex = first.hex, label = label, lastFix = first, lastOkMs = SystemClock.elapsedRealtime(),
            requestsToday = requestsToday(app))
        flight.startLive()
        flight.onLiveFix(first)
        // Route from the bundled standing data (offline): loaded as the active route while tracking.
        first.callsign?.let { cs ->
            scope.launch {
                val r = runCatching { FlightRoutes.lookup(app, cs) }.getOrNull()
                if (r is FlightRoutes.Result.Found && _state.value.hex == first.hex) {
                    // Multi-leg flight numbers: the leg the aircraft is on adds the least detour.
                    val la = first.lat; val lo = first.lon
                    val leg = r.legs.minByOrNull { l ->
                        distanceNm(la, lo, l.from.lat, l.from.lon) + distanceNm(la, lo, l.to.lat, l.to.lon) -
                            distanceNm(l.from.lat, l.from.lon, l.to.lat, l.to.lon)
                    } ?: r.legs.first()
                    _state.value = _state.value.copy(route = "${leg.from.ident} → ${leg.to.ident}")
                    routeRequest.value = leg.from to leg.to
                }
            }
        }
        pollJob = scope.launch {
            var waitS = 2.0
            while (isActive) {
                val st = _state.value
                val f = flight.nav.value.live
                waitS = LivePolicy.intervalS(f?.altFt, f?.vsFpm, f?.onGround == true, f?.ageS ?: 0.0, apiKey(app) != null)
                    .coerceAtLeast(if (st.error != null) 15.0 else 0.0)
                _state.value = st.copy(nextPollMs = SystemClock.elapsedRealtime() + (waitS * 1000).toLong())
                delay((waitS * 1000).toLong())
                val hex = _state.value.hex ?: break
                // Off screen: no requests (the free budget is per day); resume when the app is back.
                while (isActive && !flight.isUiVisible) delay(5_000)
                try {
                    val l = withContext(Dispatchers.IO) { get(app, "hex/" + hex) }
                    val fix = l.firstOrNull { it.hex == hex }
                    if (fix != null) {
                        // Terrain under the aircraft (tiles on the phone): the floor for vertical dead reckoning.
                        withContext(Dispatchers.IO) {
                            runCatching { DemTiles.gridM(app, fix.lat, fix.lon, 1, 1, 1.0 / 60)?.get(0)?.let { it / 0.3048 } }.getOrNull()
                        }.let { flight.setLiveFloorFt(it) }
                        flight.onLiveFix(fix)
                        _state.value = _state.value.copy(lastFix = fix, lastOkMs = SystemClock.elapsedRealtime(), error = null, limited = false)
                    } else _state.value = _state.value.copy(error = "No report: out of receiver coverage, or landed.", lastOkMs = SystemClock.elapsedRealtime())
                } catch (e: HttpError) {
                    _state.value = _state.value.copy(error = httpMessage(e), limited = e.code == 429)
                    if (e.code == 429) delay(((e.retryAfterS ?: 120L).coerceIn(30L, 3600L)) * 1000)
                } catch (e: Exception) {
                    _state.value = _state.value.copy(error = "No connection (${e.javaClass.simpleName}); dead-reckoning.")
                }
            }
        }
    }

    fun stop(ctx: Context) {
        pollJob?.cancel(); pollJob = null
        routeRequest.value = null
        _state.value = State(requestsToday = requestsToday(ctx))
        (ctx.applicationContext as VirtualCockpitApp).flight.stopLive()
    }
}
