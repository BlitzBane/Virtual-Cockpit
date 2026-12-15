package com.adityaapte.virtualcockpit.ui.reimagined.lens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.*
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.ui.reimagined.theme.*
import kotlin.math.roundToInt

/** Pure brief maths (JVM-tested). */
object BriefMath {
    /** Route length along from -> via -> to, NM. */
    fun routeNm(points: List<Waypoint>): Double =
        (0 until (points.size - 1).coerceAtLeast(0)).sumOf { distanceNm(points[it].lat, points[it].lon, points[it + 1].lat, points[it + 1].lon) }

    /** Estimated time en route at the planning speed, "2h 05m". */
    fun ete(nm: Double, tasKt: Int = PLAN_TAS_KT): String {
        val min = (nm / tasKt * 60).roundToInt()
        return "%dh %02dm".format(min / 60, min % 60)
    }

    /** Initial great-circle course, degrees true 0..359. */
    fun courseDeg(a: Waypoint, b: Waypoint): Int {
        val p1 = Math.toRadians(a.lat); val p2 = Math.toRadians(b.lat); val dl = Math.toRadians(b.lon - a.lon)
        val y = Math.sin(dl) * Math.cos(p2)
        val x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)
        return ((Math.toDegrees(Math.atan2(y, x)) + 360) % 360).roundToInt() % 360
    }
}

/**
 * BRIEF lens (SPEC §5.4, mockup 03): editorial mission hero (route, stats, swap, search), tactile
 * pre-flight checklist cards and the LAUNCH FLIGHT DECK CTA. The saved-flights carousel, boarding
 * pass scan, Flight Pack, procedures, airways/direct/as-flown and weather stay the legacy PlanScreen
 * logic, hosted untitled below (unfolded: right column). Callbacks are the same as AppRoot's.
 */
@Composable
fun BriefLens(
    nav: NavData,
    onActivate: () -> Unit,
    onLaunch: () -> Unit,
    onClear: () -> Unit,
    onSetFrom: (Waypoint) -> Unit,
    onSetTo: (Waypoint) -> Unit,
    onSetVia: (List<Waypoint>) -> Unit,
    onOpenMap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val hero: @Composable () -> Unit = {
            MissionHero(nav, onSetFrom, onSetTo, onSetVia, onClear, onOpenMap)
            Checklist(nav)
            LaunchCta(enabled = nav.directTo.to != null) { onActivate(); onLaunch() }
        }
        val plan: @Composable (Modifier) -> Unit = { m ->
            PlanScreen(
                nav = nav, onOpenMap = onOpenMap, onActivate = { onActivate(); onLaunch() }, onClear = onClear,
                onSetFrom = onSetFrom, onSetTo = onSetTo, onSetVia = onSetVia,
                modifier = m, showTitle = false, showPreflight = false,
            )
        }
        if (wide) Row(Modifier.fillMaxSize().padding(horizontal = GlassTouch.edgeInset), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) { hero() }
            // Hinge clearance between the two columns is the 16 dp gap.
            Box(Modifier.weight(1f).fillMaxHeight()) { plan(Modifier.fillMaxSize()) }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(GlassTouch.edgeInset),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            hero()
            // PlanScreen scrolls itself; give it a bounded height inside this scroll.
            Box(Modifier.fillMaxWidth().heightIn(min = 480.dp).height(720.dp)) { plan(Modifier.fillMaxSize()) }
        }
    }
}

@Composable
private fun MissionHero(
    nav: NavData, onSetFrom: (Waypoint) -> Unit, onSetTo: (Waypoint) -> Unit, onSetVia: (List<Waypoint>) -> Unit,
    onClear: () -> Unit, onOpenMap: () -> Unit,
) {
    val t = G.t
    val ctx = LocalContext.current
    val dt = nav.directTo
    var editing by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().glass(GlassShapes.card, GlassElevation.E3).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val eyebrow = listOfNotNull("MISSION BRIEF", if (dt.isActive) "GPS NAV ACTIVE" else null).joinToString(" · ")
        Text(eyebrow, style = GlassType.label, color = t.guidance)
        val from = dt.from; val to = dt.to
        Text(
            if (from != null && to != null) "${from.name.substringBefore(" ")} → ${to.name.substringBefore(" ")}" else "Where are we flying?",
            style = GlassType.headline, color = t.ink, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CodeChip(from?.ident ?: "FROM", "Origin") { editing = if (editing == "from") null else "from" }
            Box(Modifier.size(GlassTouch.min).clickable(enabled = from != null && to != null) {
                // Swap: same callbacks as two manual picks (drops GPS NAV, clears airways like the legacy flow).
                val f = from!!; val tt = to!!; onSetFrom(tt); onSetTo(f)
            }.semantics { contentDescription = "Swap origin and destination" }, contentAlignment = Alignment.Center) {
                Text("⇄", style = GlassType.title, color = t.guidance)
            }
            CodeChip(to?.ident ?: "TO", "Destination") { editing = if (editing == "to") null else "to" }
        }
        when (editing) {
            "from" -> AirportSearchField("FROM", from) { onSetFrom(it); editing = null }
            "to" -> AirportSearchField("TO", to) { onSetTo(it); editing = null }
        }
        if (from != null && to != null) {
            val pts = listOf(from) + dt.via + to
            val nm = BriefMath.routeNm(pts)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("${"%,d".format(nm.roundToInt())}", "NM", Modifier.weight(1f))
                Stat(BriefMath.ete(nm), "EST ETE", Modifier.weight(1f))
                Stat("%03d°".format(BriefMath.courseDeg(from, to)), "CRS", Modifier.weight(1f))
            }
            val wx = remember(to.ident) { WeatherStore.airport(ctx, to.ident) }
            val acType by com.adityaapte.virtualcockpit.AircraftType.code.collectAsState()
            val cls = SpotView.shapeFor(acType ?: com.adityaapte.virtualcockpit.AircraftType.get(ctx))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("QNH ${nav.qnhHpa.roundToInt()}")
                Pill(if (wx?.metar != null) "METAR ${to.ident} ✓" else "METAR —", if (wx?.metar != null) t.valid else t.inkDim)
                Pill(if (dt.via.isEmpty()) "DIRECT" else "${dt.via.size} FIXES")
                if (dt.sid.isNotEmpty()) Pill("SID ${dt.sid.size}")
                if (dt.star.isNotEmpty()) Pill("STAR ${dt.star.size}")
                Pill(cls.label)
            }
            wx?.metar?.let { Text(it, style = GlassType.microNumeral, color = t.inkDim, maxLines = 3) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("Preview on map", onOpenMap)
            if (dt.from != null || dt.to != null) Action("Clear", onClear)
        }
    }
}

