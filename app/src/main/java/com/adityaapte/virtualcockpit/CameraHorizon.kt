package com.adityaapte.virtualcockpit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt

/**
 * Camera horizon (experimental): the back camera looks out of the window; each frame is reduced to
 * a 48 x 36 brightness grid, the horizon is the strongest brightness edge in each column, and a
 * line fitted through those points gives its tilt and height. Frames are analysed in memory and
 * dropped at once: nothing is saved or shown except the coarse grid.
 *
 * Through a side window, horizon tilt follows the aircraft's pitch and its height follows bank.
 */
object CameraHorizon {
    const val GW = 48
    const val GH = 36

    data class State(
        val running: Boolean = false, val error: String? = null,
        val grid: FloatArray? = null,                  // GW*GH brightness 0..1 (row-major)
        val tiltDeg: Double? = null, val offsetDeg: Double? = null, val confidence: Double = 0.0,
        val line: Pair<Double, Double>? = null,       // row = a + b*col, in grid cells
    )

    private val _s = MutableStateFlow(State())
    val state: StateFlow<State> = _s.asStateFlow()
    private var thread: HandlerThread? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var vFovDeg = 45.0
    private var hFovDeg = 60.0

    @SuppressLint("MissingPermission")
    fun start(ctx: Context) {
        if (device != null) return
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = runCatching {
            cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                ?: cm.cameraIdList.firstOrNull()
        }.getOrNull()
        if (id == null) { _s.value = State(error = "No camera"); return }
        runCatching {
            val ch = cm.getCameraCharacteristics(id)
            val f = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            val sz = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (f != null && sz != null && f > 0) {
                hFovDeg = Math.toDegrees(2 * atan(sz.width / (2.0 * f)))
                vFovDeg = Math.toDegrees(2 * atan(sz.height / (2.0 * f)))
            }
        }
        val t = HandlerThread("horizon").apply { start() }
        thread = t
        val h = Handler(t.looper)
        val r = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2)
        reader = r
        var last = 0L
        r.setOnImageAvailableListener({ rd ->
            val img = runCatching { rd.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - last < 200) return@setOnImageAvailableListener   // 5 Hz is plenty
                last = now
                val p = img.planes[0]
                val w = img.width; val hh = img.height
                val buf = p.buffer; val rs = p.rowStride; val ps = p.pixelStride
                val grid = FloatArray(GW * GH)
                for (gy in 0 until GH) for (gx in 0 until GW) {
                    var sum = 0; var cnt = 0
                    val y0 = gy * hh / GH; val y1 = (gy + 1) * hh / GH
                    val x0 = gx * w / GW; val x1 = (gx + 1) * w / GW
                    var y = y0
                    while (y < y1) { var x = x0; while (x < x1) { sum += buf.get(y * rs + x * ps).toInt() and 0xFF; cnt++; x += 2 }; y += 2 }
                    grid[gy * GW + gx] = if (cnt > 0) sum / (cnt * 255f) else 0f
                }
                analyse(grid)
            } catch (_: Throwable) {
            } finally { img.close() }
        }, h)
        runCatching {
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    device = d
                    @Suppress("DEPRECATION")
                    d.createCaptureSession(listOf(r.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            session = s
                            runCatching {
                                val req = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(r.surface)
                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                }
                                s.setRepeatingRequest(req.build(), null, h)
                                _s.value = _s.value.copy(running = true, error = null)
                            }.onFailure { _s.value = State(error = "Camera failed: ${it.javaClass.simpleName}"); stop() }
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) { _s.value = State(error = "Camera busy"); stop() }
                    }, h)
                }
                override fun onDisconnected(d: CameraDevice) { stop() }
                override fun onError(d: CameraDevice, e: Int) { _s.value = State(error = "Camera error $e"); stop() }
            }, h)
        }.onFailure { _s.value = State(error = "Camera unavailable"); stop() }
    }

    fun stop() {
        runCatching { session?.close() }; session = null
        runCatching { device?.close() }; device = null
        runCatching { reader?.close() }; reader = null
        thread?.quitSafely(); thread = null
        _s.value = _s.value.copy(running = false, grid = null)
    }

    /** Column-wise strongest vertical edge, then a trimmed least-squares line. */
    private fun analyse(g: FloatArray) {
        val pts = ArrayList<Pair<Double, Double>>()
        var strength = 0.0
        for (x in 0 until GW) {
            var best = 0.0; var by = -1
            for (y in 1 until GH - 1) {
                val d = abs(g[(y - 1) * GW + x] - g[(y + 1) * GW + x]).toDouble()
                if (d > best) { best = d; by = y }
            }
            if (by > 0 && best > 0.06) { pts += x.toDouble() to by.toDouble(); strength += best }
        }
        fun fit(p: List<Pair<Double, Double>>): Pair<Double, Double>? {
            if (p.size < 8) return null
            val mx = p.sumOf { it.first } / p.size; val my = p.sumOf { it.second } / p.size
            val sxx = p.sumOf { (it.first - mx) * (it.first - mx) }
            if (sxx == 0.0) return null
            val b = p.sumOf { (it.first - mx) * (it.second - my) } / sxx
            return (my - b * mx) to b
        }
        var line = fit(pts)
        if (line != null) {
            val (a, b) = line
            val res = pts.map { abs(it.second - (a + b * it.first)) }
            val cut = res.sorted()[res.size * 3 / 4]
            line = fit(pts.filterIndexed { i, _ -> res[i] <= cut + 0.5 }) ?: line
        }
        val conf = if (line == null) 0.0 else (pts.size.toDouble() / GW) * (strength / pts.size.coerceAtLeast(1) / 0.3).coerceAtMost(1.0)
        val tilt = line?.let { (_, b) -> Math.toDegrees(atan(b * (vFovDeg / GH) / (hFovDeg / GW))) }
        val off = line?.let { (a, b) -> ((GH / 2.0) - (a + b * GW / 2.0)) * vFovDeg / GH }
        _s.value = _s.value.copy(grid = g, line = line, tiltDeg = tilt, offsetDeg = off, confidence = conf.coerceIn(0.0, 1.0))
    }

    @Suppress("unused") private fun rms(a: FloatArray) = sqrt(a.sumOf { (it * it).toDouble() } / a.size)
}
