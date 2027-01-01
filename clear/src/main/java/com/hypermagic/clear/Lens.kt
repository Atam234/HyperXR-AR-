package com.hypermagic.clear

import kotlin.math.abs

/**
 * What one lens of the headset does: a point on the screen [t] (distance from the lens centre over
 * the screen-to-lens distance) is seen at the tangent t·(1 + k1·t² + k2·t⁴). Drawing needs the
 * opposite: where on the screen a direction goes. The vertex shader runs the same steps.
 */
class Lens(val k1: Float, val k2: Float, val screenToLensMm: Float) {
    fun seen(t: Float): Float { val r = t * t; return t * (1f + k1 * r + k2 * r * r) }

    fun screen(tan: Float): Float {
        val a = abs(tan)
        var t = a / (1f + k1 * a)
        repeat(STEPS) {
            val r = t * t
            t -= (t * (1f + k1 * r + k2 * r * r) - a) / (1f + 3f * k1 * r + 5f * k2 * r * r)
        }
        return if (tan < 0) -t else t
    }

    companion object { const val STEPS = 7 }
}

/** A curved panel around the user: [yaw] of its centre (right is positive), [width] in radians, [top] and [bottom] as tangents. */
class Area(@JvmField var yaw: Float = 0f, @JvmField var width: Float = 1f, @JvmField var top: Float = 0.3f, @JvmField var bottom: Float = -0.3f) {
    fun u(a: Float) = 0.5f + (a - yaw) / width
    fun v(y: Float) = (top - y) / (top - bottom)
    fun near(a: Float, y: Float, by: Float) = a in yaw - width / 2 - by..yaw + width / 2 + by && y in bottom - by..top + by
    fun contains(a: Float, y: Float) = u(a) in 0f..1f && v(y) in 0f..1f
}

/**
 * How wide (radians) a window is. While the camera is on, it never covers more than about two thirds
 * of the camera's picture ([camTan]: half its width; [byHeight]: the width at which a window is as tall
 * as the picture), so the room stays in sight on every side, also while watching. With the camera off
 * it can be as large as a cinema.
 */
fun windowWidth(camera: Boolean, watching: Boolean, home: Boolean, size: Float, camTan: Float, byHeight: Float): Float {
    if (!camera) return (if (watching) 1.45f else if (home) 1f else 1.2f) * size
    val most = minOf(2 * kotlin.math.atan(camTan) * 0.72f, byHeight * 0.72f).coerceAtLeast(0.7f)
    return minOf((if (home) 0.9f else 0.95f) * size, most)
}

/**
 * What a tap presses: the thing that was looked at just before it. Raising a hand to tap moves
 * the head a little, and the tap takes a moment to arrive; without this the press would miss.
 */
class Aim {
    var key: String? = null; private set
    var a = 0f; private set
    var y = 0f; private set
    private var next: String? = null; private var na = 0f; private var ny = 0f; private var ms = 0f; private var away = 0f

    /** [key]: the button looked at, or a surface where the exact point counts ([reach] > 0); null = nothing. */
    fun update(key: String?, a: Float, y: Float, reach: Float, hand: Boolean, dtMs: Float) {
        val moved = reach > 0f && (abs(a - na) > reach || abs(y - ny) > reach)
        if (key != next || moved) { next = key; na = a; ny = y; ms = 0f } else ms += dtMs
        if (key != null && ms >= if (hand) 600f else 150f) { this.key = key; this.a = na; this.y = ny; away = 0f }
        else if (key == null && !hand) { away += dtMs; if (away > 1500f) this.key = null }
    }
    fun clear() { key = null; next = null; ms = 0f; away = 0f }
}

/**
 * The phone is put into the headset after Start: until the head is still for a moment the window stays in
 * front of the face. Someone may lie down, but a phone that looks down still lies on a table.
 */
class Placing {
    var done = false; private set
    private var stillMs = 0f; private var totalMs = 0f
    private var pitch = 0f; private var yaw = 0f

    /** [yaw], [pitch] and [roll] of the head in radians; true once, when the window should be put down. */
    fun update(yaw: Float, pitch: Float, roll: Float, dtMs: Float): Boolean {
        if (done) return false
        totalMs += dtMs
        var turn = abs(yaw - this.yaw); if (turn > Math.PI) turn = 2 * Math.PI.toFloat() - turn
        val lies = pitch > 0.6f || abs(roll) > 0.45f
        if (pitch < -0.6f || turn > 0.06f || abs(pitch - this.pitch) > 0.06f) { this.yaw = yaw; this.pitch = pitch; stillMs = 0f }
        else stillMs += dtMs
        if (stillMs < (if (lies) 3000f else 1200f) && totalMs < 20_000f) return false
        done = true
        return true
    }
}
