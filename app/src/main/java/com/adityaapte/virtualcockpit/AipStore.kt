package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.Ad2Data
import com.adityaapte.virtualcockpit.navmath.Ad2Frequency
import com.adityaapte.virtualcockpit.navmath.Ad2Navaid
import com.adityaapte.virtualcockpit.navmath.Ad2Parser
import com.adityaapte.virtualcockpit.navmath.Ad2Runway
import com.adityaapte.virtualcockpit.navmath.GeoPoint
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Facts parsed from an airport's official AD 2 PDF (saved by [ChartStore]), kept as
 * files/aip/<ICAO>.json. Parsing happens on the phone; only the parsed values are stored.
 */
class AipRecord(val data: Ad2Data, val source: String, val amendment: String?, val parsedAt: Long, val format: Int = 0)

object AipStore {
    private const val FORMAT = 2
    private val cache = ConcurrentHashMap<String, AipRecord>()

    private fun file(ctx: Context, icao: String) = File(File(ctx.filesDir, "aip").apply { mkdirs() }, "${icao.uppercase()}.json")

    /** The saved official AD 2 PDF of an airport, if any. */
    fun ad2Pdf(ctx: Context, icao: String): File? =
        ChartStore.list(ctx, icao).firstOrNull { it.name.replace(" ", "").contains("AD2.1${icao.uppercase()}", true) }

    fun has(ctx: Context, icao: String) = file(ctx, icao).isFile

    fun load(ctx: Context, icao: String): AipRecord? {
        val id = icao.uppercase()
        val f = file(ctx, id)
        if (!f.isFile) return null
        cache[id]?.let { if (it.parsedAt == f.lastModified()) return it }
        return runCatching { fromJson(JSONObject(f.readText()), f.lastModified()) }.getOrNull()?.also { cache[id] = it }
    }

    /** Parses the saved AD 2 PDF when there is no parsed copy yet, or the PDF is newer. Call off the main thread. */
    fun ensure(ctx: Context, icao: String): AipRecord? {
        val pdf = ad2Pdf(ctx, icao) ?: return load(ctx, icao)
        val f = file(ctx, icao)
        if (f.isFile && f.lastModified() >= pdf.lastModified()) load(ctx, icao)?.let { if (it.data.runways.isNotEmpty() && it.format >= FORMAT) return it }
        return runCatching { parsePdf(ctx, icao, pdf) }.getOrNull() ?: load(ctx, icao)
    }

    fun parsePdf(ctx: Context, icao: String, pdf: File): AipRecord {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val text = PDDocument.load(pdf).use { doc -> PDFTextStripper().getText(doc) }
        val data = Ad2Parser.parse(icao, text)
        if (data.runways.isEmpty()) error("no runway data found in ${pdf.name}")
        val amdt = ChartStore.aaiAmendmentOf(ctx, icao)
        val f = file(ctx, icao)
        f.writeTextAtomic(toJson(data, pdf.name, amdt).toString())
        return AipRecord(data, pdf.name, amdt, f.lastModified(), FORMAT).also { cache[icao.uppercase()] = it }
    }

    // ---- JSON ----

    private fun JSONObject.putOpt2(k: String, v: Any?) = apply { if (v != null) put(k, v) }
    private fun pt(p: GeoPoint?) = p?.let { JSONArray().put(it.lat).put(it.lon) }
    private fun JSONObject.pt(k: String) = optJSONArray(k)?.let { GeoPoint(it.getDouble(0), it.getDouble(1)) }
    private fun JSONObject.d(k: String) = if (has(k) && !isNull(k)) getDouble(k) else null
    private fun JSONObject.i(k: String) = if (has(k) && !isNull(k)) getInt(k) else null
    private fun JSONObject.s(k: String) = if (has(k) && !isNull(k)) getString(k) else null

    private fun toJson(d: Ad2Data, source: String, amdt: String?) = JSONObject().apply {
        put("format", FORMAT); put("icao", d.icao); put("source", source); putOpt2("amendment", amdt)
        putOpt2("arp", pt(d.arp)); putOpt2("elev", d.elevationFt)
        putOpt2("var", d.magVarDeg); putOpt2("varYear", d.magVarYear); putOpt2("varAnnual", d.magVarAnnualDeg)
        put("runways", JSONArray().apply {
            d.runways.forEach { r ->
                put(JSONObject().put("des", r.designator).put("brg", r.trueBearingDeg).putOpt2("len", r.lengthM).putOpt2("wid", r.widthM)
                    .putOpt2("surface", r.surface).putOpt2("thr", pt(r.threshold)).putOpt2("end", pt(r.end))
                    .putOpt2("thrElev", r.thrElevFt).putOpt2("tdzElev", r.tdzElevFt)
                    .putOpt2("tora", r.tora).putOpt2("toda", r.toda).putOpt2("asda", r.asda).putOpt2("lda", r.lda).putOpt2("displaced", r.displacedM))
            }
        })
        put("freqs", JSONArray().apply { d.frequencies.forEach { put(JSONObject().put("svc", it.service).put("call", it.callsign).put("mhz", it.mhz)) } })
        put("aids", JSONArray().apply {
            d.navaids.forEach { a ->
                put(JSONObject().put("type", a.type).putOpt2("rwy", a.runway).putOpt2("ident", a.ident).putOpt2("freq", a.freq)
                    .putOpt2("unit", a.freqUnit).putOpt2("ch", a.channel).putOpt2("cat", a.category).putOpt2("pos", pt(a.position))
                    .putOpt2("elev", a.elevationFt).putOpt2("gs", a.glideAngleDeg).put("remarks", JSONArray(a.remarks)))
            }
        })
        put("warnings", JSONArray(d.warnings))
    }

    private fun fromJson(o: JSONObject, mtime: Long): AipRecord {
        val rw = o.getJSONArray("runways")
        val fq = o.getJSONArray("freqs")
        val ai = o.getJSONArray("aids")
        val wn = o.optJSONArray("warnings") ?: JSONArray()
        val data = Ad2Data(
            o.getString("icao"), o.pt("arp"), o.d("elev"), o.d("var"), o.i("varYear"), o.d("varAnnual"),
            (0 until rw.length()).map { rw.getJSONObject(it) }.map { r ->
                Ad2Runway(r.getString("des"), r.getDouble("brg"), r.i("len"), r.i("wid"), r.s("surface"), r.pt("thr"), r.pt("end"),
                    r.d("thrElev"), r.d("tdzElev"), r.i("tora"), r.i("toda"), r.i("asda"), r.i("lda"), r.i("displaced"))
            },
            (0 until fq.length()).map { fq.getJSONObject(it) }.map { Ad2Frequency(it.getString("svc"), it.getString("call"), it.getDouble("mhz")) },
            (0 until ai.length()).map { ai.getJSONObject(it) }.map { a ->
                val rm = a.optJSONArray("remarks")
                Ad2Navaid(a.getString("type"), a.s("rwy"), a.s("ident"), a.d("freq"), a.s("unit"), a.s("ch"), a.s("cat"), a.pt("pos"), a.d("elev"), a.d("gs"),
                    rm?.let { r -> (0 until r.length()).map { r.getString(it) } } ?: emptyList())
            },
            (0 until wn.length()).map { wn.getString(it) },
        )
        return AipRecord(data, o.optString("source"), o.s("amendment"), mtime, o.optInt("format", 1))
    }
}
