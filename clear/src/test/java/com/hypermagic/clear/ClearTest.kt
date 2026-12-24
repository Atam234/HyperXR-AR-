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

    @Test fun lookingClicksOnceUntilTheLookLeaves() {
        val d = Dwell(900f); var clicks = 0
        repeat(200) { if (d.update("a", 0f, 0f, 1f, 16f)) clicks++ }
        assertEquals(1, clicks)
        d.update(null, 0f, 0f, 1f, 16f)
        repeat(100) { if (d.update("a", 0f, 0f, 1f, 16f)) clicks++ }
        assertEquals(2, clicks)
        // a look that keeps moving never clicks
        val m = Dwell(900f); repeat(200) { assertFalse(m.update("p", it * 0.01f, 0f, 0.022f, 16f)) }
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
        for (n in listOf("fist", "victory", "pointing_up", "woman_hands")) assertTrue("$n $got", got.filter { it.first == n }.all { it.second == Sign.OTHER })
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

    @Test fun thePalmHoldsUntilLowered() {
        val l = SignLogic()
        repeat(2) { l.update(Sign.PALM, 100f) }; assertFalse(l.holding)
        repeat(4) { l.update(Sign.PALM, 100f) }; assertTrue(l.holding)
        repeat(2) { l.update(Sign.NONE, 100f) }; assertTrue(l.holding)
        repeat(3) { l.update(Sign.NONE, 100f) }; assertFalse(l.holding)
    }
}
