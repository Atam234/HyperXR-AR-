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
}
