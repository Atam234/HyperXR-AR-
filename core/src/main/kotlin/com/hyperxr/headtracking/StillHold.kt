package com.hyperxr.headtracking

import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3
import kotlin.math.exp
import kotlin.math.max

/**
 * Keeps the view still while the motion sensors say that the phone rests AND the camera picture does
 * not tell ([VisualGyro.tracking]). The sensors alone never decide: phones that only pretend to have a
 * gyroscope report rest in the middle of a turn, and the windows then stick to the head and jump.
 */
object StillHold {
    fun apply(before: Quat, now: Quat, still: Boolean, seen: Boolean, dt: Float): Boolean {
        if (!still || seen) return false
        val ang = before.angleTo(now); val step = CREEP * dt
        if (ang > step) now.set(before.slerp(now, step / ang, Quat())).normalize()
        return true
    }
    private const val CREEP = 0.005f
}

/** Whether the phone rests, from its accelerometer and its (slow, shaky) rotation sensor. */
class RestFinder {
    private val low = Vec3(); private var have = false; private var last = 0L
    /** How much the phone shook lately (m/s²) and how far it turned (radians), for the report. */
    @Volatile var shake = 9f; private set
    @Volatile var turned = 9f; private set
    private val times = LongArray(64); private val quats = Array(64) { Quat() }; private var n = 0

    fun acceleration(x: Float, y: Float, z: Float, ns: Long) {
        val dt = ((ns - last) / 1e9f).coerceIn(0f, 0.2f); last = ns
        if (!have) { have = true; low.set(x, y, z); return }
        val dx = x - low.x; val dy = y - low.y; val dz = z - low.z
        shake = max(kotlin.math.sqrt(dx * dx + dy * dy + dz * dz), shake * exp(-dt / 0.2f))
        val k = dt / (0.1f + dt); low.set(low.x + dx * k, low.y + dy * k, low.z + dz * k)
    }
    /** The rotation sensor, at most every 20 ms counts. */
    fun rotation(q: Quat, ns: Long) {
        if (n > 0 && ns - times[(n - 1) and 63] < 20_000_000L) return
        times[n and 63] = ns; quats[n and 63].set(q); n++
        var far = 0f
        for (i in max(0, n - 64) until n) if (ns - times[i and 63] < 500_000_000L) far = max(far, quats[i and 63].angleTo(q))
        turned = far
    }
    val still: Boolean get() = shake < 0.3f && turned < 0.021f
    fun clear() { have = false; n = 0; shake = 9f; turned = 9f }
}