@Composable
private fun Checklist(nav: NavData) {
    val t = G.t
    val ctx = LocalContext.current
    val plans by FlightPlanStore.plans(ctx).collectAsState()
    val packs by FlightPackDownloader.state.collectAsState()
    val dt = nav.directTo
    val plan = plans.orEmpty().firstOrNull { it.to.ident == dt.to?.ident && (it.from.ident == dt.from?.ident || dt.from?.ident == "POS") }
    val pack = remember(plan, packs) { plan?.let { FlightPackDownloader.status(ctx, it) } }
    val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
    val items = preflightItems(ctx, nav, plan, pack, pm.isIgnoringBatteryOptimizations(ctx.packageName))
    val ready = items.count { it.first }
    Column(Modifier.fillMaxWidth().glass(GlassShapes.card, GlassElevation.E2).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("PRE-FLIGHT", style = GlassType.label, color = t.inkDim, modifier = Modifier.weight(1f))
            Text("$ready/${items.size} READY", style = GlassType.capsule, color = if (ready == items.size) t.valid else t.caution)
        }
        items.forEach { (ok, label) ->
            val c = if (ok) t.valid else t.caution
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).glass(GlassShapes.chip, GlassElevation.E0)
                    .semantics { stateDescription = if (ok) "done" else "to do" }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(Modifier.size(24.dp).background(if (ok) c else c.copy(alpha = 0.15f), CircleShape), contentAlignment = Alignment.Center) {
                    Text(if (ok) "✓" else "!", style = GlassType.capsule, color = if (ok) t.canvasTop else c)
                }
                Text(label, style = GlassType.body, color = if (ok) t.ink else t.caution)
            }
        }
        Text("Then: airplane mode on, location left on.", style = GlassType.body, color = t.inkDim)
    }
}

@Composable
private fun LaunchCta(enabled: Boolean, onClick: () -> Unit) {
    val t = G.t
    Box(
        Modifier.fillMaxWidth().height(60.dp)
            .shadow(if (enabled) 24.dp else 0.dp, GlassShapes.pill, ambientColor = t.guidanceGlow, spotColor = t.guidanceGlow)
            .background(if (enabled) t.guidance else t.inkFaint, GlassShapes.pill)
            .clickable(enabled = enabled, onClick = onClick).semantics { contentDescription = "Launch flight deck: activate GPS NAV and fly" },
        contentAlignment = Alignment.Center
    ) { Text("LAUNCH FLIGHT DECK", style = GlassType.title, color = if (t.isLight) Color.White else Color(0xFF04121F)) }
}

@Composable private fun CodeChip(code: String, what: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).glass(GlassShapes.chip, GlassElevation.E1).clickable(onClick = onClick)
        .semantics { contentDescription = "$what $code, tap to search" }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(code, style = GlassType.bigNumeral, color = G.t.ink)
    }
}
@Composable private fun Stat(v: String, l: String, m: Modifier) {
    Column(m) { Text(v, style = GlassType.numeral, color = G.t.ink, maxLines = 1); Text(l, style = GlassType.capsule, color = G.t.inkDim) }
}
@Composable private fun Pill(text: String, color: Color = G.t.ink) {
    Box(Modifier.heightIn(min = 32.dp).glass(GlassShapes.pill, GlassElevation.E0).padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(text, style = GlassType.capsule, color = color)
    }
}
@Composable private fun Action(text: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).glass(GlassShapes.pill, GlassElevation.E1).clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center) { Text(text, style = GlassType.capsule, color = G.t.guidance) }
}
