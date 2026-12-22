package com.adityaapte.virtualcockpit.flightdata

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Crash-safe flight data recorder.
 *
 * A session is a folder under Android/data/<package>/files/flights/<UTC start>/ containing:
 *  - seg_NNN.csv.gz : gzip CSV segments, a new one every [segmentMs]. The writer sync-flushes
 *    every second, so even if the app is killed the current segment is readable up to the
 *    last second; closed segments are complete gzip files.
 *  - manifest.json  : session metadata, rewritten at start, at every segment change and at stop.
 *
 * Each CSV line starts with a record type and a time in ms on the elapsedRealtime clock (the
 * same clock as GNSS fixes and sensor events). Types and their columns are in [FORMAT].
 * Writing happens on a background thread; producers only enqueue strings.
 */
class FlightRecorder(context: Context, private val appVersion: String) {

    private val app = context.applicationContext
    val rootDir: File = File(app.getExternalFilesDir(null) ?: app.filesDir, "flights").apply { mkdirs() }

    private val queue = LinkedBlockingQueue<String>(QUEUE_CAPACITY)
    private val dropped = AtomicLong(0)

    @Volatile var isRecording: Boolean = false
        private set
    /** Called on the writer thread when a write failed (storage full or gone) and the recording has ended. */
    @Volatile var onWriteError: ((Throwable) -> Unit)? = null
    @Volatile private var sessionDir: File? = null
    private var writerThread: Thread? = null

    // Written only on the writer thread
    private var manifest = JSONObject()
    private var segIndex = 0
    private var segLines = 0L
    private var segStream: GZIPOutputStream? = null
    private var segWriter: BufferedWriter? = null
    private var segFile: File? = null

    val currentSession: File? get() = sessionDir

    fun start(reason: String, extra: Map<String, String> = emptyMap()): File? {
        if (isRecording) return sessionDir
        val id = utcStamp(System.currentTimeMillis())
        val dir = File(rootDir, id).apply { mkdirs() }
        sessionDir = dir
        dropped.set(0)
        queue.clear()
        segIndex = 0 // numbering restarts in every session folder

        manifest = JSONObject().apply {
            put("format", FORMAT_VERSION)
            put("session", id)
            put("startedUtc", isoUtc(System.currentTimeMillis()))
            put("startedElapsedMs", SystemClock.elapsedRealtime())
            put("reason", reason)
            put("app", appVersion)
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("android", Build.VERSION.SDK_INT)
            put("batteryStartPct", batteryPct())
            put("segments", JSONArray())
            put("cleanStop", false)
            val ex = JSONObject(); extra.forEach { (k, v) -> ex.put(k, v) }; put("extra", ex)
            put("columns", FORMAT)
        }
        isRecording = true
        writerThread = Thread({ writerLoop(dir) }, "FlightRecorder").apply { isDaemon = false; start() }
        log("EVT,${nowMs()},start,$reason")
        return dir
    }

    fun stop(reason: String = "user") {
        if (!isRecording) return
        log("EVT,${nowMs()},stop,$reason")
        isRecording = false // writer drains the queue, closes the segment and finalises the manifest
        writerThread?.join(3000)
        writerThread = null
        sessionDir = null
    }

    /** Enqueue a CSV line (no newline). Never blocks: if the writer falls behind, the line is counted as dropped. */
    fun log(line: String) {
        if (!isRecording) return
        if (!queue.offer(line)) dropped.incrementAndGet()
    }

    // ------------------------------------------------------------------------------------------

    private fun writerLoop(dir: File) {
        try {
            writeManifest(dir)
            openSegment(dir)
            var lastFlush = SystemClock.elapsedRealtime()
            var segStart = lastFlush
            var lastBattery = 0L
            while (isRecording || queue.isNotEmpty()) {
                val line = queue.poll(250, TimeUnit.MILLISECONDS)
                if (line != null) {
                    segWriter!!.write(line); segWriter!!.write('\n'.code)
                    segLines++
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastBattery > 60_000L) {
                    lastBattery = now
                    val w = segWriter!!
                    w.write("BAT,$now,${batteryPct()},${dropped.get()}\n"); segLines++
                }
                if (now - lastFlush >= 1000L) {
                    lastFlush = now
                    segWriter!!.flush() // GZIP sync flush: data so far is recoverable
                }
                if (now - segStart >= SEGMENT_MS && isRecording) {
                    closeSegment()
                    writeManifest(dir)
                    openSegment(dir)
                    segStart = now
                }
            }
            closeSegment()
            manifest.put("cleanStop", true)
            manifest.put("endedUtc", isoUtc(System.currentTimeMillis()))
            manifest.put("batteryEndPct", batteryPct())
            writeManifest(dir)
        } catch (t: Throwable) {
            runCatching { closeSegment() }
            runCatching {
                manifest.put("writerError", t.toString())
                writeManifest(dir)
            }
            // Never keep showing REC when nothing is written. Skipped if this session was already stopped.
            if (sessionDir == dir) { isRecording = false; sessionDir = null }
            onWriteError?.invoke(t)
        }
    }

