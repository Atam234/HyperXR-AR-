package com.hypermagic.clear

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** What a hand says. */
enum class Sign { NONE, OTHER, LIKE, OK, PALM, ONE, TWO }

/**
 * Reads hand signs from the 21 points of a hand: [image] x,y pairs (y down, both in the same unit)
 * and [world] x,y,z triples in metres.
 */
object Signs {
    /** The inside of the hand faces the camera; [right]: it is a right hand. */
    fun inside(image: FloatArray, right: Boolean): Boolean {
        val c = (image[10] - image[0]) * (image[35] - image[1]) - (image[11] - image[1]) * (image[34] - image[0])
        return if (right) c < 0f else c > 0f
    }

    fun read(image: FloatArray, world: FloatArray): Sign {
        fun d(a: Int, b: Int): Float {
            val x = world[a * 3] - world[b * 3]; val y = world[a * 3 + 1] - world[b * 3 + 1]; val z = world[a * 3 + 2] - world[b * 3 + 2]
            return sqrt(x * x + y * y + z * z)
        }
        fun x(i: Int) = image[i * 2]
        fun y(i: Int) = image[i * 2 + 1]
        val palm = d(0, 9)
        val size = hypot(x(0) - x(9), y(0) - y(9)).coerceAtLeast(1e-4f)
        /** 1 = a straight finger; [k] is its first joint. */
        fun straight(k: Int) = d(k, k + 3) / (d(k, k + 1) + d(k + 1, k + 2) + d(k + 2, k + 3)).coerceAtLeast(1e-4f)
        fun open(k: Int) = straight(k) > 0.85f && d(0, k + 3) > d(0, k + 1) * 1.1f
        fun shut(k: Int) = d(0, k + 3) < d(0, k + 1) * 1.08f
        val rest = listOf(9, 13, 17)

        // 👍: a fist with the thumb well above everything else
        if (shut(5) && rest.all { shut(it) } && straight(1) > 0.85f) {
            val up = y(2) - y(4); val top = (5..20).minOf { y(it) }
            if (up > 0.75f * abs(x(4) - x(2)) && up > 0.35f * size && top - y(4) > 0.25f * size) return Sign.LIKE
        }
        val others = rest.count { open(it) }
        // 👌: thumb and first finger touch, the others are open and up
        if (others >= 2 && d(4, 8) < 0.38f * palm && d(0, 8) < 0.85f * d(0, 12) && y(0) - y(12) > 0.4f * size) return Sign.OK
        // ☝ and ✌: one or two fingers straight up, the others shut
        if (open(5) && shut(13) && shut(17) && y(5) - y(8) > abs(x(5) - x(8)) * 1.2f) {
            if (shut(9)) return Sign.ONE
            if (open(9) && y(9) - y(12) > abs(x(9) - x(12)) * 1.2f) return Sign.TWO
        }
        // an open hand held up
        if (others == 3 && open(5) && d(4, 8) > 0.6f * palm && y(0) - y(12) > abs(x(0) - x(12)) * 1.2f) return Sign.PALM
        return Sign.OTHER
    }
}

/**
 * Signs over time. A press happens once per 👍 or 👌. ☝ and ✌ scroll, again and again while they are held. The window is only taken hold of on purpose:
 * the inside of an open hand, held still for a second; then it stays with the hand until it is lowered.
 */
class SignLogic {
    var holding = false; private set
    /** How far the open hand is on its way to take hold, 0 to 1. */
    var grip = 0f; private set
    /** What the last look asks for: 1 = next (☝), -1 = back (✌), 0 = nothing. */
    var scroll = 0; private set
    private var finger = Sign.NONE; private var fingerMs = 0f; private var fingerNext = FIRST; private var noFingerMs = 0f
    private var pressMs = -1f; private var awayMs = 1e6f; private var ready = true
    private var palmMs = 0f; private var noPalmMs = 0f; private var px = 0f; private var py = 0f

    /** One look at the hand, [dtMs] after the last one. [sure]: no second look is needed. [x], [y]: where the hand is (radians). True when something should be pressed. */
    fun update(s: Sign, dtMs: Float, sure: Boolean = false, x: Float = 0f, y: Float = 0f): Boolean {
        val press = s == Sign.LIKE || s == Sign.OK
        var fire = false
        if (press) {
            pressMs = if (pressMs < 0f) 0f else pressMs + dtMs; awayMs = 0f
            if (ready && (sure || pressMs > 0f)) { fire = true; ready = false }
        } else { pressMs = -1f; awayMs += dtMs; if (awayMs >= 350f) ready = true }

        scroll = 0
        if (s == Sign.ONE || s == Sign.TWO) {
            noFingerMs = 0f
            if (s != finger) { finger = s; fingerMs = 0f; fingerNext = FIRST } else fingerMs += dtMs
            if (fingerMs >= fingerNext) { scroll = if (s == Sign.ONE) 1 else -1; fingerNext = fingerMs + AGAIN }
        } else {
            noFingerMs += dtMs
            // a look that missed the sign does not start it over; another sign does
            if (press || noFingerMs >= 400f) finger = Sign.NONE
        }

        if (s == Sign.PALM) {
            val still = abs(x - px) < 0.07f && abs(y - py) < 0.07f
            if (holding || palmMs > 0f) palmMs += dtMs else { palmMs = 1f; px = x; py = y }
            if (!still) { px = x; py = y; if (!holding) palmMs = 1f }
            noPalmMs = 0f
            if (palmMs >= HOLD) holding = true
        } else {
            noPalmMs += dtMs
            if (press || noPalmMs >= 400f) { holding = false; palmMs = 0f }
        }
        grip = if (holding) 1f else (palmMs / HOLD).coerceIn(0f, 1f)
        return fire
    }
    private companion object { 
        const val HOLD = 1000f
        /** A hand on its way to 👍 may point for a moment. */
        const val FIRST = 250f
        const val AGAIN = 1800f
    }
}
