package com.adityaapte.virtualcockpit

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * Charts saved on this phone, one folder per airport: files/charts/<ICAO>/<name>.pdf.
 * Charts are fetched by the user's own phone from the official publisher and never re-hosted.
 */
object ChartStore {
    fun root(ctx: Context) = File(ctx.filesDir, "charts").apply { mkdirs() }
    fun dir(ctx: Context, icao: String) = File(root(ctx), icao.uppercase()).apply { mkdirs() }
    fun list(ctx: Context, icao: String): List<File> =
        (File(root(ctx), icao.uppercase()).listFiles { f -> f.name.endsWith(".pdf", true) } ?: emptyArray())
            .sortedWith(compareBy({ chartRank(it.name) }, { it.name }))
    fun sizeBytes(ctx: Context, icao: String) = list(ctx, icao).sumOf { it.length() }

    /** Aerodrome chart first, then approaches, then the rest. */
    private fun chartRank(n: String): Int {
        val u = n.uppercase()
        return when {
            "ADC" in u || "AERODROME" in u || "AIRPORT DIAGRAM" in u -> 0
            "ILS" in u || "RNP" in u || "VOR" in u || "IAC" in u || "APPROACH" in u -> 1
            "STAR" in u -> 2
            "SID" in u -> 3
            else -> 4
        }
    }

    /** Where to start looking for an airport's charts, by country prefix. Free official sources only. */
    fun sourceFor(icao: String): Pair<String, String>? {
        val c = icao.uppercase()
        return when {
            c.startsWith("V") && c.length == 4 && c[1] in "AEIO" ->
                "AAI eAIP (India)" to "https://aim-india.aai.aero/"
            c.startsWith("K") && c.length == 4 ->
                "FAA d-TPP (USA)" to "https://www.faa.gov/air_traffic/flight_info/aeronav/digital_products/dtpp/search/results/?cycle=current&ident=${c.drop(1)}"
            else -> null
        }
    }

    /** Last path part of [url], decoded; kept as it is when the site sends a malformed % escape. */
    fun fileNameOf(url: String): String {
        val last = url.substringBefore('?').substringAfterLast('/')
        return runCatching { URLDecoder.decode(last, "UTF-8") }.getOrDefault(last)
    }

