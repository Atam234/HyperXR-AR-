package com.hypermagic.clear

import android.content.Context
import android.media.Image
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.google.mediapipe.framework.image.ByteBufferImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.gesturerecognizer.GestureRecognizer
import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3
import java.nio.ByteBuffer
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Finds one hand in the small camera picture and reads its sign, on the phone itself. It works on
 * its own thread, below the drawing, and only looks a few times a second while there is no hand.
 */
class Hands(private val context: Context, private val head: Head, private val onPress: () -> Unit, private val onScroll: (down: Boolean) -> Unit, private val onFail: () -> Unit) {
    /** Where an open palm points in the room: direction and height like [Area]. */
    class Palm(val a: Float, val y: Float)
    @Volatile var palm: Palm? = null; private set
    /** A hand is in the picture. */
    @Volatile var seen = false; private set
    @Volatile var sign = Sign.NONE; private set
    /** An open hand on its way to take hold of the window, 0 to 1. */
    @Volatile var grip = 0f; private set
    @Volatile var costMs = 0f; private set
    /** For the report: looks, looks that found a hand, signs read, and what went wrong. */
    @Volatile var looks = 0; private set
    @Volatile var found = 0; private set
    @Volatile var signs = 0; private set
    @Volatile var problem = ""; private set

    /** Test builds: rest (ms) between looks on the slow emulator; negative = no looks at all. */
    @Volatile var rest = 0L

    /** Test builds: a picture to look at instead of the camera's. */
    @Volatile var photo: android.graphics.Bitmap? = null

    /** Test builds: the 21 points of a hand (image x y, world x y z) instead of finding them; empty = no hand. */
    @Volatile var points: Pair<FloatArray, FloatArray>? = null

    /** The hand or its sign changed. */
    @Volatile var onChange: () -> Unit = {}

    private val thread = HandlerThread("hands", 2).apply { start() }
    private val handler = Handler(thread.looper)
    private var marker: GestureRecognizer? = null
    @Volatile private var failed = false
    @Volatile private var busy = false
    @Volatile private var nextAt = 0L
    private var rgb: ByteBuffer? = null; private var bytes = ByteArray(0)
    private val logic = SignLogic(); private var last = 0L; private var misses = 0; private var stamp = 0L
    private val at = Quat()

    /** Takes a copy of the picture when it is time for another look. Camera thread. */
    fun offer(img: Image, tan: Float, takenAt: Long) {
        if (failed || busy || rest < 0 || SystemClock.uptimeMillis() < nextAt) return
        busy = true
        val w = img.width; val h = img.height
        // one bad picture must not end it: without this, no hand was ever looked for again
        try { copy(img, w, h) } catch (t: Throwable) { problem = "picture ${w}x$h ${img.planes.map { "${it.rowStride}/${it.pixelStride}/${it.buffer.limit()}" }}: $t"; Log.w("ClearHands", problem); nextAt = SystemClock.uptimeMillis() + 500; busy = false; return }
        if (!head.at(takenAt, at)) at.identity()
        if (!handler.post { try { look(w, h, tan) } catch (t: Throwable) { fail(t) } finally { busy = false } }) busy = false
    }

    private fun fail(t: Throwable) { Log.w("ClearHands", t); problem = "hands: $t"; failed = true; clear(); onFail() }
    private fun clear() { palm = null; grip = 0f; seen = false; sign = Sign.NONE; head.ignore(null) }

    /** The camera stopped: nothing is held any more. */
    fun rest() { handler.post { logic.update(Sign.NONE, 1000f); last = 0L; clear() } }

    fun shutdown() { failed = true; handler.post { runCatching { marker?.close() }; marker = null }; thread.quitSafely() }

    private fun copy(img: Image, w: Int, h: Int) {
        if (bytes.size != w * h * 3) { bytes = ByteArray(w * h * 3); rgb = ByteBuffer.allocateDirect(w * h * 3) }
        val turned = head.rotation == Surface.ROTATION_270
        val (yp, up, vp) = img.planes
        val cl = minOf(up.buffer.limit(), vp.buffer.limit()) - 1; val yl = yp.buffer.limit() - 1
        val yb = yp.buffer; val ub = up.buffer; val vb = vp.buffer
        for (y in 0 until h) for (x in 0 until w) {
            val l = yb.get(minOf(y * yp.rowStride + x * yp.pixelStride, yl)).toInt() and 255
            val c = minOf((y shr 1) * up.rowStride + (x shr 1) * up.pixelStride, cl)
            val u = (ub.get(c).toInt() and 255) - 128; val v = (vb.get(minOf((y shr 1) * vp.rowStride + (x shr 1) * vp.pixelStride, cl)).toInt() and 255) - 128
            val o = (if (turned) (h - 1 - y) * w + w - 1 - x else y * w + x) * 3
            bytes[o] = (l + (359 * v shr 8)).coerceIn(0, 255).toByte()
            bytes[o + 1] = (l - (88 * u + 183 * v shr 8)).coerceIn(0, 255).toByte()
            bytes[o + 2] = (l + (454 * u shr 8)).coerceIn(0, 255).toByte()
        }
        photo?.let { p ->
            val px = IntArray(w * h); android.graphics.Bitmap.createScaledBitmap(p, w, h, true).getPixels(px, 0, w, 0, 0, w, h)
            for (i in px.indices) { bytes[i * 3] = (px[i] shr 16).toByte(); bytes[i * 3 + 1] = (px[i] shr 8).toByte(); bytes[i * 3 + 2] = px[i].toByte() }
        }
        rgb!!.apply { clear(); put(bytes); rewind() }
    }

