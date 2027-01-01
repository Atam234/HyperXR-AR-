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
 * The pinch: thumb and finger together press where the finger points, and held together and moved up or
 * down they scroll. The place counts from before the fingers closed, since closing them moves the
 * fingertip, and a hand that comes in with its fingers closed does nothing until they were open once.
 */
class AirTouch {
    enum class Act { NONE, PRESS, DOWN, UP }

    /** A finger points at [a], [y] (like [Area]). */
    var pointing = false; private set
    var a = 0f; private set
    var y = 0f; private set
    /** One finger is stretched out, see [Touchscreen]. */
    var one = false; private set
    /** Thumb and finger are together. */
    var closed = false; private set

    /** Since the last press: fingers that tremble at the edge of a pinch press once. */
    private var since = 9999f

    private val fa = OneEuroFilter(1.5f, 6f); private val fy = OneEuroFilter(1.5f, 6f)
    private var open = 0; private var looks = 0; private var least = 1f; private var closedMs = 0f; private var gone = 0f
    private var openA = 0f; private var openY = 0f; private var from = 0f; private var scrolled = false; private var pressed = false

    /** Since one finger was stretched out alone. It hides the thumb, which then seems to touch it: no pinch comes from there. */
    private var oneAgo = 9999f; private var hidden = false

    fun reset() { pointing = false; hidden = false; oneAgo = 9999f; closed = false; open = 0; gone = 0f; one = false; fa.reset(); fy.reset() }