    private fun openSegment(dir: File) {
        segIndex++
        segLines = 0
        val f = File(dir, "seg_%03d.csv.gz".format(Locale.US, segIndex))
        segFile = f
        val gz = GZIPOutputStream(FileOutputStream(f), 64 * 1024, /* syncFlush = */ true)
        segStream = gz
        segWriter = BufferedWriter(OutputStreamWriter(gz, Charsets.UTF_8), 64 * 1024)
        manifest.getJSONArray("segments").put(JSONObject().apply {
            put("file", f.name); put("lines", 0); put("closed", false)
        })
    }

    private fun closeSegment() {
        val w = segWriter ?: return
        w.flush()
        segStream?.finish()
        w.close()
        segWriter = null; segStream = null
        val segs = manifest.getJSONArray("segments")
        val last = segs.getJSONObject(segs.length() - 1)
        last.put("lines", segLines)
        last.put("bytes", segFile?.length() ?: 0)
        last.put("closed", true)
        manifest.put("dropped", dropped.get())
        manifest.put("batteryNowPct", batteryPct())
        manifest.put("updatedUtc", isoUtc(System.currentTimeMillis()))
    }

    private fun writeManifest(dir: File) {
        val tmp = File(dir, "manifest.json.tmp")
        tmp.writeText(manifest.toString(2))
        tmp.renameTo(File(dir, "manifest.json"))
    }

