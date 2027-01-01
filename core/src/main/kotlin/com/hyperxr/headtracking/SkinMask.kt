package com.hyperxr.headtracking

/**
 * Where a hand may be in a small camera picture, by the colour of skin: cheap enough for every picture.
 * On a bare wall a hand carries nearly all the detail there is, and head tracking would follow it.
 */
class SkinMask {
    private val raw = ByteArray(W * H)
    private val lows = FloatArray(8) { 1f }; private var slot = 0; private var slotAt = 0L
    /** Share of the picture that looks like skin, 0 to 1. */
    @Volatile var share = 0f; private set
    /** The room itself has the colour of skin (wood, warm light): then the colour says nothing. */
    @Volatile var useless = false; private set

    /**
     * [skin] tells whether the place (x, y from 0 to 1) has the colour of skin. Returns the cells to leave
     * out, a little larger than the hand, or null when there is nothing to leave out.
     */
    inline fun look(ns: Long, skin: (Float, Float) -> Boolean): ByteArray? {
        for (y in 0 until H) for (x in 0 until W) put(x, y, (if (skin((x + 0.3f) / W, (y + 0.3f) / H)) 1 else 0) + if (skin((x + 0.7f) / W, (y + 0.7f) / H)) 1 else 0)
        return finish(ns)
    }
    @PublishedApi internal fun put(x: Int, y: Int, n: Int) { raw[y * W + x] = if (n > 0) 1 else 0 }
    @PublishedApi internal fun finish(ns: Long): ByteArray? {
        share = raw.count { it > 0 }.toFloat() / raw.size
        // hands come and go; what is there for eight seconds on end is the room
        if (slotAt == 0L) slotAt = ns
        if (ns - slotAt > 1_000_000_000L) { slotAt = ns; slot = (slot + 1) and 7; lows[slot] = share } else lows[slot] = minOf(lows[slot], share)
        useless = lows.all { it > 0.25f && it < 0.999f }
        if (share < 0.01f || useless) return null
        val out = ByteArray(W * H)
        for (y in 0 until H) for (x in 0 until W) if (raw[y * W + x] > 0)
            for (j in maxOf(0, y - 1)..minOf(H - 1, y + 1)) for (i in maxOf(0, x - 1)..minOf(W - 1, x + 1)) out[j * W + i] = 1
        return out
    }

    companion object {
        const val W = 40; const val H = 30
        /** Skin of any tone is redder than it is blue; [cr] and [cb] are the colour parts of a camera picture. */
        fun skin(y: Int, cb: Int, cr: Int) = y > 40 && cr > 136 && cr - cb > 16
    }
}
