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
 * Finds the hand in the small camera picture: an open palm, a touching finger, a pinch ([AirTouch]), on the phone itself, on its own thread. It works only
 * while something with the colour of skin is in sight: the rest of the time it costs nothing.
 */
class Hands(private val context: Context, private val head: Head, private val onFail: () -> Unit) {
    /** Where an open palm points in the room: direction and height like [Area]. */
    class Palm(val a: Float, val y: Float)
    @Volatile var palm: Palm? = null; private set
    /** Where a finger points; null = nothing points. */
    @Volatile var point: Palm? = null; private set
    /** Thumb and finger are together. */
    @Volatile var pinched = false; private set
    /** One finger is stretched out and [point] is its tip, followed in every picture. */
    @Volatile var one = false; private set
    private val tips = TipTrack(); private val pose = Quat(); private var tipX = 0f; private var tipY = 0f
    private val fa = com.hyperxr.handtracking.OneEuroFilter(3f, 10f); private val fy = com.hyperxr.handtracking.OneEuroFilter(3f, 10f); private var pictureAt = 0L
    /** The hand that was found, and how far it went since, as tangents. */
    @Volatile var drawn: Found? = null; private set
    @Volatile var goneX = 0f; private set
    @Volatile var goneY = 0f; private set
    /** How far away the hand is (metres), measured by its size; 0 = no hand. */
    @Volatile var distance = 0f; private set
    /** The last distance, and how often the hand pressed or scrolled: for the report. */
    @Volatile var lastDistance = 0f; private set
    @Volatile var acts = 0; private set
    /** The hand pressed or scrolled, and where. Called on the thread of the hands. */
    var onAct: (AirTouch.Act, Palm) -> Unit = { _, _ -> }
    private val touch = AirTouch()
    /** The room has the colour of skin: a hand is looked for all the same, but seldom. */
    @Volatile var unsure = false
    /** A hand is in the picture. */
    @Volatile var seen = false; private set
    /** An open hand on its way to take hold of the window, 0 to 1. */
    @Volatile var grip = 0f; private set
    @Volatile var costMs = 0f; private set
    /** For the report: looks, looks that found a hand, and what went wrong. */
    @Volatile var looks = 0; private set
    @Volatile var found = 0; private set
    @Volatile var problem = ""; private set

    /** Test builds: rest (ms) between looks on the slow emulator; negative = no looks at all. */
    @Volatile var rest = 0L
    /** Whether to look for a hand. */
    @Volatile var on = false; set(v) { if (field != v) { field = v; if (v) handler.post { try { model() } catch (t: Throwable) { fail(t) } } else rest() } }
    /** The phone is hot, see [Heat]: 1 = look less often, 2 = not at all. */
    @Volatile var heat = 0; set(v) { if (field != v) { field = v; if (v >= 2) rest() } }
    /** From the room to the windows, see [Recline]; replaced, never changed. */
    @Volatile var toWindows = Quat()
    /** Something with the colour of skin is in the picture. */
    @Volatile var near = false

    /** Test builds: a picture to look at instead of the camera's. */
    @Volatile var photo: android.graphics.Bitmap? = null

    /** Test builds: the 21 points of a hand (image x y, world x y z) instead of finding them; empty = no hand. */
    @Volatile var points: Pair<FloatArray, FloatArray>? = null

    private val thread = HandlerThread("hands", 2).apply { start() }
    private val handler = Handler(thread.looper)
    private var marker: GestureRecognizer? = null
    @Volatile private var failed = false
    @Volatile private var busy = false
    @Volatile private var nextAt = 0L
    private var rgb: ByteBuffer? = null; private var bytes = ByteArray(0)
    private val logic = PalmLogic(); private var last = 0L; private var misses = 0; private var stamp = 0L
    private val at = Quat()

    /** Takes a copy of the picture when it is time for another look. Camera thread. */
    fun offer(img: Image, tan: Float) {
        if (!on || failed || heat >= 2) return
        if (seen || busy || near) follow(img, tan)
        // strong light takes the colour out of skin: a hand that was found is looked for anyway, and now and then any
        if (!near && !seen && palm == null && points == null && photo == null && SystemClock.uptimeMillis() - last < 1500) return
        if (!on || failed || busy || rest < 0 || SystemClock.uptimeMillis() < nextAt) return
        busy = true
        val w = img.width; val h = img.height
        // one bad picture must not end it: without this, no hand was ever looked for again
        try { copy(img, w, h) } catch (t: Throwable) { problem = "picture ${w}x$h ${img.planes.map { "${it.rowStride}/${it.pixelStride}/${it.buffer.limit()}" }}: $t"; Log.w("ClearHands", problem); nextAt = SystemClock.uptimeMillis() + 500; busy = false; return }
        if (!head.at(img.timestamp, at)) at.identity()
        toWindows.mul(at.copy(), at)
        taken = img.timestamp
        if (!handler.post { try { look(w, h, tan) } catch (t: Throwable) { fail(t) } finally { busy = false } }) busy = false
    }