    /** Downloads a PDF with the WebView's cookies. Returns the saved file. */
    fun download(ctx: Context, icao: String, url: String, userAgent: String?): File {
        val raw = fileNameOf(url)
        val safe = raw.replace(Regex("[^A-Za-z0-9 ._()-]"), "_").ifBlank { "chart" }
        val name = if (safe.endsWith(".pdf", true)) safe else "$safe.pdf"
        val out = File(dir(ctx, icao), name)
        val tmp = File(out.path + ".part")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20000
            readTimeout = 60000
            CookieManager.getInstance().getCookie(url)?.let { setRequestProperty("Cookie", it) }
            userAgent?.let { setRequestProperty("User-Agent", it) }
        }
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
        } finally { conn.disconnect() }
        // A real PDF starts with %PDF; anything else (an error page) is discarded.
        val head = tmp.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
        if (String(head) != "%PDF") { tmp.delete(); error("not a PDF (the site returned a web page)") }
        tmp.renameTo(out)
        learnTemplate(ctx, icao, url)
        return out
    }

    // ---- Direct fetch: once one airport's AD 2 PDF has been saved from the official site, the
    // same URL with another ICAO code fetches that airport's PDF without browsing. ----

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("charts", Context.MODE_PRIVATE)

    private fun learnTemplate(ctx: Context, icao: String, url: String) {
        val code = icao.uppercase()
        if (!url.contains(code)) return
        val prefix = sourceFor(code)?.first ?: return
        prefs(ctx).edit().putString("tpl_$prefix", url.replace(code, "{ICAO}")).apply()
    }

    fun directTemplate(ctx: Context, icao: String): String? =
        sourceFor(icao)?.first?.let { prefs(ctx).getString("tpl_$it", null) }

    fun fetchDirect(ctx: Context, icao: String): File {
        if (isIndian(icao)) return fetchAaiAd2(ctx, icao)
        val tpl = directTemplate(ctx, icao) ?: error("Save one airport's PDF from the site first")
        return download(ctx, icao, tpl.replace("{ICAO}", icao.uppercase()), null)
    }

    fun isIndian(icao: String) = icao.length == 4 && icao[0].uppercaseChar() == 'V' && icao[1].uppercaseChar() in "AEIO"

    // ---- AAI eAIP (India) ----
    // The AD 2 PDF of an aerodrome is at <eAIP>/pdf/eAIP/AD%202.1<ICAO>.pdf, where <eAIP> carries the
    // amendment (eaip-v2-11-2026, then eaip-v2-12-2026, ...). The PDF is the aerodrome text
    // (runways, frequencies, procedures); AAI does not publish the AD 2.24 chart graphics publicly.
    private const val AAI_HOST = "https://aim-india.aai.aero.in"

    private fun httpGetText(url: String): String? = runCatching {
        val c = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15000; readTimeout = 20000; instanceFollowRedirects = true }
        try { if (c.responseCode in 200..299) c.inputStream.bufferedReader().readText() else null } finally { c.disconnect() }
    }.getOrNull()

    private fun httpOk(url: String): Boolean = runCatching {
        val c = (URL(url).openConnection() as HttpURLConnection).apply { requestMethod = "HEAD"; connectTimeout = 15000; readTimeout = 15000 }
        try { c.responseCode in 200..299 } finally { c.disconnect() }
    }.getOrDefault(false)

    /** Current eAIP amendment folder, e.g. "eaip-v2-11-2026": from the AIM landing page, else by probing months. */
    fun aaiCurrentAmendment(ctx: Context): String? {
        val found = listOf("https://aim-india.aai.aero/", "$AAI_HOST/").firstNotNullOfOrNull { home ->
            httpGetText(home)?.let { html ->
                Regex("eaip-v2-(\\d{2})-(\\d{4})").findAll(html).map { it.value }.distinct()
                    .maxByOrNull { v -> v.substring(11, 15) + v.substring(8, 10) }
            }
        }
        val probe = found ?: run {
            val cal = java.util.Calendar.getInstance()
            (0..14).firstNotNullOfOrNull { back ->
                val c2 = (cal.clone() as java.util.Calendar).apply { add(java.util.Calendar.MONTH, 1 - back) }
                val v = "eaip-v2-%02d-%04d".format(java.util.Locale.US, c2.get(java.util.Calendar.MONTH) + 1, c2.get(java.util.Calendar.YEAR))
                v.takeIf { httpOk("$AAI_HOST/eaip/$it/index-en-GB.html") }
            }
        }
        probe?.let { prefs(ctx).edit().putString("aai_amdt", it).apply() }
        return probe ?: prefs(ctx).getString("aai_amdt", null)
    }

    fun fetchAaiAd2(ctx: Context, icao: String): File {
        val amdt = aaiCurrentAmendment(ctx) ?: error("could not find the current AAI eAIP amendment")
        val url = "$AAI_HOST/eaip/$amdt/pdf/eAIP/AD%202.1${icao.uppercase()}.pdf"
        val f = download(ctx, icao, url, null)
        prefs(ctx).edit().putString("ad2_${icao.uppercase()}", amdt).apply()
        // Parse the runway, frequency and ILS facts on the phone for the info card and generated graphics.
        runCatching { AipStore.parsePdf(ctx, icao, f) }
        return f
    }

    fun aaiAmendmentOf(ctx: Context, icao: String): String? = prefs(ctx).getString("ad2_${icao.uppercase()}", null)
}

