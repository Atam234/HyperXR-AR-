package com.hypermagic.clear

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.hyperxr.headtracking.GrayImage
import com.hyperxr.headtracking.SkinMask
import kotlin.math.abs

/** The back camera: one stream for the screen, and a small one for [Hands], and for [Head] when the camera does the tracking. */
class Eye(private val context: Context, private val head: Head, private val hands: Hands, private val light: Boolean) {
    private val skin = SkinMask()
    val skinShare get() = if (skin.useless) 0f else skin.share
    /** Half the field of view, as tangents. */
    @Volatile var tanX = 0.61f; private set
    @Volatile var tanY = 0.46f; private set
    @Volatile var size = Size(1280, 960); private set
    @Volatile var hasPicture = false
    @Volatile var error: String? = null; private set
    /** Test builds: the emulator says its camera is narrower than it is. */
    @Volatile var wide = false
    private var realtime = false
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var surface: Surface? = null
    private var fps = Range(30, 30)
    private var chars: CameraCharacteristics? = null
    /** The picture is drawn; false = only tracking (or nothing) needs the camera. */
    private var shown = true
    private var wanted = false
    private var retries = 0

    fun start(texture: SurfaceTexture, shown: Boolean) = handler.post {
        this.shown = shown; wanted = true
        guarded { open(texture) }
    }.let { }