    private var taken = 0L

    /** Every picture: where the fingertip went since the hand was last found. Camera thread. */
    private fun follow(img: Image, tan: Float) = synchronized(tips) {
        val w = img.width; val h = img.height; val y = img.planes[0]
        val found = tips.picture(w, h, img.timestamp) { px ->
            val b = y.buffer.duplicate()
            for (r in 0 until h) { b.position(r * y.rowStride); b.get(px, r * w, w) }
        }
        val dt = (img.timestamp - pictureAt) / 1e9f; pictureAt = img.timestamp
        if (!found || points != null) return@synchronized
        val way = if (head.rotation == Surface.ROTATION_270) -1f else 1f
        val dx = tips.dx * way; val dy = tips.dy * way
        goneX = dx / w * 2 * tan; goneY = -dy / w * 2 * tan
        if (!one || pinched) { fa.reset(); fy.reset(); return@synchronized }
        if (!head.at(img.timestamp, pose)) pose.identity()
        toWindows.mul(pose.copy(), pose)
        val v = pose.rotate(Vec3(((tipX + dx) / w - 0.5f) * 2 * tan, (0.5f * h - tipY - dy) / w * 2 * tan, -1f))
        val t = dt.coerceIn(0.01f, 0.2f)
        point = Palm(fa.filter(atan2(v.x, -v.z), t), fy.filter(v.y / hypot(v.x, v.z).coerceAtLeast(0.05f), t))
    }

    /** Notes where the hand and the arm are and starts to follow it from the picture it was found in. */
    private fun outline(p: FloatArray, xy: FloatArray, world: FloatArray, side: String?, w: Int, h: Int, tan: Float, asp: Float) {
        // one look may take a right hand for a left one: the other looks outvote it
        if (side != null) rights = (rights + if (side == "Right") 1 else -1).coerceIn(-5, 5)
        tone(p, w, h)
        val s = Found.of(xy, world, tan, asp, distance, rights >= 0, skin.copyOf())
        val turned = head.rotation == Surface.ROTATION_270
        fun x(i: Int) = p[i * 2] * w
        fun y(i: Int) = p[i * 2 + 1] * h
        synchronized(tips) {
            tipX = x(8); tipY = y(8)
            if (turned) tips.found(taken, w - 1 - x(8), h - 1 - y(8), w - 1 - x(7), h - 1 - y(7)) else tips.found(taken, x(8), y(8), x(7), y(7))
            val way = if (turned) -1f else 1f
            goneX = tips.dx * way / w * 2 * tan; goneY = -tips.dy * way / w * 2 * tan; drawn = s
        }
    }

    private var rights = 0; private val skin = floatArrayOf(0.80f, 0.60f, 0.48f)
    /** The colour of the hand, from the middle of its back or palm. */
    private fun tone(p: FloatArray, w: Int, h: Int) {
        if (bytes.size != w * h * 3) return
        val c = FloatArray(3); var n = 0
        for (k in intArrayOf(5, 9, 13, 17)) for (t in 1..3) {
            val x = ((p[0] + (p[k * 2] - p[0]) * t * 0.25f) * w).toInt(); val y = ((p[1] + (p[k * 2 + 1] - p[1]) * t * 0.25f) * h).toInt()
            if (x !in 0 until w || y !in 0 until h) continue
            val o = (y * w + x) * 3; val r = (bytes[o].toInt() and 255) / 255f; val g = (bytes[o + 1].toInt() and 255) / 255f; val b = (bytes[o + 2].toInt() and 255) / 255f
            if (r < g || g < b * 0.8f || r - g < 0.03f || r < 0.12f) continue   // not skin
            c[0] += r; c[1] += g; c[2] += b; n++
        }
        if (n >= 4) for (i in 0..2) skin[i] += (c[i] / n - skin[i]) * 0.3f
    }

    private fun fail(t: Throwable) { Log.w("ClearHands", t); problem = "hands: $t"; failed = true; clear(); onFail() }
    private fun clear() { palm = null; grip = 0f; seen = false; touch.reset(); point = null; pinched = false; one = false; drawn = null; tips.stop(); distance = 0f; head.ignore(null) }

    /** The camera stopped: nothing is held any more. */
    fun rest() { handler.post { logic.update(false, 1000f); last = 0L; clear() } }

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

