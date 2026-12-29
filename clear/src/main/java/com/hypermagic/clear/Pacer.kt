package com.hypermagic.clear

/**
 * Even steps on the screen. Camera pictures are taken evenly but arrive and are drawn a little early or
 * late each time, which shows as stutter. Each one is shown the same time after it was taken: long
 * enough for nearly all of them to be ready. Times in ns.
 */
class Pacer {
    private val late = LongArray(32); private val sorted = LongArray(32); private var n = 0
    private var wait = 0L; private var lastStamp = 0L; private var lastShown = 0L; private var lastNow = 0L
    /** For the report: steps so far, those off by more than 8 ms, and how many would have been without this. */
    var steps = 0; private set
    var uneven = 0; private set
    var unevenBefore = 0; private set

    /** When to show the picture taken at [stamp] that is ready at [now]; 0 = the same picture again, or no camera. */
    fun at(stamp: Long, now: Long): Long {
        if (stamp == 0L || stamp == lastStamp) return 0L
        val l = now - stamp
        if (n > 0 && (stamp < lastStamp || stamp - lastStamp > 500_000_000L)) n = 0
        late[n and 31] = l; n++
        val k = minOf(n, 32); System.arraycopy(late, 0, sorted, 0, k); sorted.fill(Long.MAX_VALUE, k); sorted.sort()
        val want = sorted[(k * 9 / 10).coerceAtMost(k - 1)] + 2_000_000L
        wait = if (n == 1) want else wait + (want - wait).coerceIn(-300_000L, if (n < 32) 5_000_000L else 600_000L)
        // never hold a picture back for more than about one step of the screen
        val shown = (stamp + wait).coerceIn(now, now + 20_000_000L)
        if (n > 1) {
            val step = stamp - lastStamp; steps++
            if (kotlin.math.abs(shown - lastShown - step) > OFF) uneven++
            if (kotlin.math.abs(now - lastNow - step) > OFF) unevenBefore++
        }
        lastStamp = stamp; lastShown = shown; lastNow = now
        return shown
    }
    private companion object { const val OFF = 8_000_000L }
}

/**
 * Tells when to draw: once a camera picture is there and its own rotation is measured. The two come from
 * different threads in either order. A rotation that comes too late belongs to a picture already drawn
 * and must not count for the next one. Times in ms.
 */
class Meet {
    private var waiting = false; private var turn = 0; private var measured = -1000L

    /** A picture came: true = draw now, false = wait for [rotation], or call [late] with [ticket] after [LONGEST]. */
    @Synchronized fun picture(now: Long): Boolean { turn++; waiting = now - measured > SAME; measured = -1000L; return !waiting }
    @get:Synchronized val ticket get() = turn
    /** A rotation was measured: true = draw now. */
    @Synchronized fun rotation(now: Long): Boolean { val w = waiting; waiting = false; measured = if (w) -1000L else now; return w }
    /** True = the rotation of that picture never came; draw without it. */
    @Synchronized fun late(t: Int): Boolean { val w = waiting && t == turn; if (w) waiting = false; return w }

    companion object { const val LONGEST = 28L; const val SAME = 4L }
}

/**
 * Which moment to show while the camera only measures the head and is not seen itself. Its rotations come
 * 30 times a second, some early and some late; showing the newest one moves the view in uneven steps.
 * This is a clock that runs evenly a little behind the camera, so each frame gets the rotation of its own
 * moment. Times in ns.
 */
class Behind {
    @Volatile private var lag = 0L; private var n = 0
    /** The picture taken at [stamp] was measured at [now]. */
    fun measured(stamp: Long, now: Long) {
        val l = now - stamp
        if (n == 0 || kotlin.math.abs(l - lag) > 400_000_000L) { lag = l; n = 1; return }
        lag += (l - lag) / minOf(++n, 30)
    }
    /** The time, in the clock of the camera, of what to show at [now]; 0 = not known yet. */
    fun moment(now: Long) = if (lag == 0L) 0L else now - lag - MORE
    private companion object { const val MORE = 8_000_000L }
}