    @SuppressLint("MissingPermission")
    private fun open(texture: SurfaceTexture) {
        if (device != null) return
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK }
            ?: run { error = "No back camera"; return }
        val ch = cm.getCameraCharacteristics(id); chars = ch
        depthSensor = cm.cameraIdList.any { runCatching { CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT in cm.getCameraCharacteristics(it).get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)!! }.getOrDefault(false) }
        realtime = ch.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        size = pick(map.getOutputSizes(SurfaceTexture::class.java).toList(), if (light) 960 else 1280)
        val small = map.getOutputSizes(ImageFormat.YUV_420_888).minByOrNull { abs(it.width - 320) + abs(it.height - 240) }!!
        // a steady 30: a camera that slows down for more light makes the room smear
        fps = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty().filter { it.upper == 30 }.maxByOrNull { it.lower } ?: Range(30, 30)
        val sensor = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE); val focal = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        var smallTan = tanX
        if (sensor != null && focal != null && focal > 0f) {
            fun half(s: Size): Pair<Float, Float> {
                // each stream is the largest centred crop of the sensor with its shape
                val a = s.width.toFloat() / s.height; val sa = sensor.width / sensor.height
                val w = if (a >= sa) sensor.width else sensor.height * a
                return w / (2 * focal) to w / a / (2 * focal)
            }
            half(size).let { if (it.first in 0.25f..1.5f) { tanX = it.first; tanY = it.second } }
            half(small).first.let { if (it in 0.25f..1.5f) smallTan = it }
        }
        if (wide) { tanX = 0.61f; tanY = 0.46f; smallTan = 0.61f }
        session = null; reader?.close(); surface?.release()
        texture.setDefaultBufferSize(size.width, size.height)
        surface = Surface(texture)
        reader = ImageReader.newInstance(small.width, small.height, ImageFormat.YUV_420_888, 3).apply {
            setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage()?.use { val m = hand(it); hands.unsure = skin.useless; hands.near = skin.share > 0.015f; hands.offer(it, smallTan); if (head.byCamera) track(it, smallTan, m) } } }, handler)
        }
        cm.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) { if (!wanted) { d.close(); return }; device = d; retries = 0; guarded { configure(d) } }
            override fun onDisconnected(d: CameraDevice) { d.close(); if (device === d) device = null; again() }
            override fun onError(d: CameraDevice, e: Int) {
                d.close(); if (device === d) device = null
                Log.w(TAG, "camera error $e")
                again()
            }
            /** Something else took the camera, or it stumbled: the room comes back by itself. */
            private fun again() {
                if (wanted && retries++ < 5) handler.postDelayed({ if (wanted) guarded { open(texture) } }, 1500) else if (wanted) error = "The camera is not answering"
            }
        }, handler)
    }

    private fun configure(d: CameraDevice) {
        val targets = listOfNotNull(surface, reader?.surface)
        @Suppress("DEPRECATION")
        d.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) { session = s; guarded { request() } }
            override fun onConfigureFailed(s: CameraCaptureSession) { error = "The camera refused the picture size" }
        }, handler)
    }

    private fun request() {
        val d = device ?: return; val s = session ?: return
        val targets = listOfNotNull(surface.takeIf { shown }, reader?.surface)
        if (targets.isEmpty()) { s.stopRepeating(); return }
        val ch = chars!!
        fun has(k: CameraCharacteristics.Key<IntArray>, v: Int) = ch.get(k)?.contains(v) == true
        s.setRepeatingRequest(d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            targets.forEach { addTarget(it) }
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
            if (has(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)) set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            // stabilisation moves and delays the picture: the head tracking does that job
            set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            if (has(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, CameraMetadata.NOISE_REDUCTION_MODE_FAST)) set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
            if (has(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CameraMetadata.EDGE_MODE_FAST)) set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
        }.build(), null, handler)
    }

    /** The phone offers a camera that measures distance (time of flight). Only told in the report. */
    @Volatile var depthSensor = false; private set

    fun show(on: Boolean) = handler.post { if (shown != on) { shown = on; if (!on) hasPicture = false; guarded { request() } } }.let { }

    private fun hand(img: Image): ByteArray? {
        val (yp, up, vp) = img.planes; val yb = yp.buffer; val ub = up.buffer; val vb = vp.buffer
        val cl = minOf(ub.limit(), vb.limit()) - 1; val yl = yb.limit() - 1; val w = img.width; val h = img.height; val turned = head.rotation == Surface.ROTATION_270
        return skin.look(img.timestamp) { fx, fy ->
            val x = ((if (turned) 1f - fx else fx) * w).toInt().coerceIn(0, w - 1); val y = ((if (turned) 1f - fy else fy) * h).toInt().coerceIn(0, h - 1)
            val c = minOf((y shr 1) * up.rowStride + (x shr 1) * up.pixelStride, cl)
            SkinMask.skin(yb.get(minOf(y * yp.rowStride + x * yp.pixelStride, yl)).toInt() and 255, ub.get(c).toInt() and 255, vb.get(c).toInt() and 255)
        }
    }

    private fun track(img: Image, tan: Float, mask: ByteArray?) {
        val step = maxOf(1, img.width / 160); val w = img.width / step; val h = img.height / step
        val g = GrayImage(w, h); val p = img.planes[0]; val b = p.buffer
        val turned = head.rotation == Surface.ROTATION_270
        for (y in 0 until h) {
            val row = y * step * p.rowStride; val dst = (if (turned) h - 1 - y else y) * w
            for (x in 0 until w) g.px[dst + if (turned) w - 1 - x else x] = b.get(row + x * step * p.pixelStride)
        }
        val f = w / (2 * tan)
        head.picture(g, f, f, img.timestamp, mask)
    }

    /** The time a picture was taken, in the clock of the sensors. */
    fun takenAt(stamp: Long): Long {
        val now = SystemClock.elapsedRealtimeNanos()
        val t = if (realtime) stamp else stamp + (now - System.nanoTime())
        return if (now - t in 0..300_000_000L) t else now - 60_000_000L
    }

    fun stop() {
        wanted = false; hasPicture = false; hands.rest()
        handler.post {
            runCatching { session?.close() }; session = null
            runCatching { device?.close() }; device = null
            reader?.close(); reader = null; surface?.release(); surface = null
        }
    }
    fun shutdown() { stop(); thread.quitSafely() }

    private inline fun guarded(body: () -> Unit) = try { body() } catch (t: Throwable) { error = "Camera: ${t.message}"; Log.w(TAG, t); Unit }

    companion object {
        private const val TAG = "ClearCamera"
        /** 4:3 sees the most room; about 1280 wide is all a phone can show per eye, larger only costs time; [want] is less where the screen shows less. */
        fun pick(sizes: List<Size>, want: Int = 1280): Size {
            val fit = sizes.filter { it.width in 960..1600 }
            return fit.filter { it.width * 3 == it.height * 4 }.minByOrNull { abs(it.width - want) }
                ?: fit.minByOrNull { abs(it.width - want) + abs(it.height - want * 3 / 4) } ?: sizes.minByOrNull { abs(it.width - want) } ?: Size(1280, 720)
        }
    }
}
