package com.hypermagic.clear

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Several windows around the user, like on a computer. Only the one in use works; the others keep their last picture. */
object Desk {
    const val MOST = 5

    private fun turn(a: Float) = atan2(sin(a), cos(a))

    /** Where the window at [from] makes room for a new one: beside it, left first, away from [others]. [step]: one window and a gap. */
    fun beside(from: Float, others: List<Float>, step: Float): Float {
        val spots = listOf(-1, 1, -2, 2, -3, 3).map { turn(from + it * step) }.filter { abs(turn(it - from)) > 0.8f * step }
        fun room(s: Float) = others.minOfOrNull { abs(turn(it - s)) } ?: 9f
        return spots.firstOrNull { room(it) > 0.8f * step } ?: spots.maxByOrNull(::room) ?: turn(from - step)
    }
    /** The windows became wider or narrower: the others keep their order around the one in use. */
    fun spread(place: Float, around: Float, by: Float) = turn(around + (turn(place - around) * by).coerceIn(-3.1f, 3.1f))

    /** The page to unload when more than [most] are loaded: the one not used for the longest time. [used]: times, the one in use last. */
    fun <T> tooMany(loaded: List<T>, most: Int, used: (T) -> Long): List<T> = loaded.sortedBy(used).take((loaded.size - most).coerceAtLeast(0))

    enum class Said { NEW, CLOSE, CLOSE_ALL }
    fun said(text: String): Said? {
        val t = text.lowercase().replace(Regex("[^\\p{L} ]"), "").trim()
        return when {
            Regex("""\b(new|another|bago|bagong|isa pang)\b.*\b(window|tab|bintana)\b""").containsMatchIn(t) -> Said.NEW
            Regex("""^(close|isara|iclose)\b.*\b(all|lahat|everything|windows)\b""").containsMatchIn(t) -> Said.CLOSE_ALL
            Regex("""^(close|isara|iclose)\b.*\b(window|tab|bintana|this|ito)$""").containsMatchIn(t) -> Said.CLOSE
            else -> null
        }
    }
}
