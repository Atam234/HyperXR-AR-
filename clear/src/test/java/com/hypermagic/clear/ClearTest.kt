package com.hypermagic.clear

import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3
import com.hyperxr.viewers.ViewerCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClearTest {
    @Test fun everyLensIsUndone() {
        for (v in ViewerCatalog.all) { val l = Lens(v.k1, v.k2, v.screenToLensMm)
            for (i in -30..30) { val t = i / 10f; assertEquals("${v.id} $t", t, l.seen(l.screen(t)), 0.002f) } }
    }

    @Test fun areaFindsThePlaceLookedAt() {
        val a = Area(0.2f, 1f, 0.5f, -0.3f)
        assertEquals(0.5f, a.u(0.2f), 1e-5f); assertEquals(0f, a.v(0.5f), 1e-5f); assertEquals(1f, a.v(-0.3f), 1e-5f)
        assertTrue(a.contains(0.6f, 0f)); assertFalse(a.contains(0.8f, 0f)); assertFalse(a.contains(0f, 0.6f))
    }

    @Test fun aSignPressesWhatWasLookedAtBeforeTheHandCameUp() {
        val m = Aim()
        repeat(15) { m.update("youtube", 0f, 0f, 0f, false, 16f) }; assertEquals("youtube", m.key)
        // the hand comes up and the look slips to the next button for a moment
        repeat(20) { m.update("google", 0.1f, 0f, 0f, true, 16f) }; assertEquals("youtube", m.key)
        repeat(60) { m.update(null, 0.3f, 0f, 0f, true, 16f) }; assertEquals("youtube", m.key)
        // looking at another button on purpose, with the hand still up
        repeat(45) { m.update("google", 0.1f, 0f, 0f, true, 16f) }; assertEquals("google", m.key)
        repeat(120) { m.update(null, 0.3f, 0f, 0f, false, 16f) }; assertEquals(null, m.key)
        // on a page the exact point counts
        repeat(15) { m.update("page", 0.2f, 0.1f, 0.03f, false, 16f) }
        repeat(20) { m.update("page", 0.26f, 0.02f, 0.03f, true, 16f) }
        assertEquals(0.2f, m.a, 1e-4f); assertEquals(0.1f, m.y, 1e-4f)
    }

    @Test fun theWindowIsPutDownWhenTheHeadsetIsOn() {
        val p = Placing()
        repeat(200) { assertFalse(p.update(it * 0.05f, -1.4f, 0f, 16f)) }   // lying on the table, picked up
        var n = 0; while (!p.update(1f, 0f, 0f, 16f)) n++
        assertTrue(n in 70..80); assertTrue(p.done); assertFalse(p.update(1f, 0f, 0f, 16f))
    }

    @Test fun theRoomStaysInSightWhileWatching() {
        // a usual phone camera, enlarged 1.35 times, and the largest size
        val cam = 0.61f * 1.35f; val tall = 0.46f * 1.35f * 2
        for (asp in listOf(4 / 3f, 16 / 9f)) for (size in listOf(1f, 1.4f)) {
            val w = windowWidth(true, true, false, size, cam, tall * asp)
            assertTrue(w < 2 * kotlin.math.atan(cam) * 0.75f); assertTrue(w / asp < tall * 0.75f); assertTrue(w >= 0.7f)
        }
        assertTrue(windowWidth(false, true, false, 1f, cam, tall) > 1.4f)
    }

    @Test fun trembleIsHeldAndTurnsAreFollowed() {
        assertTrue(Head.gain(0.002f, 1 / 60f) < 0.12f)
        assertTrue(Head.gain(0.1f, 1 / 60f) > 0.5f)
    }

    @Test fun phonesWithoutARealGyroscopeUseTheCamera() {
        assertTrue(Head.isWeak(null, "")); assertTrue(Head.isWeak("Virtual Gyroscope", "")); assertTrue(Head.isWeak("GYROSCOPE", "vivo V2026"))
        assertFalse(Head.isWeak("LSM6DSO Gyroscope", "SM-A515F")); assertFalse(Head.isWeak("Goldfish 3-axis Gyroscope", "sdk"))
    }

    @Test fun recenteringFacesForward() {
        val q = Quat.fromAxisAngle(0f, 1f, 0f, 0.7f)
        val f = Head.level(q, Quat()).mul(q, Quat()).rotate(Vec3(0f, 0f, -1f))
        assertEquals(0f, f.x, 1e-4f); assertEquals(-1f, f.z, 1e-4f)
    }

    private val photos = javaClass.getResource("/hands.txt")!!.readText().lines().filter { it.isNotBlank() && it[0] != '#' }.map { l ->
        val (n, a, b) = l.split(" | "); fun f(s: String) = s.trim().split(" ").map { it.toFloat() }.toFloatArray()
        Triple(n, f(a), f(b))
    }
    private fun turned(p: FloatArray, deg: Double): FloatArray { val c = kotlin.math.cos(Math.toRadians(deg)).toFloat(); val s = kotlin.math.sin(Math.toRadians(deg)).toFloat()
        return FloatArray(p.size) { val x = p[it and 1.inv()]; val y = p[it or 1]; if (it and 1 == 0) x * c - y * s else x * s + y * c } }

    @Test fun signsAreReadFromRealHands() {
        val got = photos.map { (n, a, b) -> n to Signs.read(a, b) }
        println(got)
        assertEquals(Sign.LIKE, got.first { it.first == "thumb_up" }.second)
        for (n in listOf("fist", "woman_hands")) assertTrue("$n $got", got.filter { it.first == n }.all { it.second == Sign.OTHER })
        assertEquals(Sign.ONE, got.first { it.first == "pointing_up" }.second); assertEquals(Sign.TWO, got.first { it.first == "victory" }.second)
        // in each of these pictures one hand points up and one down: only the raised one is a palm
        for (n in listOf("left_hands", "right_hands")) assertEquals("$n $got", setOf(Sign.PALM, Sign.OTHER), got.filter { it.first == n }.map { it.second }.toSet())
    }

    @Test fun aThumbTurnedDownDoesNotPress() {
        val (_, a, b) = photos.first { it.first == "thumb_up" }
        for (d in listOf(-20.0, 20.0)) assertEquals(Sign.LIKE, Signs.read(turned(a, d), b))
        for (d in listOf(90.0, 180.0, 270.0)) assertEquals(Sign.OTHER, Signs.read(turned(a, d), b))
    }

    @Test fun okIsThumbAndFirstFingerTouching() {
        // a real open hand with its first finger bent to the thumb
        val (_, a, b) = photos.first { it.first == "left_hands" && Signs.read(it.second, it.third) == Sign.PALM }
        val w = b.copyOf()
        for (k in 0..2) { val meet = (b[12 + k] + b[18 + k]) / 2; w[12 + k] = meet; w[24 + k] = meet; w[21 + k] = (meet + b[18 + k]) / 2 }
        assertEquals(Sign.OK, Signs.read(a, w))
    }

    @Test fun oneSignPressesOnce() {
        val l = SignLogic(); var n = 0
        fun see(s: Sign, times: Int) = repeat(times) { if (l.update(s, 100f)) n++ }
        see(Sign.OTHER, 3); see(Sign.LIKE, 1); see(Sign.OTHER, 5); assertEquals(0, n)   // a glimpse is not a sign
        see(Sign.LIKE, 20); assertEquals(1, n)
        see(Sign.OTHER, 1); see(Sign.LIKE, 3); assertEquals(1, n)                       // a flicker is not a second press
        see(Sign.OTHER, 5); see(Sign.OK, 3); assertEquals(2, n)
    }

    @Test fun fingersScrollAndRepeatWhileHeld() {
        val l = SignLogic(); val got = ArrayList<Int>()
        fun see(s: Sign, times: Int) = repeat(times) { assertFalse(l.update(s, 100f)); if (l.scroll != 0) got += l.scroll }
        see(Sign.ONE, 2); see(Sign.OTHER, 5); assertEquals(0, got.size)              // a glimpse does nothing
        see(Sign.ONE, 10); assertEquals(listOf(1), got)
        see(Sign.NONE, 1); see(Sign.ONE, 5); assertEquals(listOf(1), got)            // one missed look is not a new sign
        see(Sign.ONE, 12); assertEquals(listOf(1, 1), got)                           // held: it goes on
        see(Sign.TWO, 6); assertEquals(listOf(1, 1, -1), got); assertFalse(l.holding)
    }

    /** Signals for taps given as (down, up) times in ms. */
    private fun signals(vararg taps: Pair<Long, Long>, name: String = "TAP"): List<String> {
        val out = ArrayList<String>(); var now = 0L; val todo = ArrayList<Pair<Long, () -> Unit>>()
        val r = TapReader({ ms, f -> todo += now + ms to f }) { out += it }
        for ((d, u) in taps) { todo += d to { r.down(name, d) }; todo += u to { r.up(name) } }
        while (todo.isNotEmpty()) { val n = todo.minByOrNull { it.first }!!; todo.remove(n); now = n.first; n.second() }
        return out
    }

    @Test fun tapsOnTheEarphonesAreCounted() {
        assertEquals(listOf("TAP"), signals(0L to 50L)); assertEquals(listOf("TAPx2"), signals(0L to 50L, 300L to 350L))
        assertEquals(listOf("TAPx3"), signals(0L to 50L, 300L to 350L, 600L to 650L)); assertEquals(listOf("TAP_HOLD"), signals(0L to 1500L))
        assertEquals(listOf("TAP", "TAP"), signals(0L to 50L, 1000L to 1050L)); assertEquals("two codes", listOf("TAP"), signals(0L to 20L, 40L to 60L))
        assertEquals(listOf("NEXT"), signals(0L to 50L, name = "NEXT"))
        for (c in listOf(79, 85, 126, 127, 86)) assertEquals("TAP", TapReader.name(c))
        assertEquals("NEXT", TapReader.name(87)); assertEquals("PREVIOUS", TapReader.name(88)); assertEquals(null, TapReader.name(24))
    }

    @Test fun leftAndRightAreLearned() {
        // each side sends its own signals
        val m = TapReader.learn("PREVIOUS", "VOLUME_DOWN", "VOICE", "TAP")
        assertEquals(mapOf("TAP" to Tap.PRESS, "PREVIOUS" to Tap.UP, "VOLUME_DOWN" to Tap.DOWN, "VOICE" to Tap.MIC), m)
        assertEquals(m, TapReader.read(TapReader.write(m))); assertEquals(emptyMap<String, Tap>(), TapReader.read(""))
        // both sides send the same: pressing stays
        assertEquals(mapOf("TAP" to Tap.PRESS, "PREVIOUS" to Tap.DOWN), TapReader.learn("TAP", "PREVIOUS", null, "TAP"))
    }

    /** Taps found in [ms] of acceleration [f] (added to gravity), read [hz] times a second with a little noise. */
    private fun taps(hz: Int, ms: Int, f: (Float) -> Float): Int {
        val k = KnockFinder(); val r = java.util.Random(1); var n = 0
        for (i in 0 until ms * hz / 1000) { val t = i * 1000f / hz
            if (k.update(f(t) * 0.5f + r.nextGaussian().toFloat() * 0.05f, 9.8f + r.nextGaussian().toFloat() * 0.05f, f(t) * 0.85f, (t * 1e6f).toLong() + 1)) n++ }
        return n
    }
    /** A plastic box struck at [at] ms: it rings and is still again within some hundredths of a second. */
    private fun strike(t: Float, at: Float, size: Float) = if (t < at) 0f else size * kotlin.math.exp(-(t - at) / 14f) * kotlin.math.cos((t - at) * 0.22f)

    @Test fun aTapOnTheHeadsetPressesOnce() {
        for (hz in listOf(50, 100, 200)) for (size in listOf(5f, 10f, 20f)) {
            // wherever the tap falls between two readings
            val got = (0..19).map { p -> taps(hz, 3000) { strike(it, 1003f + p, size) + strike(it, 1803f + p, size) } }
            println("taps, $hz Hz, $size m/s2: ${got.sum()} of 40")
            assertTrue(got.all { it <= 2 })
            assertTrue("$hz Hz, $size: $got", got.sum() >= when { size < 10f -> 24; hz == 50 -> 38; else -> 40 })
        }
    }

    @Test fun movingTheHeadIsNotATap() {
        for (hz in listOf(50, 100, 200)) {
            for (period in listOf(300f, 500f, 900f)) assertEquals("turning, $hz Hz, $period", 0, taps(hz, 6000) { if (it < 1000) 0f else 3f * kotlin.math.sin((it - 1000) / period * 6.283f) })
            // handling the headset: many jolts, one after the other
            assertEquals("handling, $hz Hz", 0, taps(hz, 3000) { t -> (0..18).sumOf { strike(t, 1000f + it * 95f, 6f).toDouble() }.toFloat() })
            assertEquals("loud sound, $hz Hz", 0, taps(hz, 3000) { 0.4f * kotlin.math.sin(it * 0.9f) })
        }
    }

    @Test fun anyButtonOfARemotePresses() {
        for (c in listOf(96, 97, 99, 100, 108, 109, 4, 66, 23, 27, 62, 188)) assertTrue("$c", Headset.presses(c, false, false))
        for (c in listOf(3, 25, 19, 20, 21, 22, 0)) assertFalse("$c", Headset.presses(c, false, false))
        // a full keyboard: letters stay letters, and Enter belongs to the text that is being typed
        assertFalse(Headset.presses(29, true, false)); assertFalse(Headset.presses(66, true, true)); assertTrue(Headset.presses(66, true, false))
    }

    @Test fun aSureSignPressesAtOnce() {
        val l = SignLogic(); assertTrue(l.update(Sign.LIKE, 0f, true)); assertFalse(l.update(Sign.LIKE, 200f, true))
    }

    @Test fun onlyAnOpenHandHeldStillTakesTheWindow() {
        val l = SignLogic()
        repeat(8) { l.update(Sign.PALM, 100f) }; assertFalse(l.holding)
        repeat(4) { l.update(Sign.PALM, 100f) }; assertTrue(l.holding)
        repeat(10) { l.update(Sign.PALM, 100f, false, it * 0.2f, 0f) }; assertTrue(l.holding)   // now it may move
        repeat(2) { l.update(Sign.NONE, 100f) }; assertTrue(l.holding)
        repeat(3) { l.update(Sign.NONE, 100f) }; assertFalse(l.holding)
        // a hand that passes by, or waves, takes nothing
        repeat(40) { l.update(Sign.PALM, 100f, false, it * 0.1f, 0f) }; assertFalse(l.holding)
        // opening the hand on the way to a thumb up presses and does not move
        val k = SignLogic(); repeat(5) { k.update(Sign.PALM, 100f) }
        k.update(Sign.LIKE, 100f); assertTrue(k.update(Sign.LIKE, 100f)); assertFalse(k.holding); assertEquals(0f, k.grip, 0f)
    }

    @Test fun theBackOfTheHandIsKnown() {
        val back = photos.first { it.first == "left_hands" && Signs.read(it.second, it.third) == Sign.PALM }.second
        assertFalse(Signs.inside(back, false))                                              // the back of a left hand
        assertTrue(Signs.inside(photos.first { it.first == "thumb_up" }.second, true))      // a right thumb up, fingers showing
    }
}