    private fun look(w: Int, h: Int, tan: Float) {
        if (failed) return
        val t0 = SystemClock.uptimeMillis()
        points?.let { return read(it.first.takeIf { p -> p.size == 42 }, it.second, w, h, tan, t0) }
        val m = marker ?: GestureRecognizer.createFromOptions(context, GestureRecognizer.GestureRecognizerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("models/hand_signs.task").setDelegate(Delegate.CPU).build())
            .setRunningMode(RunningMode.VIDEO).setNumHands(1).setMinHandDetectionConfidence(0.4f).setMinHandPresenceConfidence(0.4f).setMinTrackingConfidence(0.4f).build()).also { marker = it }
        stamp = maxOf(stamp + 1, t0)
        val image = ByteBufferImageBuilder(rgb!!, w, h, MPImage.IMAGE_FORMAT_RGB).build()
        val r = m.recognizeForVideo(image, stamp)
        image.close()
        val p = r.landmarks().firstOrNull(); val q = r.worldLandmarks().firstOrNull()
        read(if (p == null || q == null) null else FloatArray(42) { if (it % 2 == 0) p[it / 2].x() else p[it / 2].y() },
            if (q == null) FloatArray(0) else FloatArray(63) { q[it / 3].let { v -> when (it % 3) { 0 -> v.x(); 1 -> v.y(); else -> v.z() } } }, w, h, tan, t0,
            r.gestures().firstOrNull()?.firstOrNull()?.takeIf { it.score() > 0.45f }?.categoryName(), r.handedness().firstOrNull()?.firstOrNull()?.categoryName())
    }

    /** [p]: the points in the picture, from 0 to 1; null = no hand. [world]: in metres. */
    private fun read(p: FloatArray?, world: FloatArray, w: Int, h: Int, tan: Float, t0: Long, name: String? = null, side: String? = null) {
        val now = SystemClock.uptimeMillis()
        costMs += (now - t0 - costMs) * 0.2f
        val dt = if (last == 0L) 0f else (now - last).toFloat().coerceAtMost(600f); last = now
        val asp = h.toFloat() / w
        val s: Sign; var sure = false; var x = 0f; var y = 0f
        if (p == null) {
            s = Sign.NONE
            if (++misses > 2) { seen = false; head.ignore(null) }
        } else {
            misses = 0
            val xy = FloatArray(42) { if (it % 2 == 0) p[it] else p[it] * asp }
            val shape = Signs.read(xy, world)
            // Google's trained signs and the shape of the hand: either is enough, both together are sure
            // on a phone that needs long for each look, waiting for a second one feels like nothing happens
            sure = name == "Thumb_Up" && shape == Sign.LIKE || costMs > 250f
            s = when {
                shape == Sign.LIKE || shape == Sign.OK -> shape
                name == "Thumb_Up" -> Sign.LIKE
                shape == Sign.ONE || name == "Pointing_Up" -> Sign.ONE
                shape == Sign.TWO || name == "Victory" -> Sign.TWO
                shape == Sign.PALM || name == "Open_Palm" -> if (side == null || Signs.inside(xy, side == "Right")) Sign.PALM else Sign.OTHER
                else -> Sign.OTHER
            }
            val d = at.rotate(Vec3((p[18] - 0.5f) * 2 * tan, (0.5f - p[19]) * 2 * tan * asp, -1f))
            x = atan2(d.x, -d.z); y = d.y / hypot(d.x, d.z).coerceAtLeast(0.05f)
            seen = true
            // the hand moves by itself: the head tracking must not follow it
            head.ignore((0..20).let { i -> floatArrayOf(i.minOf { p[it * 2] } - 0.05f, i.minOf { p[it * 2 + 1] } - 0.05f, i.maxOf { p[it * 2] } + 0.05f, i.maxOf { p[it * 2 + 1] } + 0.05f) })
        }
        val before = sign; sign = s
        looks++; if (p != null) found++; if (s != Sign.NONE && s != Sign.OTHER) signs++
        if (before != s) onChange()
        if (logic.update(s, dt, sure, x, y)) onPress()
        if (logic.scroll != 0) onScroll(logic.scroll > 0)
        grip = logic.grip
        if (!logic.holding) palm = null
        else if (s == Sign.PALM) palm = Palm(x, y)
        // leaves at least as much time to everything else while there is no hand
        nextAt = now + if (seen) 25 else maxOf(130L, now - t0) + rest
        if (rest > 0) Log.i("ClearHands", "$s in ${now - t0} ms, palm ${palm?.a} ${palm?.y}")
    }
}
