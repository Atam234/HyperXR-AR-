package com.hyperxr.headtracking

import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3
import kotlin.math.exp
import kotlin.math.max

/**
 * Keeps the rotation measured in the camera picture still while the motion sensors say that the
 * phone itself rests: whatever moves in the picture then is a hand or a person, not the head.
 */
class StillHold {
    private val late = ArrayDeque<Pair<Long, Quat>>()
    private var holding = false

    /**
     * [before] and [now]: the rotation before and after one picture; [now] is corrected in place.
     * The sensors notice a slow turn a little late, so the last moments held back are given back then.
     */
    fun apply(before: Quat, now: Quat, still: Boolean, timeNs: Long, dt: Float) {
        while (late.isNotEmpty() && timeNs - late.first().first > LATE_NS) late.removeFirst()
        if (still) {
            holding = true
            late.addLast(timeNs to before.conjugate(Quat()).mul(now, Quat()))
            val ang = before.angleTo(now); val step = CREEP * dt
            if (ang > step) now.set(before.slerp(now, step / ang, Quat())).normalize()
        } else if (holding) {
            holding = false
            val out = before.copy()
            for ((_, d) in late) out.mul(d, out).normalize()
            now.set(out.mul(before.conjugate(Quat()).mul(now, Quat()), Quat())).normalize()
            late.clear()
        }
    }
    fun clear() { late.clear(); holding = false }

    private companion object { const val LATE_NS = 500_000_000L; const val CREEP = 0.005f }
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
