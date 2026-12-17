package com.adityaapte.virtualcockpit

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import com.adityaapte.virtualcockpit.navmath.Sky
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

/** One name on the 3D view, in pixels of the GL surface (top-left origin). */
class SpotLabel(val text: String, val x: Float, val y: Float, val kind: Int, val alpha: Float) {
    companion object { const val CITY = 0; const val BIG_CITY = 1; const val SKY = 2; const val SAT = 3 }
}

/** A star, planet, the Moon or a satellite to draw in the 3D sky (topocentric, true north). */
class SkyMark(val name: String, val altDeg: Double, val azDeg: Double, val mag: Double, val kind: Int,
              val r: Float, val g: Float, val b: Float) {
    companion object {
        const val STAR = 0; const val PLANET = 1; const val MOON = 2; const val SAT = 3

        fun of(b: Sky.Body): SkyMark {
            val k = when (b.kind) { Sky.Kind.STAR -> STAR; Sky.Kind.PLANET -> PLANET; Sky.Kind.MOON -> MOON }
            val c = when {
                b.kind == Sky.Kind.MOON -> floatArrayOf(1f, 0.98f, 0.9f)
                b.name == "Mars" -> floatArrayOf(1f, 0.62f, 0.45f)
                b.name == "Saturn" -> floatArrayOf(1f, 0.92f, 0.72f)
                b.kind == Sky.Kind.PLANET -> floatArrayOf(1f, 0.97f, 0.88f)
                else -> floatArrayOf(0.86f, 0.91f, 1f)
            }
            return SkyMark(b.name, b.altDeg, b.azDeg, b.mag, k, c[0], c[1], c[2])
        }

        fun ofSat(s: SkyStore.SatNow): SkyMark = SkyMark(SpotLabels.satName(s.name), s.altDeg, s.azDeg, 2.0, SAT, 1f, 1f, 1f)
    }
}

object SpotLabels {
    private const val EARTH_R = 6_371_000.0

    /** "ISS (ZARYA)" → "ISS", "CSS (TIANHE)" → "Tiangong", "STARLINK-31234" → "Starlink". */
    fun satName(n: String): String = when {
        n.contains("ZARYA", true) || n.startsWith("ISS", true) -> "ISS"
        n.contains("TIANHE", true) || n.startsWith("CSS", true) -> "Tiangong"
        n.startsWith("STARLINK", true) -> "Starlink"
        else -> n.substringBefore(" (").lowercase().replaceFirstChar { it.uppercase() }
    }

    /**
     * Cities worth naming from [hM] metres up: out to the horizon (40 to 350 km), smaller towns only when low.
     * At most 40, biggest first; the renderer keeps the ones that fit on screen.
     */
    fun cityCandidates(all: List<CityIndex.City>, lat: Double, lon: Double, hM: Double): List<CityIndex.City> {
        val h = hM.coerceAtLeast(300.0)
        val radiusKm = (sqrt(2 * EARTH_R * h) / 1000 * 1.1).coerceIn(40.0, 350.0)
        val minPop = when { h < 2_000 -> 15_000; h < 6_000 -> 50_000; else -> 100_000 }
        val dLat = radiusKm / 111.0
        val dLon = radiusKm / (111.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.05))
        return all.asSequence()
            .filter { it.population >= minPop && abs(it.lat - lat) < dLat && abs(wrap(it.lon - lon)) < dLon }
            .filter { distKm(lat, lon, it.lat, it.lon) < radiusKm }
            .sortedByDescending { it.population }
            .take(40).toList()
    }

    private fun wrap(d: Double): Double { var x = d; while (x > 180) x -= 360; while (x < -180) x += 360; return x }

    private fun distKm(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val x = Math.toRadians(wrap(lo2 - lo1)) * cos(Math.toRadians((la1 + la2) / 2))
        val y = Math.toRadians(la2 - la1)
        return sqrt(x * x + y * y) * EARTH_R / 1000
    }

    /** Text size the renderer assumes when it keeps labels apart (set from the screen density). */
    fun boxW(text: String, px: Float) = text.length * px * 0.56f + px * 0.8f
    fun boxH(px: Float) = px * 1.35f

    private val cityPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL); color = android.graphics.Color.WHITE
        setShadowLayer(4f, 0f, 1f, android.graphics.Color.BLACK); textAlign = Paint.Align.CENTER
    }
    private val bigPaint = Paint(cityPaint).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val skyPaint = Paint(cityPaint).apply { color = 0xFFB8D4FF.toInt(); textAlign = Paint.Align.LEFT }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK) }

    /** Draws the renderer's labels over the GL view (a city dot with its name above; sky names to the right). */
    fun DrawScope.drawSpotLabels(labels: List<SpotLabel>, textPx: Float) {
        if (labels.isEmpty()) return
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            for (l in labels) {
                val a = (l.alpha.coerceIn(0f, 1f) * 255).toInt()
                when (l.kind) {
                    SpotLabel.SKY, SpotLabel.SAT -> {
                        skyPaint.textSize = textPx * 0.9f; skyPaint.alpha = a
                        nc.drawText(l.text, l.x + textPx * 0.6f, l.y + textPx * 0.3f, skyPaint)
                    }
                    else -> {
                        val p = if (l.kind == SpotLabel.BIG_CITY) bigPaint else cityPaint
                        p.textSize = if (l.kind == SpotLabel.BIG_CITY) textPx * 1.1f else textPx
                        p.alpha = a; dotPaint.alpha = a
                        nc.drawCircle(l.x, l.y, max(2f, textPx * 0.13f), dotPaint)
                        nc.drawText(l.text, l.x, l.y - textPx * 0.45f, p)
                    }
                }
            }
        }
    }
}
