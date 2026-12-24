package com.hypermagic.clear

import kotlin.math.abs
import kotlin.math.sqrt

/** Reads the 21 points of a hand: [image] x,y pairs (y down, both in the same unit) and [world] x,y,z triples in metres. */
object Signs {
    /** The inside of the hand faces the camera; [right]: it is a right hand. */
    fun inside(image: FloatArray, right: Boolean): Boolean {
        val c = (image[10] - image[0]) * (image[35] - image[1]) - (image[11] - image[1]) * (image[34] - image[0])
        return if (right) c < 0f else c > 0f
    }

    /** An open hand held up. */
    fun palm(image: FloatArray, world: FloatArray): Boolean {
        fun d(a: Int, b: Int): Float {
            val x = world[a * 3] - world[b * 3]; val y = world[a * 3 + 1] - world[b * 3 + 1]; val z = world[a * 3 + 2] - world[b * 3 + 2]
            return sqrt(x * x + y * y + z * z)
        }
        fun open(k: Int) = d(k, k + 3) / (d(k, k + 1) + d(k + 1, k + 2) + d(k + 2, k + 3)).coerceAtLeast(1e-4f) > 0.85f && d(0, k + 3) > d(0, k + 1) * 1.1f
        return listOf(5, 9, 13, 17).all { open(it) } && d(4, 8) > 0.6f * d(0, 9) && image[1] - image[25] > abs(image[0] - image[24]) * 1.2f
    }
}

/** Takes hold of the window when an open hand is held still for a moment; then it stays with the hand until it is lowered. */
class PalmLogic {
    var holding = false; private set
    /** How far the open hand is on its way to take hold, 0 to 1. */
    var grip = 0f; private set
    private var palmMs = 0f; private var noPalmMs = 0f; private var px = 0f; private var py = 0f

    /** One look at the hand, [dtMs] after the last one. [x], [y]: where the hand is (radians). */
    fun update(open: Boolean, dtMs: Float, x: Float = 0f, y: Float = 0f) {
        if (open) {
            val still = abs(x - px) < 0.07f && abs(y - py) < 0.07f
            if (holding || palmMs > 0f) palmMs += dtMs else { palmMs = 1f; px = x; py = y }
            if (!still) { px = x; py = y; if (!holding) palmMs = 1f }
            noPalmMs = 0f
            if (palmMs >= HOLD) holding = true
        } else {
            noPalmMs += dtMs
            if (noPalmMs >= 700f) { holding = false; palmMs = 0f }
        }
        grip = if (holding) 1f else (palmMs / HOLD).coerceIn(0f, 1f)
    }
    private companion object { const val HOLD = 500f }
}