    /** Loaded as soon as hands are wanted, so the first one that comes up is seen at once. */
    private fun model(): GestureRecognizer = marker ?: GestureRecognizer.createFromOptions(context, GestureRecognizer.GestureRecognizerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("models/hand_signs.task").setDelegate(Delegate.CPU).build())
            .setRunningMode(RunningMode.VIDEO).setNumHands(1).setMinHandDetectionConfidence(0.4f).setMinHandPresenceConfidence(0.4f).setMinTrackingConfidence(0.4f).build()).also { marker = it }

    private fun look(w: Int, h: Int, tan: Float) {
        if (failed || !on) return
        val t0 = SystemClock.uptimeMillis()
        points?.let { return read(it.first.takeIf { p -> p.size == 42 }, it.second, w, h, tan, t0) }
        val m = model(); val t1 = SystemClock.uptimeMillis()
        stamp = maxOf(stamp + 1, t0)
        val image = ByteBufferImageBuilder(rgb!!, w, h, MPImage.IMAGE_FORMAT_RGB).build()
        val r = m.recognizeForVideo(image, stamp)
        image.close()
        val p = r.landmarks().firstOrNull(); val q = r.worldLandmarks().firstOrNull()
        read(if (p == null || q == null) null else FloatArray(42) { if (it % 2 == 0) p[it / 2].x() else p[it / 2].y() },
            if (q == null) FloatArray(0) else FloatArray(63) { q[it / 3].let { v -> when (it % 3) { 0 -> v.x(); 1 -> v.y(); else -> v.z() } } }, w, h, tan, t1,
            r.gestures().firstOrNull()?.firstOrNull()?.takeIf { it.score() > 0.45f }?.categoryName(), r.handedness().firstOrNull()?.firstOrNull()?.categoryName())
    }

    /** [p]: the points in the picture, from 0 to 1; null = no hand. [world]: in metres. */
    private fun read(p: FloatArray?, world: FloatArray, w: Int, h: Int, tan: Float, t0: Long, name: String? = null, side: String? = null) {
        val now = SystemClock.uptimeMillis()
        costMs += (now - t0 - costMs) * 0.2f
        val dt = if (last == 0L) 0f else (now - last).toFloat().coerceAtMost(600f); last = now
        val asp = h.toFloat() / w
        var open = false; var x = 0f; var y = 0f; var tip: Palm? = null
        if (p == null) {
            if (++misses > 2) { seen = false; rights = 0; drawn = null; tips.stop(); distance = 0f; head.ignore(null) }
        } else {
            misses = 0
            val xy = FloatArray(42) { if (it % 2 == 0) p[it] else p[it] * asp }
            open = (Signs.palm(world) || name == "Open_Palm") && (logic.holding || side == null || Signs.inside(xy, side == "Right"))
            fun ray(i: Int) = at.rotate(Vec3((p[i * 2] - 0.5f) * 2 * tan, (0.5f - p[i * 2 + 1]) * 2 * tan * asp, -1f)).let { Palm(atan2(it.x, -it.z), it.y / hypot(it.x, it.z).coerceAtLeast(0.05f)) }
            ray(9).let { x = it.a; y = it.y }
            distance = HandDepth.metres(xy, world, tan); lastDistance = distance
            if (distance in HandDepth.REACH) tip = ray(8) else open = open && logic.holding
            seen = true
            outline(p, xy, world, side, w, h, tan, asp)
            // the hand moves by itself: the head tracking must not follow it
            head.ignore((0..20).let { i -> floatArrayOf(i.minOf { p[it * 2] } - 0.05f, i.minOf { p[it * 2 + 1] } - 0.05f, i.maxOf { p[it * 2] } + 0.05f, i.maxOf { p[it * 2 + 1] } + 0.05f) })
        }
        looks++; if (p != null) found++
        logic.update(open, dt, x, y)
        grip = logic.grip
        if (logic.holding || open) { touch.reset(); point = null; pinched = false; one = false }
        else {
            val act = touch.update(if (tip == null) null else world, tip?.a ?: 0f, tip?.y ?: 0f, dt)
            pinched = touch.closed; one = touch.one && touch.pointing && !touch.closed
            val at = if (touch.pointing) Palm(touch.a, touch.y) else null
            // in between, the tip is followed
            if (at == null || pinched || !one || points != null || point == null) point = at
            if (act != AirTouch.Act.NONE && at != null) { acts++; Log.i("ClearHands", "$act at %.2f %.2f, %.0f cm".format(at.a, at.y, distance * 100)); onAct(act, at) }
        }
        if (!logic.holding) palm = null
        else if (open) palm = Palm(x, y)
        // leaves at least as much time to everything else while there is no hand
        nextAt = now + pause(now - t0, open || logic.holding || touch.pointing, misses, unsure, heat) + rest
        if (rest > 0) Log.i("ClearHands", "open $open in ${now - t0} ms, palm ${palm?.a} ${palm?.y}")
    }

    companion object {
        /** Time (ms) until the next look, after one that took [cost]: finding hands is what warms the phone most. [misses]: looks in a row without one. */
        fun pause(cost: Long, busy: Boolean, misses: Int, unsure: Boolean, heat: Int): Long =
            if (busy) maxOf(20L, if (heat > 0) cost else cost / 2)
            else if (misses > 8) (cost * if (heat > 0) 8 else 4).coerceIn(if (unsure) 800L else 350L, if (heat > 0) 1500L else 900L)
            else (cost * 2).coerceIn(if (unsure) 600L else 130L, 700L)
    }
}
