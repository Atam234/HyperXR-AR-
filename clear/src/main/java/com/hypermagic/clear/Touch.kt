package com.hypermagic.clear

import com.hyperxr.handtracking.OneEuroFilter
import kotlin.math.abs
import kotlin.math.sqrt

/** How far away a hand is without a depth sensor: the nearer it is, the larger it is in the picture. */
object HandDepth {
    /**
     * Metres, or 0 when it cannot be told. [image]: x, y of the 21 points in widths of the picture;
     * [world]: x, y, z in metres, turned like the picture; [tan]: half the width of the picture as a tangent.
     */
    fun metres(image: FloatArray, world: FloatArray, tan: Float): Float {
        val i = spread(image, 2); val w = spread(world, 3)
        return if (i < 0.005f || w < 0.005f) 0f else w / (i * 2 * tan)
    }
    private fun spread(p: FloatArray, step: Int): Float {
        val n = p.size / step; var mx = 0f; var my = 0f
        for (k in 0 until n) { mx += p[k * step] / n; my += p[k * step + 1] / n }
        var s = 0f
        for (k in 0 until n) { val x = p[k * step] - mx; val y = p[k * step + 1] - my; s += (x * x + y * y) / n }
        return sqrt(s)
    }
    /** Hands of the user: not a face or a hand across the room. */
    val REACH = 0.12f..0.95f
}

/**
 * The finger as a mouse: it points, thumb and finger together press, and held together and moved up or
 * down they scroll. The place counts from before the fingers closed, since closing them moves the
 * fingertip, and a hand that comes in with its fingers closed does nothing until they were open once.
 */
class AirTouch {
    enum class Act { NONE, PRESS, DOWN, UP }

    /** A finger points at [a], [y] (like [Area]). */
    var pointing = false; private set
    var a = 0f; private set
    var y = 0f; private set
    /** Thumb and finger are together. */
    var closed = false; private set

    private val fa = OneEuroFilter(1.5f, 6f); private val fy = OneEuroFilter(1.5f, 6f)
    private var open = 0; private var looks = 0; private var least = 1f; private var closedMs = 0f; private var gone = 0f
    private var openA = 0f; private var openY = 0f; private var from = 0f; private var scrolled = false; private var pressed = false

    fun reset() { pointing = false; closed = false; open = 0; gone = 0f; fa.reset(); fy.reset() }

    /** One look at the hand, [dtMs] after the last. [world]: its points in metres, null = no hand. [ra], [ry]: where the fingertip is. */
    fun update(world: FloatArray?, ra: Float, ry: Float, dtMs: Float): Act {
        if (world == null || curled(world)) {
            // one missed look is no reason to let go; a hand that leaves presses nothing
            gone += dtMs; if (gone > 350f) reset()
            return Act.NONE
        }
        gone = 0f
        val gap = gap(world); val x = fa.filter(ra, dtMs / 1000f); val h = fy.filter(ry, dtMs / 1000f)
        if (!closed) {
            pointing = true
            if (gap >= CLOSE || open < 1) {
                if (gap > OPEN) { open++; openA = x; openY = h }
                a = x; y = h
                return Act.NONE
            }
            closed = true; looks = 1; least = gap; closedMs = 0f; from = h; scrolled = false; pressed = false
            a = openA; y = openY
            return Act.NONE
        }
        if (gap < OPEN) {
            looks++; least = minOf(least, gap); closedMs += dtMs
            val d = h - from
            // it was lost and found elsewhere, or only passes by
            if (abs(d) > LEAP || pressed) { scrolled = true; from = h; return Act.NONE }
            // held where it is: no need to wait until the fingers open
            if (!scrolled && closedMs >= HELD && looks > 2 && abs(d) < DRAG / 2) { pressed = true; return Act.PRESS }
            if (abs(d) > if (scrolled) AGAIN else DRAG) { scrolled = true; from = h; return if (d > 0) Act.DOWN else Act.UP }
            return Act.NONE
        }
        closed = false; open = 1; openA = x; openY = h
        val act = if (!scrolled && !pressed && (looks > 1 || least < SURE)) Act.PRESS else Act.NONE
        if (act == Act.NONE) { a = x; y = h }
        return act
    }

    companion object {
        // of the length of the palm
        private const val CLOSE = 0.38f; private const val OPEN = 0.55f; private const val SURE = 0.3f
        private const val DRAG = 0.09f; private const val LEAP = 0.4f; private const val HELD = 600f; private const val AGAIN = 0.2f

        private fun d(w: FloatArray, p: Int, q: Int): Float {
            val x = w[p * 3] - w[q * 3]; val y = w[p * 3 + 1] - w[q * 3 + 1]; val z = w[p * 3 + 2] - w[q * 3 + 2]
            return sqrt(x * x + y * y + z * z)
        }
        /** Between the tips of thumb and finger, in lengths of the palm: the same for every hand and distance. */
        fun gap(w: FloatArray) = d(w, 4, 8) / d(w, 0, 9).coerceAtLeast(1e-4f)
        /** The finger is folded into the hand: a fist has its thumb at the finger too, and is no pinch. */
        fun curled(w: FloatArray) = d(w, 0, 8) < d(w, 0, 6) * 0.9f
    }
}