    private fun batteryPct(): Int =
        runCatching {
            (app.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }.getOrDefault(-1)

    // ------------------------------------------------------------------------------------------
    // Sessions, integrity and export (call off the main thread)

    data class SessionInfo(
        val dir: File,
        val id: String,
        val startedUtc: String,
        val durationS: Long?,
        val bytes: Long,
        val segments: Int,
        val cleanStop: Boolean,
        val batteryStartPct: Int?,
        val batteryEndPct: Int?
    ) {
        val mbPerHour: Double? get() = durationS?.takeIf { it > 60 }?.let { bytes / 1e6 / (it / 3600.0) }
        val batteryPctPerHour: Double?
            get() {
                val a = batteryStartPct ?: return null
                val b = batteryEndPct ?: return null
                val d = durationS?.takeIf { it > 300 } ?: return null
                return (a - b) / (d / 3600.0)
            }
    }

    data class Integrity(val ok: Boolean, val lines: Long, val summary: String)

    /**
     * Removes finished AUTO recordings shorter than 3 minutes (GPS jitter on a desk, DEMO hand-over):
     * they never were flights. User-started recordings are always kept.
     */
    fun deleteJunkAuto(): Int {
        var n = 0
        rootDir.listFiles()?.filter { it.isDirectory && it != sessionDir }?.forEach { dir ->
            val m = runCatching { JSONObject(File(dir, "manifest.json").readText()) }.getOrNull() ?: return@forEach
            if (m.optString("reason") != "auto") return@forEach
            val d = readInfo(dir).durationS ?: return@forEach
            if (d < 180 && dir.deleteRecursively()) n++
        }
        return n
    }

    fun sessions(): List<SessionInfo> =
        (rootDir.listFiles()?.filter { it.isDirectory } ?: emptyList())
            .sortedByDescending { it.name }
            .map { readInfo(it) }

    private fun readInfo(dir: File): SessionInfo {
        val m = runCatching { JSONObject(File(dir, "manifest.json").readText()) }.getOrNull()
        val segFiles = dir.listFiles { f -> f.name.endsWith(".csv.gz") } ?: emptyArray()
        val bytes = segFiles.sumOf { it.length() }
        val startedMs = segFiles.minOfOrNull { it.lastModified() }
        val endMs = segFiles.maxOfOrNull { it.lastModified() }
        val dur = m?.optString("endedUtc")?.takeIf { it.isNotEmpty() }?.let { end ->
            parseIso(end)?.let { e -> parseIso(m.optString("startedUtc"))?.let { s -> (e - s) / 1000 } }
        } ?: if (startedMs != null && endMs != null && m != null) {
            parseIso(m.optString("startedUtc"))?.let { s -> (endMs - s) / 1000 }
        } else null
        return SessionInfo(
            dir = dir,
            id = dir.name,
            startedUtc = m?.optString("startedUtc") ?: dir.name,
            durationS = dur,
            bytes = bytes,
            segments = segFiles.size,
            cleanStop = m?.optBoolean("cleanStop") ?: false,
            batteryStartPct = m?.optInt("batteryStartPct", -1)?.takeIf { it >= 0 },
            batteryEndPct = (m?.optInt("batteryEndPct", -1)?.takeIf { it >= 0 }
                ?: m?.optInt("batteryNowPct", -1)?.takeIf { it >= 0 })
        )
    }

    /** Decompress every segment and count lines; a truncated last segment is reported, not fatal. */
    fun verify(dir: File): Integrity {
        val segFiles = (dir.listFiles { f -> f.name.endsWith(".csv.gz") } ?: emptyArray()).sortedBy { it.name }
        if (segFiles.isEmpty()) return Integrity(false, 0, "No data segments.")
        var total = 0L
        val notes = mutableListOf<String>()
        var ok = true
        for (f in segFiles) {
            var n = 0L
            try {
                BufferedReader(InputStreamReader(GZIPInputStream(FileInputStream(f)), Charsets.UTF_8)).use { r ->
                    while (r.readLine() != null) n++
                }
            } catch (e: EOFException) {
                notes += "${f.name}: not closed, $n lines recovered"
            } catch (e: Exception) {
                ok = false
                notes += "${f.name}: unreadable after $n lines (${e.javaClass.simpleName})"
            }
            total += n
        }
        val summary = "${segFiles.size} segment(s), $total lines" + if (notes.isEmpty()) ", all complete." else ". " + notes.joinToString("; ")
        return Integrity(ok, total, summary)
    }

    /** Zip a session folder into [outDir] for sharing; returns the zip. */
    fun exportZip(dir: File, outDir: File): File {
        outDir.mkdirs()
        val zip = File(outDir, "virtual-cockpit-flight-${dir.name}.zip")
        ZipOutputStream(FileOutputStream(zip)).use { z ->
            dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }?.sortedBy { it.name }?.forEach { f ->
                z.putNextEntry(ZipEntry("${dir.name}/${f.name}"))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        return zip
    }

    companion object {
        const val FORMAT_VERSION = 1
        private const val QUEUE_CAPACITY = 200_000
        private const val SEGMENT_MS = 5 * 60_000L

        /** Column definitions, also written into every manifest. */
        val FORMAT: String = listOf(
            "EVT,t_ms,event,detail",
            "FIX,t_ms(fix elapsedRealtime),utc_ms,provider,lat,lon,alt_ellipsoid_m,alt_msl_m,hacc_m,vacc_m,speed_mps,speed_acc_mps,bearing_deg,bearing_acc_deg",
            "SAT,t_ms,count,used,[svid:constellation:cn0:az:el:used:carrier_hz]...",
            "GYR,t_ms,x,y,z (rad/s, device frame)",
            "ACC,t_ms,x,y,z (m/s2, device frame)",
            "MAG,t_ms,x,y,z (uT, device frame)",
            "GRV,t_ms,x,y,z,w (game rotation vector)",
            "ROT,t_ms,x,y,z,w (rotation vector, magnetometer)",
            "PRS,t_ms,hPa",
            "HNG,t_ms,deg (hinge angle)",
            "NAV,t_ms,att_src,pitch,roll,sens_pitch,sens_roll,gps_pitch,gps_bank,turn_dps,gyro_turn_dps,gps_turn_dps,hdg_mag,hdg_src,alt_ft,alt_src,vsi_fpm,gs_kt,trk_true,gps_hz,display_rot,mount,tabletop,disp_pitch,disp_roll,att_mode,hdg_mode",
            "BAT,t_ms,percent,dropped_lines"
        ).joinToString("\n")

        fun nowMs(): Long = SystemClock.elapsedRealtime()

        private fun utcStamp(ms: Long): String =
            SimpleDateFormat("yyyyMMdd'_'HHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        private fun isoUtc(ms: Long): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        private fun parseIso(s: String?): Long? = s?.let {
            runCatching {
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(it)?.time
            }.getOrNull()
        }
    }
}
