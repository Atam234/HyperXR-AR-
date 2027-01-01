package com.hypermagic.clear

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import com.hyperxr.headtracking.GrayImage
import com.hyperxr.headtracking.PoseTrail
import com.hyperxr.headtracking.RestFinder
import com.hyperxr.headtracking.StillHold
import com.hyperxr.headtracking.VisualGyro
import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.atan2
import kotlin.math.exp

/**
 * Where the head looks (rotation only). Phones with a real gyroscope use Android's fused rotation.
 * Cheap phones have none, or a "virtual" one worked out from the compass, which shakes and lags:
 * there the camera picture itself is followed ([VisualGyro]), so windows stay on the room that is
 * seen, and the sensors only help when the picture has nothing to follow (dark, a blank wall).
 */
class Head(context: Context, forceCamera: Boolean = false) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val thread = HandlerThread("head", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val gyroscope: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    /** True when the camera does the tracking. */
    val byCamera = forceCamera || isWeak(gyroscope?.name)

    private val lock = Any()
    @Volatile var rotation = Surface.ROTATION_90
    private val fixA = Quat.fromAxisAngle(0f, 0f, 1f, (-Math.PI / 2).toFloat())
    private val fixB = Quat.fromAxisAngle(0f, 0f, 1f, (Math.PI / 2).toFloat())
    private val fix get() = if (rotation == Surface.ROTATION_270) fixB else fixA
    private val worldFix = Quat.fromAxisAngle(1f, 0f, 0f, (-Math.PI / 2).toFloat())

    // the last second of sensor rotations, for the pose at the time of a camera picture
    private val times = LongArray(256); private val quats = Array(256) { Quat() }; private var n = 0
    private val spin = Vec3()
    private var haveSensor = false

    @Volatile private var visual: VisualGyro? = null
    private class Shot(val img: GrayImage, val stamp: Long, val mask: ByteArray?)
    private val pending = AtomicReference<Shot?>(null)
    private val trail = PoseTrail(); private val behind = Behind()
    /** The rotation of a new camera picture is known. */
    @Volatile var followed: () -> Unit = {}
    /** For the report: degrees turned so far, by the camera and by the sensors, and pictures drawn without their own rotation. */
    @Volatile var byPicture = 0f; private set
    @Volatile var bySensor = 0f; private set
    @Volatile var unmatched = 0; private set
    /** How far (ms) the last of those was ahead of the newest rotation. */
    @Volatile var gapMs = 0L; private set
    private val seen = Quat()          // newest camera rotation
    private var haveSeen = false
    private val lastSensor = Quat(); private var haveLast = false
    private val up = Vec3(); private var haveUp = false

    private val steady = Quat(); private var steadyNs = 0L
    private val yaw0 = Quat(); private var recenter = true
    private val tmp = Quat(); private val tmp2 = Quat()

    /** The phone itself rests: counts only when the picture does not tell, see [StillHold]. */
    val rest = RestFinder()
    @Volatile private var finding = false; private var followNs = 0L
    /** For the report: pictures that told nothing while the phone rested. */
    @Volatile var held = 0; private set
    val sensorName get() = gyroscope?.name ?: "none"

    fun start() {
        // the sensors choose a new "forward" each time they are switched on
        synchronized(lock) { n = 0; haveSensor = false }
        handler.post { haveLast = false; rest.clear() }
        (sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR))?.let { sm.registerListener(this, it, 5000, 0, handler) }
        if (byCamera) sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, 10000, 0, handler) }
        else gyroscope?.let { sm.registerListener(this, it, 5000, 0, handler) }
    }
    fun stop() = sm.unregisterListener(this)
    fun shutdown() { stop(); thread.quitSafely() }
    fun recenter() { recenter = true }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> synchronized(lock) { spin.set(e.values[0], e.values[1], e.values[2]) }
            Sensor.TYPE_ACCELEROMETER -> {
                rest.acceleration(e.values[0], e.values[1], e.values[2], e.timestamp)
                val k = if (haveUp) 0.1f else 1f; haveUp = true
                up.set(up.x + (e.values[0] - up.x) * k, up.y + (e.values[1] - up.y) * k, up.z + (e.values[2] - up.z) * k)
            }
            else -> {
                val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
                val w = if (e.values.size > 3) e.values[3] else kotlin.math.sqrt(maxOf(0f, 1f - x * x - y * y - z * z))
                synchronized(lock) { val i = n and 255; quats[i].set(x, y, z, w); times[i] = e.timestamp; n++; haveSensor = true }
                if (byCamera) rest.rotation(Quat(x, y, z, w), e.timestamp)
            }
        }
    }

    /** Device rotation to head rotation, y up and -z forward. */
    private fun toHead(device: Quat, out: Quat): Quat { worldFix.mul(device, tmp2); return tmp2.mul(fix, out).normalize() }

    // ------------------------------------------------------------------ camera
    /** A small grey picture, the right way up; [fx], [fy] in its pixels. Camera thread. */
    fun picture(img: GrayImage, fx: Float, fy: Float, stamp: Long, mask: ByteArray? = null) {
        if (visual == null) visual = VisualGyro(fx, fy, img.w / 2f, img.h / 2f, robust = true).also { v ->
            // starts where the sensors are, so nothing jumps when the camera takes over
            val now = Quat()
            if (synchronized(lock) { if (haveSensor) now.set(quats[(n - 1) and 255]); haveSensor }) v.reset(worldFix.mul(now, Quat()).mul(fix, Quat()).normalize())
            else if (haveUp) v.reset(Quat.fromTo(headUp().normalize(), Vec3(0f, 1f, 0f)))
        }
        if (pending.getAndSet(Shot(img, stamp, mask)) == null) handler.post { follow() }
    }
    @Volatile var frames = 0; private set
    @Volatile var lost = 0; private set
    /** The room has not been recognised again yet. */
    @Volatile var searching = false; private set
    /** The phone may have moved unseen (the app was left): look for the room again. */
    fun lose() { if (byCamera) { searching = true; finding = true; handler.post { visual?.lose(); searching = visual?.lost == true } } }
    /** A hand in the picture, see [VisualGyro.ignore]. */
    fun ignore(box: FloatArray?) { visual?.ignore = box }
    /** Head rotation when a picture was taken, not smoothed. */
    fun at(stamp: Long, out: Quat): Boolean = byCamera && trail.at(stamp, out) && run { yaw0.mul(out.copy(), out).normalize(); true }
    private fun headUp() = fix.conjugate(Quat()).rotate(Vec3(up.x, up.y, up.z))

    private fun follow() {
        val shot = pending.getAndSet(null) ?: return; val img = shot.img
        val v = visual ?: return
        val before = v.orientation.copy(); v.mask = shot.mask
        val ok = v.process(img, SystemClock.elapsedRealtimeNanos())
        val now = Quat(); val have = synchronized(lock) { if (haveSensor) now.set(quats[(n - 1) and 255]); haveSensor }
        if (have) {
            val h = worldFix.mul(now, Quat()).mul(fix, Quat()).normalize()
            // a jump is a disturbed compass, not a head
            if (!ok && haveLast && lastSensor.angleTo(h) < 0.4f) v.orientation.set(before.mul(lastSensor.conjugate(Quat()).mul(h, Quat()), Quat())).normalize()
            if (haveLast) bySensor += Math.toDegrees(lastSensor.angleTo(h).toDouble()).toFloat()
            lastSensor.set(h); haveLast = true
        }
        // looking for the room after the app was left may turn the view; afterwards only the head may
        val t = SystemClock.elapsedRealtimeNanos(); val dt = ((t - followNs) / 1e9f).coerceIn(0f, 0.2f); followNs = t
        val jump = finding
        if (finding) finding = v.lost
        else if (StillHold.apply(before, v.orientation, rest.still, v.tracking, dt)) held++
        if (haveUp) headUp().let { if (it.length() in 9.3f..10.3f) v.applyGravity(it, 0.02f) }
        trail.add(shot.stamp, v.orientation, jump); behind.measured(shot.stamp, System.nanoTime())
        byPicture += Math.toDegrees(before.angleTo(v.orientation).toDouble()).toFloat()
        followed(); frames++; if (!ok) lost++; searching = v.lost
        synchronized(lock) { seen.set(v.orientation); haveSeen = true }
    }

    // ------------------------------------------------------------------ poses (GL thread)
    /** Which way the head faces before centring (radians). */
    @Volatile var yaw = 0f; private set

    /** Head rotation for the frame drawn now, over the camera picture taken at [stamp] (0 = none is drawn). */
    fun pose(out: Quat, stamp: Long = 0L) {
        if (byCamera && stamp != 0L && trail.at(stamp, tmp)) steadied(tmp, tmp)
        else if (byCamera && stamp == 0L && behind.moment(System.nanoTime()).let { it != 0L && trail.at(it, tmp) }) steadied(tmp, tmp)
        else if (byCamera && synchronized(lock) { if (haveSeen) tmp.set(seen); haveSeen }) { if (stamp != 0L) { unmatched++; gapMs = (stamp - trail.newest) / 1_000_000 }; steadied(tmp, tmp) }
        else synchronized(lock) {
            if (haveSensor) {
                val i = (n - 1) and 255
                val ahead = ((SystemClock.elapsedRealtimeNanos() - times[i]) / 1e9f + 0.02f).coerceIn(0f, 0.05f)
                if (byCamera) tmp.set(quats[i]) else Quat.integrate(quats[i], spin.x, spin.y, spin.z, ahead, tmp)
                toHead(tmp, tmp)
            } else tmp.identity()
        }
        val f = tmp.rotate(Vec3(0f, 0f, -1f)); yaw = atan2(f.x, -f.z)
        if (recenter && (haveSensor || haveSeen)) { level(tmp, yaw0); recenter = false }
        yaw0.mul(tmp, out).normalize()
    }

    /** The sensor rotation at [ns] (elapsed realtime); false when it is not known. */
    fun poseAt(ns: Long, out: Quat): Boolean = synchronized(lock) {
        if (byCamera || n < 2) return false
        var i = n - 1
        val oldest = maxOf(0, n - 255)
        while (i > oldest && times[i and 255] > ns) i--
        val a = i and 255; val b = minOf(i + 1, n - 1) and 255
        val span = times[b] - times[a]
        quats[a].slerp(quats[b], if (span > 0) ((ns - times[a]).toFloat() / span).coerceIn(0f, 1f) else 0f, tmp)
        toHead(tmp, tmp); yaw0.mul(tmp, out).normalize()
        true
    }

    /** Holds still while the head rests (text stays sharp) and follows at once when it turns. */
    private fun steadied(q: Quat, out: Quat) {
        val now = System.nanoTime(); val dt = (now - steadyNs) / 1e9f
        if (steadyNs == 0L || dt > 0.5f) steady.set(q)
        else steady.slerp(q, gain(steady.angleTo(q), dt), steady)
        // never far from the picture: more would show as a window that goes along with the head
        steady.angleTo(q).let { if (it > LEASH) steady.slerp(q, 1f - LEASH / it, steady) }
        steadyNs = now
        out.set(steady)
    }

    companion object {
        private const val LEASH = 0.004f
        /** Share of the difference taken this frame: little for a tremble, nearly all for a turn. */
        fun gain(angle: Float, dt: Float) = 1f - exp(-dt * (3f + 45f * (angle / 0.026f).coerceAtMost(1f)))

        fun isWeak(gyroName: String?, model: String = Build.MODEL ?: "") =
            gyroName == null || Regex("virtual|pseudo|vgyro|soft|fake|mag", RegexOption.IGNORE_CASE).containsMatchIn(gyroName) || model.contains("V2026")

        /** The turn about the vertical that brings [q] to face forward. */
        fun level(q: Quat, out: Quat): Quat {
            val f = q.rotate(Vec3(0f, 0f, -1f))
            return Quat.fromAxisAngle(0f, 1f, 0f, atan2(f.x, -f.z), out)
        }
    }
}