    /** One look at the hand, [dtMs] after the last. [world]: its points in metres, null = no hand. [ra], [ry]: where the fingertip is. */
    fun update(world: FloatArray?, ra: Float, ry: Float, dtMs: Float): Act {
        since += dtMs
        val act = look(world, ra, ry, dtMs)
        if (act != Act.PRESS) return act
        val again = since < 700f; since = 0f
        return if (again) Act.NONE else act
    }
    private fun look(world: FloatArray?, ra: Float, ry: Float, dtMs: Float): Act {
        if (world == null || curled(world)) {
            // one missed look is no reason to let go; a hand that leaves presses nothing
            gone += dtMs; if (gone > 350f) reset()
            return Act.NONE
        }
        gone = 0f; one = pointed(world, one); oneAgo = if (one) 0f else oneAgo + dtMs
        val gap = gap(world); val x = fa.filter(ra, dtMs / 1000f); val h = fy.filter(ry, dtMs / 1000f)
        if (!closed) {
            pointing = true
            if (gap < CLOSE && oneAgo < 500f) hidden = true else if (gap > OPEN) hidden = false
            if (gap >= CLOSE || open < 1 || hidden) {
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
        /** One finger is stretched, the others are not; [was]: it was just now, so a doubtful look does not end it. */
        fun pointed(w: FloatArray, was: Boolean = false): Boolean {
            fun out(k: Int) = d(w, 0, k + 3) / d(w, 0, k + 1)
            val i = out(5); val by = if (was) 0.06f else 0.13f
            return i > (if (was) 1.05f else 1.12f) && out(9) < i - by && out(13) < i - by && out(17) < i - by * 0.7f
        }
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

/**
 * One stretched finger, used like on a touch screen: a tap presses, a quick stroke up or down scrolls.
 * Pointing alone never presses, however long. A tap is the tip leaving the place where it was held and
 * coming straight back, whether the finger bends or the whole hand moves; it counts where the tip was held.
 */
class Touchscreen {
    /** Where the tap was meant. */
    var a = 0f; private set
    var y = 0f; private set
    private class At(val t: Float, val a: Float, val y: Float)
    private val trail = ArrayDeque<At>()
    private var clock = 0f; private var lost = 0f; private var held = false; private var leftAt = 0f; private var far = 0f; private var outMs = 0f
    private var pressAt = -9999f; private var last = 0; private var lastAt = -9999f

    fun reset() { trail.clear(); held = false; lost = 0f }

    /** [finger]: one is stretched out, its tip at [x], [h]; [page]: over something that scrolls. */
    fun update(finger: Boolean, x: Float, h: Float, page: Boolean, dtMs: Float): AirTouch.Act {
        clock += dtMs
        // bending the finger for a tap may look like a fist for a moment
        if (!finger) { lost += dtMs; if (lost > 400f) reset(); return AirTouch.Act.NONE }
        lost = 0f
        trail.addLast(At(clock, x, h)); while (clock - trail.first().t > SWIPE_MS) trail.removeFirst()
        if (page && held) {
            val from = trail.firstOrNull { abs(h - it.y) > SWIPE && abs(x - it.a) < 0.6f * abs(h - it.y) }
            if (from != null) {
                val way = if (h > from.y) 1 else -1
                trail.clear(); held = false
                // the finger goes back for the next stroke
                if (clock - lastAt < if (way == last) 350f else 900f) return AirTouch.Act.NONE
                last = way; lastAt = clock
                return if (way > 0) AirTouch.Act.DOWN else AirTouch.Act.UP
            }
        }
        // from the place a moment ago, which a slow phone may have seen only once since
        val since = trail.indexOfLast { clock - it.t >= HOLD }
        val still = since >= 0 && (since until trail.size).all { abs(trail[it].a - x) < STILL && abs(trail[it].y - h) < STILL }
        val away = if (held) maxOf(abs(x - a), abs(h - y)) else 0f
        if (held && far > TAP && away < maxOf(STILL, far * 0.35f)) {
            val tap = outMs > 60f && clock - leftAt < TAP_MS && clock - pressAt > 350f && clock - lastAt > 700f
            far = 0f; outMs = 0f; leftAt = clock
            if (tap) { pressAt = clock; return AirTouch.Act.PRESS }
        } else if (held && away > STILL) {
            far = maxOf(far, away); if (away > TAP * 0.7f) outMs += dtMs
            if (clock - leftAt > TAP_MS || far > SWIPE * 1.2f) held = false
        } else if (held) leftAt = clock
        if (still && (!held || far == 0f || clock - leftAt > 300f)) {
            // the place a moment ago: a tap may just have begun. The way there is no stroke either
            a = trail[since].a; y = trail[since].y
            if (!held) repeat(since) { trail.removeFirst() }
            held = true; far = 0f; outMs = 0f; leftAt = clock
        }
        return AirTouch.Act.NONE
    }

    companion object {
        // milliseconds and radians
        private const val HOLD = 110f; private const val STILL = 0.022f; private const val TAP = 0.045f; private const val TAP_MS = 750f
        private const val SWIPE = 0.13f; private const val SWIPE_MS = 500f
    }
}

/**
 * Follows the fingertip in every picture of the camera. Finding the hand takes several pictures' time, so
 * its answer is about the past: from there the tip is followed by its look through the pictures since.
 */
class TipTrack {
    private class Pic(var px: ByteArray, var t: Long)
    private var w = 0; private var h = 0
    private val pics = Array(24) { Pic(ByteArray(0), 0L) }; private var n = 0
    private val look = IntArray(SIDE * SIDE); private var has = false
    private var cx = 0; private var cy = 0; private var ox = 0; private var oy = 0; private var bx = 0f; private var by = 0f; private var vx = 0; private var vy = 0
    /** How far the hand went since it was last found, in pixels. */
    @Volatile var dx = 0f; private set
    @Volatile var dy = 0f; private set

    @Synchronized fun stop() { has = false; dx = 0f; dy = 0f }

    /** A new picture, taken at [t]; [fill] writes its brightness. Returns whether a tip is followed. */
    @Synchronized fun picture(w: Int, h: Int, t: Long, fill: (ByteArray) -> Unit): Boolean {
        if (w != this.w || h != this.h) { this.w = w; this.h = h; n = 0; has = false }
        val p = pics[n % pics.size]; if (p.px.size != w * h) p.px = ByteArray(w * h)
        fill(p.px); p.t = t; n++
        if (has) follow(p.px)
        return has
    }

    /** The hand was found in the picture taken at [t], its fingertip at [x], [y], the joint before it at [jx], [jy]. */
    @Synchronized fun found(t: Long, x: Float, y: Float, jx: Float, jy: Float) {
        has = false; dx = 0f; dy = 0f
        val first = (maxOf(0, n - pics.size) until n).firstOrNull { pics[it % pics.size].t == t } ?: return
        cx = (x + (jx - x) * SH).toInt(); cy = (y + (jy - y) * SH).toInt(); ox = cx; oy = cy; vx = 0; vy = 0
        if (!inside(cx, cy)) return
        val px = pics[first % pics.size].px; var m = 0
        for (j in 0 until SIDE) for (i in 0 until SIDE) { val v = px[(cy - R + j) * w + cx - R + i].toInt() and 255; look[j * SIDE + i] = v; m += v }
        m /= look.size; for (i in look.indices) look[i] -= m
        has = true
        for (k in first + 1 until n) follow(pics[k % pics.size].px)
    }

    private fun inside(x: Int, y: Int) = x >= R && y >= R && x < w - R && y < h - R

    private fun differs(px: ByteArray, x: Int, y: Int, best: Int): Int {
        if (!inside(x, y)) return Int.MAX_VALUE
        var m = 0; var o = (y - R) * w + x - R
        for (j in 0 until SIDE) { for (i in 0 until SIDE) m += px[o + i].toInt() and 255; o += w }
        m /= look.size; o = (y - R) * w + x - R; var s = 0
        for (j in 0 until SIDE) { for (i in 0 until SIDE) s += abs((px[o + i].toInt() and 255) - m - look[j * SIDE + i]); o += w; if (s >= best) return s }
        return s
    }

    private fun follow(px: ByteArray) {
        val gx = cx + vx; val gy = cy + vy; var best = Int.MAX_VALUE; var mx = cx; var my = cy
        fun test(x: Int, y: Int) { val s = differs(px, x, y, best).let { if (it == Int.MAX_VALUE) it else it + PEN * maxOf(abs(x - gx), abs(y - gy)) }; if (s < best) { best = s; mx = x; my = y } }
        test(cx, cy); test(gx, gy)
        for (j in -REACH..REACH step 3) for (i in -REACH..REACH step 3) test(gx + i, gy + j)
        val qx = mx; val qy = my
        for (j in -2..2) for (i in -2..2) test(qx + i, qy + j)
        // nothing there looks like it: stay until the hand is found again
        if (best > look.size * 30) { vx = 0; vy = 0; return }
        vx = (mx - cx).coerceIn(-10, 10); vy = (my - cy).coerceIn(-10, 10); cx = mx; cy = my
        dx = (cx - ox).toFloat(); dy = (cy - oy).toFloat()
    }

    companion object { private const val SH = 0.35f; private const val PEN = 60; private const val R = 9; private const val SIDE = 2 * R + 1; private const val REACH = 15 }
}
