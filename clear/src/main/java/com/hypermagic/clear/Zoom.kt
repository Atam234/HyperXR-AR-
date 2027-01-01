package com.hypermagic.clear

import kotlin.math.abs
import kotlin.math.sign

/**
 * Magnifies what is in the window, not the window: a part of the page or video fills all of it. The
 * part moves towards the edge that is looked at. [u] and [v] are its middle; all from 0 to 1.
 */
class Zoom {
    @Volatile var times = 1f; private set
    var u = 0.5f; private set
    var v = 0.5f; private set

    fun next() { times = STEPS.firstOrNull { it > times + 0.01f } ?: 1f }
    fun set(t: Float) { times = t.coerceIn(1f, STEPS.last()) }
    /** What was said with the word "zoom" in it; false when it is about something else. */
    fun said(text: String): Boolean {
        val t = text.lowercase()
        if ("zoom" !in t) return false
        val n = Regex("""\d+(?:[.,]\d+)?""").find(t)?.value?.replace(',', '.')?.toFloatOrNull()
            ?: WORDS.entries.firstOrNull { Regex("\\b${it.key}\\b").containsMatchIn(t) }?.value
        val less = Regex("""\b(out|less|liitan|bawasan)\b""").containsMatchIn(t)
        when {
            Regex("""\b(off|normal|reset|stop|alisin|tanggalin)\b""").containsMatchIn(t) -> set(1f)
            n != null && !less -> set(n)
            less -> set(STEPS.lastOrNull { it < times - 0.01f } ?: 1f)
            else -> set(STEPS.firstOrNull { it > times + 0.01f } ?: STEPS.last())
        }
        return true
    }
    /** The look is at [x], [y] of the window; null = elsewhere. */
    fun look(x: Float?, y: Float?, dt: Float) {
        if (x != null && y != null && times > 1f) { u += push(x) * dt / times; v += push(y) * dt / times }
        val r = 0.5f / times
        u = u.coerceIn(r, 1f - r); v = v.coerceIn(r, 1f - r)
    }
    /** From a place in the window to the place in the page. */
    fun pageU(x: Float) = u + (x - 0.5f) / times
    fun pageV(y: Float) = v + (y - 0.5f) / times

    private fun push(x: Float): Float { val d = x - 0.5f; return if (abs(d) < REST) 0f else sign(d) * ((abs(d) - REST) / (0.5f - REST)) * 0.9f }

    val label get() = "Zoom " + (if (times % 1f == 0f) times.toInt().toString() else times.toString()) + "×"

    companion object {
        val STEPS = listOf(1f, 1.5f, 2f, 3f, 4f, 5f)
        /** Looking this near the middle of the window moves nothing. */
        private const val REST = 0.3f
        private val WORDS = mapOf("two" to 2f, "three" to 3f, "four" to 4f, "five" to 5f, "dalawa" to 2f, "dalawang" to 2f, "tatlo" to 3f, "tatlong" to 3f, "apat" to 4f, "lima" to 5f, "limang" to 5f)
    }
}
