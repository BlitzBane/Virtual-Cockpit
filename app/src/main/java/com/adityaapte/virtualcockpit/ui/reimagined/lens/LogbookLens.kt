package com.adityaapte.virtualcockpit.ui.reimagined.lens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.ReliveScreen
import com.adityaapte.virtualcockpit.ReliveStory
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.ui.reimagined.theme.*

/** Month header for the story feed: "2026-12-11T..." -> "DECEMBER 2026" (pure, tested). */
fun monthHeader(startedUtc: String): String = runCatching {
    val y = startedUtc.substring(0, 4); val m = startedUtc.substring(5, 7).toInt()
    java.time.Month.of(m).name + " " + y
}.getOrDefault("EARLIER")

/**
 * LOGBOOK lens (SPEC §5.5, mockup 04): story-style feed and story detail hero. Replay (styled MapLibre
 * with offline VECTOR fallback + toggle), FOLLOW/FIT, ALT/GS profile scrubbing, traffic, GPX/KML and
 * the 1080×1350 share card are ReliveScreen's own, so nothing is lost.
 */
@Composable
fun LogbookLens(flight: FlightDataSource, modifier: Modifier = Modifier) {
    ReliveScreen(flight = flight, modifier = modifier, story = GlassStory)
}

private object GlassStory : ReliveStory {
    @Composable
    override fun Feed(entries: List<ReliveStory.Entry>?, onOpen: (String) -> Unit, modifier: Modifier) {
        val t = G.t
        BoxWithConstraints(modifier.fillMaxSize()) {
            val cols = if (maxWidth >= 600.dp) 2 else 1
            val header: @Composable () -> Unit = {
                Column(Modifier.padding(vertical = 12.dp)) {
                    Text("LOGBOOK", style = GlassType.label, color = t.guidance)
                    Text("Your flights, as stories", style = GlassType.headline, color = t.ink)
                    entries?.let { Text("${it.size} flights", style = GlassType.body, color = t.inkDim) }
                }
            }
            when {
                entries == null -> Column(Modifier.padding(GlassTouch.edgeInset)) { header(); Text("Reading recordings…", style = GlassType.body, color = t.inkDim) }
                entries.isEmpty() -> Column(Modifier.padding(GlassTouch.edgeInset)) {
                    header()
                    Column(Modifier.fillMaxWidth().glass(GlassShapes.card, GlassElevation.E2).padding(20.dp)) {
                        Text("No recordings yet", style = GlassType.title, color = t.ink)
                        Text("Turn on REC (or AUTO record in Settings › Flight recorder) and your flights appear here, ready to replay and share.",
                            style = GlassType.body, color = t.inkDim)
                    }
                }
                cols == 1 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(GlassTouch.edgeInset, 8.dp, GlassTouch.edgeInset, 110.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { header() }
                    var last: String? = null
                    entries.forEach { e ->
                        val mh = monthHeader(e.startedUtc)
                        if (mh != last) { last = mh; item(key = "h$mh") { Text(mh, style = GlassType.capsule, color = t.inkDim) } }
                        item(key = e.id) { StoryCard(e) { onOpen(e.id) } }
                    }
                }
                else -> LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(GlassTouch.edgeInset, 8.dp, GlassTouch.edgeInset, 110.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(2) }) { header() }
                    gridItems(entries, key = { it.id }) { e -> StoryCard(e) { onOpen(e.id) } }
                }
            }
        }
    }

    @Composable
    override fun DetailHero(from: String?, to: String?, title: String, date: String, stats: List<Pair<String, String>>, onBack: () -> Unit) {
        val t = G.t
        Column(Modifier.fillMaxWidth().glass(GlassShapes.card, GlassElevation.E3).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.heightIn(min = 48.dp).clickable(onClick = onBack).semantics { contentDescription = "Back to logbook" }
                    .padding(end = 12.dp), contentAlignment = Alignment.Center) { Text("‹ LOGBOOK", style = GlassType.capsule, color = t.guidance) }
                Text(date.uppercase(), style = GlassType.capsule, color = t.inkDim)
            }
            Text(if (from != null && to != null) "$from → $to" else title, style = GlassType.headline, color = t.ink)
            TrackRibbon()
            LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxWidth().height(150.dp), userScrollEnabled = false,
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                gridItems(stats) { (k, v) ->
                    Column(Modifier.glass(GlassShapes.chip, GlassElevation.E0).padding(12.dp)) {
                        Text(v, style = GlassType.bigNumeral.copy(fontSize = GlassType.numeral.fontSize * 1.3f), color = t.ink, maxLines = 1)
                        Text(k, style = GlassType.capsule, color = t.inkDim)
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryCard(e: ReliveStory.Entry, onOpen: () -> Unit) {
    val t = G.t
    Column(
        Modifier.fillMaxWidth().glass(GlassShapes.card, GlassElevation.E2).clickable(onClick = onOpen)
            .semantics { contentDescription = "Flight ${e.from ?: ""} to ${e.to ?: ""}, ${e.date}" }.padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.date.uppercase(), style = GlassType.capsule, color = t.inkDim, modifier = Modifier.weight(1f))
            if (e.live) Text("● REC", style = GlassType.capsule, color = t.alert)
        }
        Text(if (e.from != null && e.to != null) "${e.from} → ${e.to}" else "Recorded flight", style = GlassType.headline, color = t.ink)
        TrackRibbon()
        if (e.summary.isNotEmpty()) Text(e.summary, style = GlassType.numeral.copy(fontSize = GlassType.body.fontSize), color = t.ink)
        Text(e.duration?.let { "BLOCK $it" } ?: "In progress / not closed", style = GlassType.capsule, color = t.inkDim)
    }
}

/** The theme's track gradient as a signature ribbon (emerald → cerulean → violet in Stratosphere). */
@Composable
private fun TrackRibbon() {
    Box(Modifier.fillMaxWidth().height(4.dp).background(Brush.horizontalGradient(G.t.track), GlassShapes.pill))
}