/**
 * Fetch charts for an airport: the official site opens inside the app; every PDF the user taps
 * is saved to this phone for use in airplane mode.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ChartFetchScreen(icao: String, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val src = ChartStore.sourceFor(icao)
    var saved by remember { mutableStateOf(ChartStore.list(ctx, icao).map { it.name }) }
    var status by remember { mutableStateOf<String?>(null) }

    Column(modifier.fillMaxSize().background(Av.bg)) {
        Row(
            Modifier.fillMaxWidth().background(Av.panel).padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AvButton("DONE", onClick = onClose)
            if (ChartStore.isIndian(icao) || ChartStore.directTemplate(ctx, icao) != null) {
                AvButton("FETCH AD 2 PDF") {
                    status = "Fetching $icao AD 2 PDF…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { ChartStore.fetchDirect(ctx, icao) } }
                        status = r.fold({ "Saved ${it.name}" }, { "Direct fetch failed: ${it.plainMessage()}. Browse to it instead." })
                        saved = ChartStore.list(ctx, icao).map { it.name }
                    }
                }
            }
            Column(Modifier.weight(1f)) {
                Text("$icao charts · ${src?.first ?: "no free source known"}", color = Av.text, fontSize = AvType.xl, fontWeight = FontWeight.Bold)
                Text(status ?: "Open the airport (AD 2 › $icao) and tap each chart PDF you want. ${saved.size} saved.",
                    color = if (status != null) Av.amber else Av.dim, fontSize = AvType.base, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (src == null) {
            Text(
                "No free official chart source is set up for $icao yet. India (AAI) and the USA (FAA) are supported.",
                color = Av.dim, fontSize = AvType.lg, modifier = Modifier.padding(16.dp)
            )
            return@Column
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    // The eAIP uses frames and pop-up windows; allow them so its index is not blank.
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    settings.javaScriptCanOpenWindowsAutomatically = true
                    settings.setSupportMultipleWindows(false)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    val ua = settings.userAgentString
                    fun grab(url: String) {
                        status = "Saving ${ChartStore.fileNameOf(url)}…"
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { ChartStore.download(c, icao, url, ua) } }
                            status = r.fold({ "Saved ${it.name}" }, { "Could not save: ${it.plainMessage()}" })
                            saved = ChartStore.list(c, icao).map { it.name }
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val u = request.url.toString()
                            if (u.substringBefore('?').endsWith(".pdf", true)) { grab(u); return true }
                            return false
                        }
                    }
                    setDownloadListener { url, _, _, mime, _ ->
                        if (mime == "application/pdf" || url.substringBefore('?').endsWith(".pdf", true)) grab(url)
                    }
                    loadUrl(src.second)
                }
            },
            onRelease = { it.destroy() }
        )
    }
}

/** Charts pane for the MFD: pick an airport of the route, pick a chart, pinch to zoom. Works offline. */
/** What the CHARTS pane can show for an airport. */
sealed class ChartItem(val label: String) {
    object Info : ChartItem("INFO")
    object Diagram : ChartItem("DIAGRAM")
    class Ils(val runway: String) : ChartItem("ILS $runway")
    class Pdf(val file: File) : ChartItem(file.nameWithoutExtension)
}

/**
 * CHARTS: per airport, the parsed AD 2 info card, the generated airport diagram, a generated ILS
 * picture per ILS runway, then every saved PDF. All from files on the phone; works offline.
 */
