package com.hyperxr.headtracking

import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3

/**
 * The rotations measured in the last camera pictures, by the time of each picture. What is drawn over
 * a camera picture must use the rotation of that very picture: an older one makes windows go along
 * with the head for a moment, a newer one makes them run ahead. Thread safe.
 */
class PoseTrail {
    private val times = LongArray(32); private val quats = Array(32) { Quat() }; private var n = 0
    private val spin = Vec3()

    @Synchronized fun clear() { n = 0; spin.set(0f, 0f, 0f) }

    /** The time of the newest measured picture, 0 when there is none. */
    val newest: Long @Synchronized get() = if (n == 0) 0L else times[(n - 1) and 31]

    /** [jump]: the room was found again, so the difference to the last one is no movement. */
    @Synchronized fun add(ns: Long, q: Quat, jump: Boolean = false) {
        if (n > 0) {
            val p = (n - 1) and 31; val dt = (ns - times[p]) / 1e9f
            if (dt <= 0f) { quats[p].set(q); return }
            if (jump || dt > 0.25f) spin.set(0f, 0f, 0f)
            else {
                val d = quats[p].conjugate(Quat()).mul(q, Quat()); val s = if (d.w < 0f) -2f / dt else 2f / dt
                spin.set(d.x * s, d.y * s, d.z * s)
            }
        }
        times[n and 31] = ns; quats[n and 31].set(q); n++
    }

    /**
     * The rotation at the picture taken at [ns]: the measured one when it is there, between two when it
     * falls between them, or worked out from the last movement while it is still being measured.
     * False when there is none near that time.
     */
    @Synchronized fun at(ns: Long, out: Quat): Boolean {
        if (n == 0) return false
        val last = (n - 1) and 31; val ahead = ns - times[last]
        if (ahead >= 0) {
            if (ahead > 300_000_000L) return false
            Quat.integrate(quats[last], spin.x, spin.y, spin.z, ahead.coerceAtMost(100_000_000L) / 1e9f, out)
            out.normalize(); return true
        }
        for (k in n - 2 downTo maxOf(0, n - 32)) {
            val a = k and 31; val b = (k + 1) and 31
            if (times[a] <= ns) { quats[a].slerp(quats[b], (ns - times[a]).toFloat() / (times[b] - times[a]), out); return true }
        }
        return false
    }
}
