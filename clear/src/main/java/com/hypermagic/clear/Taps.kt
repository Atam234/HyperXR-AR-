package com.hypermagic.clear

import android.view.KeyEvent

/** What a button of a headset or remote does here. */
enum class Tap { PRESS, DOWN, UP, MIC, MOVE }

/**
 * Turns the codes of earphones into signals: "TAP" once, "TAPx2", "TAPx3", "TAP_HOLD", "NEXT", ...
 * [later] runs something after some ms, [emit] gets each finished signal.
 */
class TapReader(private val later: (Long, () -> Unit) -> Unit, private val emit: (String) -> Unit) {
    private var count = 0; private var down = false; private var turn = 0; private var last = -1000L

    fun down(name: String, now: Long) {
        // some earphones send two codes for one tap
        if (now - last < 120) return
        last = now
        if (name != "TAP") { flush(); emit(name); return }
        count++; down = true
        val t = ++turn
        if (count >= 3) { flush(); return }
        later(HOLD) { if (t == turn && down) { count = 0; down = false; turn++; emit("TAP_HOLD") } }
    }
    fun up(name: String) {
        if (name != "TAP" || !down) return
        down = false
        val t = turn
        later(AGAIN) { if (t == turn) flush() }
    }
    private fun flush() { val n = count; count = 0; down = false; turn++; if (n > 0) emit(if (n == 1) "TAP" else "TAPx$n") }

    companion object {
        /** A second tap comes within this time (ms); a longer one is a hold. */
        const val AGAIN = 420L; const val HOLD = 700L

        /** One name for the codes that earphones use in turn for the same tap. */
        fun name(code: Int): String? = when (code) {
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> "TAP"
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "NEXT"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> "PREVIOUS"
            KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST -> "VOICE"
            else -> null
        }

        /** Before the user has shown the left and right side. */
        val USUAL = mapOf("TAP" to Tap.PRESS, "TAPx2" to Tap.DOWN, "TAPx3" to Tap.UP, "TAP_HOLD" to Tap.MIC, "VOICE" to Tap.MIC, "NEXT" to Tap.DOWN, "PREVIOUS" to Tap.UP, "VOLUME_UP" to Tap.PRESS)

        /**
         * What each signal does once the user has shown them (null = nothing arrived). Pressing comes first:
         * when both sides send the same, the phone cannot know the side.
         */
        fun learn(leftOnce: String?, leftTwice: String?, leftHold: String?, rightOnce: String?, rightHold: String? = null): Map<String, Tap> {
            val m = LinkedHashMap<String, Tap>()
            rightOnce?.let { m[it] = Tap.PRESS }
            leftOnce?.let { m.putIfAbsent(it, Tap.UP) }; leftTwice?.let { m.putIfAbsent(it, Tap.DOWN) }; leftHold?.let { m.putIfAbsent(it, Tap.MIC) }; rightHold?.let { m.putIfAbsent(it, Tap.MOVE) }
            return m
        }
        /**
         * What holding does when the side is not known: it takes hold of the window that is looked at, but
         * speaks while there is something to type into. [apart]: the right side has shown its own hold.
         */
        fun hold(apart: Boolean, typing: Boolean, onWindow: Boolean) = if (!apart && !typing && onWindow) Tap.MOVE else Tap.MIC
        fun write(m: Map<String, Tap>) = m.entries.joinToString(";") { it.key + "=" + it.value }
        fun read(s: String): Map<String, Tap> = s.split(';').mapNotNull { p -> val k = p.substringBefore('='); Tap.entries.firstOrNull { it.name == p.substringAfter('=', "") }?.let { k to it } }.toMap()
    }
}
