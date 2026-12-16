package com.adityaapte.virtualcockpit

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.adityaapte.virtualcockpit.navmath.PortalJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-flight Wi-Fi: many airline portals serve a small flight-data JSON (position, altitude, speed,
 * flight number) free to every connected passenger, the data behind the moving map. This reads
 * only those public portal pages: no login, no paid access, nothing bypassed. Probed only on Wi-Fi
 * whose name looks like an aircraft network, or when moving faster than 150 kt.
 *
 * Endpoints are from public write-ups (see Settings > Licences); providers change them, so each is
 * best effort and silently skipped when it does not answer.
 */
object WifiPortal {
    data class Endpoint(val url: String, val provider: String, val speedUnit: String = "kt", val distUnit: String = "nm")

    val endpoints = listOf(
        Endpoint("https://www.aainflight.com/device", "American Airlines"),
        Endpoint("https://getconnected.southwestwifi.com/current.json", "Southwest", speedUnit = "mph", distUnit = "mi"),
        Endpoint("https://airborne.gogoinflight.com/abp/ws/absServices/statusTray", "Gogo", speedUnit = "mph"),
        Endpoint("http://map.boardconnect.aero/api/flightdata", "Lufthansa BoardConnect"),
        Endpoint("https://www.unitedwifi.com/portal/r/getAllSessionData", "United"),
        Endpoint("http://services.inflightpanasonic.aero/inflight/services/flightdata/v1/flightdata", "Panasonic eXConnect"),
    )

    data class State(
        val onWifi: Boolean = false, val ssid: String? = null, val airlineGuess: String? = null,
        val provider: String? = null, val data: PortalJson.Data? = null, val lastOkMs: Long? = null, val status: String = "Not on Wi-Fi",
    ) {
        /** Portal data no older than a minute. */
        fun fresh(now: Long = System.currentTimeMillis()) = data != null && lastOkMs != null && now - lastOkMs < 60_000
    }

    private val _s = MutableStateFlow(State())
    val state: StateFlow<State> = _s.asStateFlow()
    private var started = false
    private var working: Endpoint? = null

    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            while (true) {
                runCatching { poll(app) }
                delay(if (working != null) 15_000 else 45_000)
            }
        }
    }

    private fun wifiNetwork(ctx: Context): Network? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.allNetworks.firstOrNull { n -> cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    @Suppress("DEPRECATION")
    private fun ssid(ctx: Context): String? = runCatching {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wm.connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
    }.getOrNull()

    private suspend fun poll(ctx: Context) {
        val portalOn = Features.isOn(AppFeature.WIFI_PORTAL)
        val airlineOn = Features.isOn(AppFeature.WIFI_AIRLINE)
        if (!portalOn && !airlineOn) { _s.value = State(status = "Switched off"); working = null; return }
        val net = wifiNetwork(ctx)
        if (net == null) { _s.value = State(status = "Not on Wi-Fi"); working = null; return }
        val name = ssid(ctx)
        val guess = PortalJson.airlineFromSsid(name)
        val gs = runCatching { (ctx as VirtualCockpitApp).flight.nav.value.groundSpeedKt }.getOrNull() ?: 0.0
        val prev = _s.value
        val base = prev.copy(onWifi = true, ssid = name, airlineGuess = if (airlineOn) guess else null)
        if (!portalOn) { _s.value = base.copy(status = "Portal data switched off", data = null); return }
        if (guess == null && gs < 150 && working == null) { _s.value = base.copy(status = "Wi-Fi is not an aircraft network"); return }
        val order = listOfNotNull(working) + endpoints.filter { it != working }
        for (e in order) {
            val body = fetch(net, e.url) ?: continue
            val d = PortalJson.parse(body, e.speedUnit, e.distUnit)
            if (d.useful) {
                working = e
                _s.value = base.copy(provider = e.provider, data = d, lastOkMs = System.currentTimeMillis(), status = "Flight data from ${e.provider} portal")
                return
            }
        }
        working = null
        _s.value = base.copy(status = "No flight data on this portal (or it needs a login)", data = if (prev.fresh()) prev.data else null)
    }

    private fun fetch(net: Network, url: String): String? = runCatching {
        val c = net.openConnection(URL(url)) as HttpURLConnection
        c.connectTimeout = 3000; c.readTimeout = 3000
        c.instanceFollowRedirects = false   // a redirect means a login/captive page: skip it
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "VirtualCockpit/2 (flight companion)")
        try {
            if (c.responseCode != 200) return@runCatching null
            val type = c.contentType ?: ""
            if (type.contains("html", ignoreCase = true)) return@runCatching null
            c.inputStream.use { ins ->
                val buf = ByteArray(64 * 1024)
                var n = 0
                while (n < buf.size) { val r = ins.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                String(buf, 0, n, Charsets.UTF_8)
            }
        } finally { c.disconnect() }
    }.getOrNull()
}