@Composable
fun ChartsPane(airports: List<String>, autoChart: String? = null, nav: com.adityaapte.virtualcockpit.flightdata.NavData? = null, modifier: Modifier = Modifier) {
    Recomp.hit("charts")
    val ctx = LocalContext.current
    // The airport the phone is at (within 3 NM, below 60 kt), from the airport database: any airport
    // worldwide, not only the route's (Aditya, 15 Dec: "identify the airport the phone is at").
    var here by remember { mutableStateOf<String?>(null) }
    val la = nav?.lat; val lo = nav?.lon
    val cell = if (la != null && lo != null) "${(la * 50).toInt()}_${(lo * 50).toInt()}" else null
    val slow = (nav?.groundSpeedKt ?: 0.0) < 60.0
    LaunchedEffect(cell, slow) {
        if (la == null || lo == null || !slow) { if (!slow) here = null; return@LaunchedEffect }
        here = runCatching {
            AirportRepository.get(ctx).nearestAirports(la, lo, count = 1, radiusDeg = 0.1,
                types = setOf("large_airport", "medium_airport", "small_airport"))
                .firstOrNull { it.second < 3.0 }?.first?.icao
        }.getOrNull()
    }
    val shown = (listOfNotNull(here) + airports).distinct()
    // Auto pick until the user taps an airport: where we are; else, airborne, the nearer route airport
    // while within 40 NM of the departure, then the destination.
    val autoApt = here ?: run {
        val dep = nav?.directTo?.from?.takeIf { it.ident != "POS" }
        if (dep != null && la != null && lo != null && dep.ident in airports &&
            com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, dep.lat, dep.lon) < 40.0) dep.ident else airports.lastOrNull()
    }
    var userApt by remember(airports) { mutableStateOf<String?>(null) }
    val apt = userApt?.takeIf { it in shown } ?: autoApt
    var items by remember { mutableStateOf<List<ChartItem>>(emptyList()) }
    var aip by remember { mutableStateOf<AipRecord?>(null) }
    var ground by remember { mutableStateOf<GroundData?>(null) }
    var sel by remember { mutableStateOf<ChartItem?>(null) }
    var night by remember(AvThemeState.mode) { mutableStateOf(AvThemeState.mode != AvThemeMode.DAYLIGHT) }
    var loading by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    LaunchedEffect(apt) {
        val id = apt ?: run { items = emptyList(); sel = null; return@LaunchedEffect }
        loading = true
        val (rec, g, pdfs) = withContext(Dispatchers.IO) {
            Triple(AipStore.ensure(ctx, id), GroundStore.load(ctx, id), ChartStore.list(ctx, id))
        }
        aip = rec; ground = g; loading = false
        val ils = rec?.data?.ilsRunways.orEmpty()
        items = buildList {
            if (rec != null) add(ChartItem.Info)
            if (rec != null || g != null) add(ChartItem.Diagram)
            ils.forEach { add(ChartItem.Ils(it)) }
            pdfs.forEach { add(ChartItem.Pdf(it)) }
        }
        // On approach: the ILS whose final course best matches our track; otherwise the diagram.
        val trk = nav?.validTrackDeg
        val bestIls = if (autoChart == "ILS" && rec != null) ils.mapNotNull { rw ->
            rec.data.runway(rw)?.let { r -> rw to kotlin.math.abs(com.adityaapte.virtualcockpit.navmath.angleDiff(r.trueBearingDeg, trk ?: r.trueBearingDeg)) }
        }.filter { it.second < 45 }.minByOrNull { it.second }?.first else null
        sel = items.firstOrNull { it is ChartItem.Ils && it.runway == bestIls }
            ?: items.firstOrNull { it is ChartItem.Diagram } ?: items.firstOrNull()
    }

    Column(modifier.fillMaxSize().background(Av.bg)) {
        // Toolbar: airport, its charts, then view toggles. Wraps instead of scrolling, so no chip
        // is ever hidden on a narrow phone.
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth().background(Av.panel).padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            shown.forEach { a -> AvChip(a, selected = a == apt, color = Av.green) { userApt = a } }
            items.forEach { it0 ->
                AvChip(it0.label.take(24), selected = it0 == sel, color = if (it0 is ChartItem.Pdf) Av.text else Av.cyan) { sel = it0 }
            }
            if (sel is ChartItem.Pdf) AvChip(if (night) "NIGHT" else "DAY", selected = night) { night = !night }
            if (sel != null) AvChip("FULL ⤢") { full = true }
        }
        if (items.isEmpty()) {
            Text(
                when {
                    airports.isEmpty() -> "No flight set up yet. Set up a flight to see its charts here."
                    loading -> "Reading saved data for ${apt ?: ""}…"
                    else -> "Nothing saved for ${apt ?: "this airport"}. Download the flight pack in Plan while you have internet."
                },
                color = Av.dim, fontSize = AvType.lg, modifier = Modifier.padding(14.dp)
            )
            return@Column
        }
        val id = apt ?: return@Column
        val body: @Composable (Modifier) -> Unit = { m ->
            when (val s = sel) {
                is ChartItem.Info -> aip?.let { AirportInfoCard(it, m) }
                is ChartItem.Diagram -> AirportDiagram(id, aip?.data, ground, nav, m, amendment = aip?.amendment)
                is ChartItem.Ils -> aip?.let { ApproachChart(it.data, s.runway, nav, m, amendment = it.amendment) }
                is ChartItem.Pdf -> PdfView(s.file, night, m)
                null -> {}
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { if (!full) body(Modifier.fillMaxSize()) }
        // Fullscreen: the whole display for the chart (small panes such as tabletop).
        if (full) androidx.compose.ui.window.Dialog(
            onDismissRequest = { full = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            androidx.compose.runtime.DisposableEffect(Unit) { ScreenIdle.hold(true); onDispose { ScreenIdle.hold(false) } }
            // Edge-to-edge dialog: keep the controls clear of the status bar, cutout and nav bar.
            Column(Modifier.fillMaxSize().background(Av.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(
                    Modifier.fillMaxWidth().background(Av.panel).padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    AvButton("✕ CLOSE") { full = false }
                    Text("$id · ${sel?.label ?: ""}", color = Av.text, fontSize = AvType.xl, fontFamily = Av.mono, maxLines = 1)
                    Box(Modifier.weight(1f))
                    if (sel is ChartItem.Pdf) AvButton(if (night) "NIGHT" else "DAY", selected = night) { night = !night }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) { body(Modifier.fillMaxSize()) }
            }
        }
        if (sel is ChartItem.Pdf) Text(
            "Reference only · not for nav · check AIRAC",
            color = Av.amber, fontSize = AvType.sm, maxLines = 1, modifier = Modifier.background(AvViz.chartBannerBg).fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun PdfView(file: File, night: Boolean, modifier: Modifier) {
    var page by remember(file) { mutableIntStateOf(0) }
    var pages by remember(file) { mutableIntStateOf(1) }
    var bmp by remember(file) { mutableStateOf<Bitmap?>(null) }
    var err by remember(file) { mutableStateOf<String?>(null) }
    var scale by remember(file) { mutableStateOf(1f) }
    var offset by remember(file) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(file, page) {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { pr ->
                        pages = pr.pageCount
                        pr.openPage(page.coerceIn(0, pr.pageCount - 1)).use { p ->
                            // About 2,400 px on the long side: sharp when zoomed, safe on memory.
                            val k = 2400f / maxOf(p.width, p.height)
                            val b = Bitmap.createBitmap((p.width * k).toInt(), (p.height * k).toInt(), Bitmap.Config.ARGB_8888)
                            b.eraseColor(android.graphics.Color.WHITE)
                            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            b
                        }
                    }
                }
            }
        }
        r.onSuccess { bmp = it; err = null }.onFailure { err = it.message }
    }
    Column(modifier) {
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(if (night) AvViz.chartNightPaper else Color.White)
            .pointerInput(file, page) {
                // Pinch zooms around the fingers (Aditya, 10 Dec), like the map; drag pans.
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val newScale = (scale * zoom).coerceIn(1f, 8f)
                    val k = newScale / scale
                    // Keep the chart point under the fingers fixed: graphicsLayer scales about the centre.
                    offset = if (newScale <= 1.001f) Offset.Zero else (centroid - c) * (1f - k) + offset * k + pan
                    scale = newScale
                }
            }) {
            val b = bmp
            if (err != null) Text("Cannot open this PDF: $err", color = Av.red, modifier = Modifier.padding(12.dp))
            else if (b != null) Image(
                bitmap = b.asImageBitmap(), contentDescription = file.nameWithoutExtension,
                contentScale = ContentScale.Fit,
                colorFilter = if (night) androidx.compose.ui.graphics.ColorFilter.colorMatrix(
                    androidx.compose.ui.graphics.ColorMatrix(
                        floatArrayOf(
                            -1f, 0f, 0f, 0f, 255f,
                            0f, -1f, 0f, 0f, 255f,
                            0f, 0f, -1f, 0f, 255f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                ) else null,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
                }
            )
        }
        if (pages > 1) Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            AvButton("‹", enabled = page > 0) { page--; scale = 1f; offset = Offset.Zero }
            Text("${page + 1}/$pages", color = Av.text, fontSize = AvType.lg, fontFamily = Av.mono)
            AvButton("›", enabled = page < pages - 1) { page++; scale = 1f; offset = Offset.Zero }
            // Long AD 2 PDFs keep their charts near the end: the slider jumps there quickly.
            androidx.compose.material3.Slider(
                value = page.toFloat(), valueRange = 0f..(pages - 1).toFloat(), steps = 0,
                onValueChange = { page = it.toInt(); scale = 1f; offset = Offset.Zero },
                modifier = Modifier.weight(1f)
            )
        }
    }
}
