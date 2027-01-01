package com.hypermagic.clear

import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.exp

/**
 * Windows stand on a cylinder around the user. Someone who lies down looks past its top, or sees them on their
 * side: then the cylinder itself turns with the head while a window is moved, and stays as it was left. GL thread.
 */
class Recline {
    /** Turns the cylinder to where it is in the room. */
    val base = Quat()
    /** The windows are where someone who lies sees them straight. */
    var lying = false; private set
    private var a0 = 0f
    private val goal = Quat()

    /** The head looks far up or down, or rests on its side; once it does, a little less is enough. */
    fun lies(room: Quat, already: Boolean = lying): Boolean {
        val f = room.rotate(Vec3(0f, 0f, -1f)); val r = room.rotate(Vec3(1f, 0f, 0f))
        return abs(asin(f.y.coerceIn(-1f, 1f))) > (if (already) 0.4f else 0.65f) || abs(asin(r.y.coerceIn(-1f, 1f))) > (if (already) 0.45f else 0.7f)
    }

    /** In front of the face at once. */
    fun settle(room: Quat) { lying = lies(room, false); a0 = 0f; if (lying) base.set(room) else base.identity(); goal.set(base) }

    /** While a window is moved. [a]: where the look points on the cylinder now. True when it starts to turn. */
    fun follow(room: Quat, a: Float, dt: Float): Boolean {
        val now = lies(room); val change = now != lying
        // the look keeps its place on the cylinder, so the other windows stay beside the one that is moved
        if (change) {
            lying = now; a0 = a
            if (!now) { val f = room.rotate(Vec3(0f, 0f, -1f)); Quat.fromAxisAngle(0f, 1f, 0f, a0 - atan2(f.x, -f.z), goal) }
        }
        if (lying) room.mul(Quat.fromAxisAngle(0f, 1f, 0f, a0), goal)
        base.slerp(goal, 1f - exp(-dt * 9f), base)
        return change
    }
}
