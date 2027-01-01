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

    @Test fun holdingMovesTheWindowThatIsLookedAt() {
        assertEquals(Tap.MOVE, TapReader.hold(apart = false, typing = false, onWindow = true))
        // there is something to type into, nothing is looked at, or the right side has its own hold
        assertEquals(Tap.MIC, TapReader.hold(false, true, true)); assertEquals(Tap.MIC, TapReader.hold(false, false, false)); assertEquals(Tap.MIC, TapReader.hold(true, false, true))
        assertEquals(Tap.MOVE, TapReader.learn("A", "B", "C", "TAP", "VOICE")["VOICE"])
        assertEquals("both sides hold alike", Tap.MIC, TapReader.learn("A", "B", "VOICE", "TAP", "VOICE")["VOICE"])
    }

    @Test fun aSignedInAccountIsToldByItsCookies() {
        for (c in listOf(null, "", "PREF=a; VISITOR_INFO1_LIVE=SAPISID", "XSAPISID=1")) assertFalse(AccountActivity.signed(c))
        assertTrue(AccountActivity.signed("PREF=a; SAPISID=b/c")); assertTrue(AccountActivity.signed("LOGIN_INFO=x"))
    }

    @Test fun eachPictureIsDrawnWithItsOwnRotation() {
        // rotation measured [d] ms after the picture came; one picture is much slower
        fun own(d: (Int) -> Long): Int {
            val m = Meet(); var good = 0
            val todo = (0..99).flatMap { i -> listOf(Triple(i * 33L, 0, i), Triple(i * 33L + d(i), 1, i)) }.sortedBy { it.first }.toMutableList()
            var pic = -1; var rot = -1
            while (todo.isNotEmpty()) {
                val (t, what, i) = todo.removeAt(0)
                val draw = when (what) {
                    0 -> { pic = i; m.picture(t).also { if (!it) { todo += Triple(t + Meet.LONGEST, 2, m.ticket); todo.sortBy { e -> e.first } } } }
                    1 -> { rot = i; m.rotation(t) }
                    else -> m.late(i)
                }
                if (draw && rot >= pic) good++
            }
            return good
        }
        assertEquals(100, own { 9 }); assertEquals("the rotation comes first", 100, own { -2 })
        val g = own { if (it == 20) 31 else 9 }; assertTrue("after one slow picture: $g", g >= 98)
    }

    @Test fun picturesAreShownInEvenSteps() {
        val r = java.util.Random(5); val p = Pacer(); var wait = 0L
        for (i in 1..900) {
            val stamp = 1_000_000_000L + i * 33_333_333L
            // ready 40 to 58 ms after it was taken, now and then much later
            val now = stamp + 40_000_000L + r.nextInt(18_000_000) + if (i % 97 == 0) 30_000_000L else 0L
            val at = p.at(stamp, now); assertTrue(at >= now && at - now <= 20_000_000L); wait += at - now
            assertEquals("the same picture again", 0L, p.at(stamp, now + 5))
        }
        println("uneven ${p.uneven} of ${p.steps}, before ${p.unevenBefore}, waits ${wait / 900 / 1000} us")
        assertTrue("${p.uneven} of ${p.unevenBefore}", p.uneven * 5 < p.unevenBefore)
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


    @Test fun onlyAnOpenPalmCounts() {
        val palms = photos.filter { (_, a, b) -> Signs.palm(b) }.map { it.first }
        println("open palms: $palms of ${photos.map { it.first }}")
        assertTrue("left_hands" in palms && "right_hands" in palms)
        for (n in listOf("thumb_up", "victory", "pointing_up", "fist")) assertFalse(n, n in palms)
        val back = photos.first { it.first == "left_hands" && Signs.palm(it.third) }.second
        assertFalse(Signs.inside(back, false)); assertTrue(Signs.inside(photos.first { it.first == "thumb_up" }.second, true))
    }

    /** A right hand seen from behind, its finger out and [gap] metres between the tips of thumb and finger. */
    private fun hand(gap: Float): FloatArray {
        val w = FloatArray(63); fun p(i: Int, x: Float, y: Float) { w[i * 3] = x; w[i * 3 + 1] = y }
        p(0, 0f, 0f); p(9, 0f, -0.095f); p(5, -0.025f, -0.09f); p(6, -0.035f, -0.115f); p(7, -0.045f, -0.13f); p(8, -0.05f, -0.14f); p(4, -0.05f - gap, -0.14f)
        return w
    }

    @Test fun aPinchPressesWhereTheFingerPointed() {
        val t = AirTouch(); val none = AirTouch.Act.NONE
        repeat(5) { assertEquals(none, t.update(hand(0.08f), 0.2f, 0.1f, 100f)) }
        assertTrue(t.pointing); assertEquals(0.2f, t.a, 0.001f)
        // the fingertip dips while the fingers close
        repeat(2) { assertEquals(none, t.update(hand(0.02f), 0.22f, 0.06f, 100f)) }
        assertTrue(t.closed); assertEquals(0.1f, t.y, 0.001f)
        assertEquals(AirTouch.Act.PRESS, t.update(hand(0.08f), 0.22f, 0.07f, 100f)); assertEquals(0.1f, t.y, 0.001f)
        repeat(10) { assertEquals(none, t.update(hand(0.08f), 0.2f, 0.1f, 100f)) }
    }

    @Test fun oneStretchedFingerIsNoHandAndNoFist() {
        val finger = hand(0.08f).also { w -> for (k in listOf(9, 13, 17)) { w[k * 3 + 1] = -0.09f; w[(k + 1) * 3 + 1] = -0.1f; w[(k + 3) * 3 + 1] = -0.08f }; w[9 * 3 + 1] = -0.095f }
        val spread = finger.clone().also { w -> for (k in listOf(9, 13, 17)) w[(k + 3) * 3 + 1] = -0.17f }
        assertTrue(AirTouch.pointed(finger)); assertFalse(AirTouch.pointed(spread))
        photos.forEach { assertEquals(it.first, it.first == "pointing_up", AirTouch.pointed(it.third)) }
    }

    @Test fun aPointingFingerThatHidesTheThumbIsNoPinch() {
        fun fold(w: FloatArray) = w.also { for (k in listOf(9, 13, 17)) { w[k * 3 + 1] = -0.09f; w[(k + 1) * 3 + 1] = -0.1f; w[(k + 3) * 3 + 1] = -0.08f }; w[9 * 3 + 1] = -0.095f }
        val t = AirTouch(); var n = 0
        for (w in List(5) { fold(hand(0.08f)) } + List(12) { fold(hand(0.02f)) } + List(5) { fold(hand(0.08f)) }) if (t.update(w, 0f, 0f, 100f) != AirTouch.Act.NONE) n++
        assertEquals(0, n)
    }

    /** Moves the finger from one height to another in [ms] and gives what came of it. */
    private fun Touchscreen.go(from: Float, to: Float, ms: Int, page: Boolean = false, finger: Boolean = true, x: Float = 0.2f) =
        (1..ms / 33).map { update(finger, x, from + (to - from) * it * 33 / ms, page, 33f) }.filter { it != AirTouch.Act.NONE }

    @Test fun pointingAloneNeverPresses() {
        val none = emptyList<AirTouch.Act>()
        for (page in listOf(false, true)) {
            val t = Touchscreen()
            assertEquals("rests", none, t.go(0f, 0f, 20_000, page))
            assertEquals("trembles", none, (0..300).map { t.update(true, 0.2f + 0.015f * kotlin.math.sin(it * 0.9f), 0.015f * kotlin.math.cos(it * 0.7f), page, 33f) }.filter { it != AirTouch.Act.NONE })
            assertEquals("goes on to the next", none, t.go(0f, 0.1f, 400, page) + t.go(0.1f, 0.1f, 2000, page))
            assertEquals("comes back late", none, t.go(0.1f, 0f, 400, page) + t.go(0f, 0f, 1500, page))
        }
    }

    @Test fun aTapPressesWhereTheFingerWasHeld() {
        val press = listOf(AirTouch.Act.PRESS); val t = Touchscreen()
        fun tap() = t.go(0f, -0.07f, 170) + t.go(-0.07f, 0f, 170)
        assertEquals(emptyList<AirTouch.Act>(), t.go(0f, 0f, 500))
        assertEquals(press, tap()); assertEquals(0f, t.y, 0.01f); assertEquals(0.2f, t.a, 0.01f)
        assertEquals("again", press + press, t.go(0f, 0f, 300) + tap() + t.go(0f, 0f, 300) + tap())
        val slow = Touchscreen(); val seen = listOf(0f, 0f, 0f, -0.07f, -0.07f, 0f, 0f, 0f, 0f).map { slow.update(true, 0.2f, it, false, 150f) }
        assertEquals("on a slow phone", press, seen.filter { it != AirTouch.Act.NONE })
        // the finger bends so far that it is no stretched finger for a moment
        assertEquals("bent", press, t.go(0f, 0f, 500) + t.go(0f, -0.06f, 130) + t.go(-0.06f, -0.06f, 130, finger = false) + t.go(-0.06f, 0f, 130) + t.go(0f, 0f, 300))
    }

    @Test fun aFingerSwipesAPage() {
        val t = Touchscreen(); val none = emptyList<AirTouch.Act>()
        assertEquals("comes in from below", none, t.go(-0.4f, 0f, 400, true))
        assertEquals("swipe up", listOf(AirTouch.Act.DOWN), t.go(0f, 0f, 400, true) + t.go(0f, 0.2f, 200, true))
        assertEquals("the way back", none, t.go(0.2f, 0f, 300, true))
        assertEquals("again", listOf(AirTouch.Act.DOWN), t.go(0f, 0f, 300, true) + t.go(0f, 0.2f, 200, true))
        assertEquals("swipe down", listOf(AirTouch.Act.UP), t.go(0.2f, 0.2f, 1000, true) + t.go(0.2f, 0f, 200, true))
        assertEquals("not on buttons", none, t.go(0f, 0f, 1000) + t.go(0f, 0.2f, 200))
    }

    @Test fun theFingertipIsFollowedFromAnOldPicture() {
        // a bright blob with a dark nail over a room with some pattern
        fun pic(px: ByteArray, x: Int, y: Int) { for (j in 0 until 120) for (i in 0 until 160) { val r = (i - x) * (i - x) + (j - y) * (j - y)
            px[j * 160 + i] = (if (r < 9) 90 else if (r < 64) 210 else 60 + (i * 7 + j * 13) % 40).toByte() } }
        val t = TipTrack(); for (k in 0..8) t.picture(160, 120, k.toLong()) { pic(it, 40 + k * 5, 60 - k * 2) }
        t.found(2, 50f, 56f, 50f, 56f)
        assertEquals(30f, t.dx, 1f); assertEquals(-12f, t.dy, 1f)
        assertTrue(t.picture(160, 120, 9) { pic(it, 85, 42) }); assertEquals(35f, t.dx, 1f)
    }

    @Test fun aPinchThatMovesScrollsAndDoesNotPress() {
        for (way in listOf(1, -1)) {
            val t = AirTouch(); val acts = ArrayList<AirTouch.Act>()
            repeat(4) { acts += t.update(hand(0.08f), 0f, 0f, 100f) }
            for (i in 0..9) acts += t.update(hand(0.015f), 0f, way * i * 0.02f, 100f)
            acts += t.update(hand(0.08f), 0f, way * 0.18f, 100f)
            assertEquals(listOf(if (way > 0) AirTouch.Act.DOWN else AirTouch.Act.UP), acts.filter { it != AirTouch.Act.NONE })
        }
    }

    @Test fun nothingIsPressedByAccident() {
        fun acts(vararg looks: FloatArray?): Int { val t = AirTouch(); return looks.count { t.update(it, 0f, 0f, 100f) != AirTouch.Act.NONE } }
        val o = hand(0.08f); val c = hand(0.02f)
        assertEquals("comes in closed", 0, acts(c, c, c, o, o))
        assertEquals("leaves while closed", 0, acts(o, o, o, c, c, null, null, null, null, null, o, o))
        assertEquals("one doubtful look", 0, acts(o, o, o, hand(0.034f), o, o))
        assertEquals("held for two seconds", 1, acts(o, o, o, *Array(20) { c }, o))
        assertEquals("one missed look", 1, acts(o, o, o, c, null, c, o))
        for (n in listOf("fist", "thumb_up")) assertTrue(n, AirTouch.curled(photos.first { it.first == n }.third))
        photos.first { it.first == "pointing_up" }.third.let { assertFalse(AirTouch.curled(it)); assertTrue(AirTouch.gap(it) > 0.55f) }
    }

    @Test fun theSizeOfAHandTellsItsDistance() {
        val world = photos.first { it.first == "pointing_up" }.third; val tan = 0.61f
        for (z in listOf(0.2f, 0.45f, 0.8f)) {
            val image = FloatArray(42) { 0.5f + world[it / 2 * 3 + it % 2] / z / (2 * tan) }
            assertEquals(z, HandDepth.metres(image, world, tan), 0.01f)
        }
        assertEquals(0f, HandDepth.metres(FloatArray(42), world, tan), 0f)
    }

    @Test fun thePalmTakesTheWindowOnPurpose() {
        val l = PalmLogic()
        repeat(2) { l.update(true, 100f) }; assertFalse(l.holding); repeat(3) { l.update(true, 100f) }; assertTrue(l.holding)
        repeat(3) { l.update(false, 100f) }; assertTrue("a missed look", l.holding); repeat(6) { l.update(false, 100f) }; assertFalse(l.holding)
        repeat(40) { l.update(true, 100f, it * 0.15f, 0f) }; assertFalse("a waving hand", l.holding)
    }

    @Test fun zoomGoesUpInStepsAndStaysInsideThePage() {
        val z = Zoom(); val seen = ArrayList<Float>()
        repeat(6) { z.next(); seen += z.times }
        assertEquals(listOf(1.5f, 2f, 3f, 4f, 5f, 1f), seen)
        z.look(null, null, 0.03f); assertEquals(0.2f, z.pageU(0.2f), 1e-4f)
        z.set(4f); repeat(400) { z.look(0.98f, 0.02f, 0.03f) }
        assertEquals("the right edge", 1f, z.pageU(1f), 1e-3f); assertEquals("the top", 0f, z.pageV(0f), 1e-3f)
        val u = z.u; repeat(100) { z.look(0.6f, 0.4f, 0.03f) }; assertEquals("still in the middle", u, z.u, 0f)
        z.set(1f); z.look(0.9f, 0.9f, 0.03f); assertEquals(0.7f, z.pageU(0.7f), 1e-4f)
    }
    @Test fun zoomIsUnderstoodWhenSpoken() {
        val z = Zoom()
        assertTrue(z.said("zoom in")); assertEquals(1.5f, z.times, 0f)
        assertTrue(z.said("I-zoom mo ng 3 times")); assertEquals(3f, z.times, 0f)
        assertTrue(z.said("zoom out")); assertEquals(2f, z.times, 0f)
        assertTrue(z.said("zoom mo ng apat")); assertEquals(4f, z.times, 0f)
        assertTrue(z.said("zoom off")); assertEquals(1f, z.times, 0f)
        assertEquals(false, z.said("Open YouTube"))
    }

    @Test fun windowsMakeRoomForEachOther() {
        val at = ArrayList<Float>(); val step = 0.79f
        repeat(4) { at += Desk.beside(0f, at, step) }
        at += 0f
        for (i in at.indices) for (j in 0 until i) assertTrue("$at", kotlin.math.abs(at[i] - at[j]) > 0.75f * step)
        assertTrue("left first", at[0] < 0 && at[1] > 0)
        assertEquals(1.6f, Desk.spread(0.8f, 0f, 2f), 1e-4f); assertEquals(-0.4f, Desk.spread(-0.8f, 0f, 0.5f), 1e-4f)
        assertEquals(listOf(3, 5), Desk.tooMany(listOf(9, 5, 3, 7), 2) { it.toLong() })
    }
    @Test fun windowsByVoice() {
        for (t in listOf("New window", "bagong window", "Magbukas ka ng bagong window", "open another tab")) assertEquals(t, Desk.Said.NEW, Desk.said(t))
        for (t in listOf("Close this window", "Isara mo ito", "isara mo ang window")) assertEquals(t, Desk.Said.CLOSE, Desk.said(t))
        for (t in listOf("Close all windows", "Isara mo lahat")) assertEquals(t, Desk.Said.CLOSE_ALL, Desk.said(t))
        for (t in listOf("Open YouTube", "Search for new songs", "Pindutin mo ang close")) assertEquals(t, null, Desk.said(t))
    }

    /** An open hand as it is found in a picture of the headset's camera. */
    private val openXy = floatArrayOf(0.728f, 0.188f, 0.731f, 0.364f, 0.654f, 0.503f, 0.588f, 0.596f, 0.563f, 0.659f, 0.455f, 0.411f, 0.333f, 0.473f, 0.265f, 0.501f, 0.208f, 0.520f, 0.433f, 0.322f, 0.296f, 0.337f, 0.218f, 0.344f, 0.159f, 0.343f, 0.445f, 0.246f, 0.324f, 0.247f, 0.254f, 0.250f, 0.200f, 0.252f, 0.477f, 0.185f, 0.395f, 0.170f, 0.346f, 0.157f, 0.303f, 0.143f)
    private val openWorld = floatArrayOf(0.031f, -0.012f, -0.029f, 0.023f, 0.004f, -0.019f, 0.017f, 0.017f, -0.005f, 0.020f, 0.035f, 0.015f, 0.018f, 0.059f, 0.029f, -0.001f, -0.001f, -0.001f, 0.001f, 0.008f, 0.006f, -0.012f, 0.022f, 0.012f, -0.027f, 0.031f, 0.012f, 0.001f, -0.000f, 0.003f, -0.002f, 0.000f, 0.010f, -0.024f, 0.004f, 0.008f, -0.046f, 0.005f, 0.009f, -0.001f, 0.002f, 0.001f, 0.001f, -0.003f, 0.013f, -0.021f, -0.008f, 0.009f, -0.041f, -0.006f, 0.009f, 0.008f, 0.005f, 0.005f, 0.008f, -0.006f, 0.013f, -0.006f, -0.019f, 0.017f, -0.018f, -0.022f, 0.013f)

    @Test fun theSurfaceOfTheHandFollowsTheBones() {
        val far = HandDepth.metres(openXy, openWorld, 0.6f)
        val f = Found.of(openXy, openWorld, 0.6f, 0.816667f, far, true, floatArrayOf(0.8f, 0.6f, 0.5f))
        fun corners() = (0 until shape.count).map { k -> FloatArray(7) { shape.out[k * 7 + it] } }
        shape.forget(); shape.bend(f, 0f, 0f, 0.03f); val right = corners()
        assertTrue(right.all { c -> c.all { it.isFinite() } && c[0] > shape.box[0] && c[0] < shape.box[1] && c[1] < shape.box[2] && c[1] > shape.box[3] })
        // every joint lies inside the hand: corners on all sides of it, and near
        for (i in 1..20) { val n = right.map { kotlin.math.hypot(it[0] - f.p[i * 3], it[1] - f.p[i * 3 + 1]) }.min(); assertTrue("point $i: $n", n < 0.04f) }
        // no corner is torn away from its neighbours (the flat end behind the wrist is not shown)
        val palm = kotlin.math.hypot(f.p[27] - f.p[0], f.p[28] - f.p[1])
        for (t in shape.index.toList().chunked(3)) for ((a, b) in listOf(t[0] to t[1], t[1] to t[2])) if (right[a.toInt()][6] == 1f && right[b.toInt()][6] == 1f) assertTrue("edge $a $b", kotlin.math.hypot(right[a.toInt()][0] - right[b.toInt()][0], right[a.toInt()][1] - right[b.toInt()][1]) < palm * 0.35f)
        // the left hand is its mirror image
        val m = Found(FloatArray(63) { if (it % 3 == 0) -f.p[it] else f.p[it] }, false, f.skin); shape.bend(m, 0f, 0f, 0.03f)
        corners().forEachIndexed { k, c -> assertEquals(-right[k][0], c[0], 1e-3f); assertEquals(right[k][1], c[1], 1e-3f) }
        // it goes along with the hand, without a jump
        shape.forget(); shape.bend(f, 0f, 0f, 0.03f); val x = shape.out[0]; shape.bend(f, 0.1f, 0f, 0.033f); assertTrue(shape.out[0] - x in 0.03f..0.09f)
        repeat(20) { shape.bend(f, 0.1f, 0f, 0.033f) }; assertEquals(0.1f, shape.out[0] - x, 0.005f)
        // points on top of each other (a bad guess) still give a surface
        shape.forget(); shape.bend(Found(FloatArray(63) { if (it % 3 == 2) 0.4f else 0f }, true, f.skin), 0f, 0f, 0.03f); assertTrue(shape.out.all { it.isFinite() })
    }

    @Test fun aBackgroundIsAskedForInWords() {
        assertEquals("galaxy", Sky.said("Change the background to galaxy")); assertEquals("galaxy", Sky.said("Palitan mo ang background ng universe"))
        assertEquals("sunset", Sky.said("ilagay mo ang background sa dagat")); assertEquals(Sky.NONE, Sky.said("black background"))
        assertEquals("choose", "", Sky.said("change background"))
        assertEquals("no place", null, Sky.said("Buksan mo ang YouTube")); assertEquals(null, Sky.said("search for galaxy"))
        assertEquals("every place once", Sky.ALL.size, Sky.ALL.map { it.id }.toSet().size)
        val words = Sky.ALL.flatMap { it.words.toList() }; assertEquals("a word means one place", words.size, words.toSet().size)
    }

    /** A steady turn, measured 30 times a second with a little error and at uneven times, drawn at uneven times. */
    @Test fun theViewTurnsEvenlyWithoutTheCameraPicture() {
        val rnd = java.util.Random(4); val trail = com.hyperxr.headtracking.PoseTrail(); val behind = Behind()
        val speed = 40.0   // degrees a second
        fun q(deg: Double) = com.hyperxr.math.Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(deg).toFloat())
        fun deg(q: com.hyperxr.math.Quat) = Math.toDegrees(2 * kotlin.math.atan2(q.y, q.w).toDouble())
        val ms = 1_000_000L; var newest = q(0.0); val out = com.hyperxr.math.Quat()
        var stamp = 1000 * ms; var arrives = stamp + 60 * ms; var now = 1000 * ms; var lastNow = 0L; var a0 = 0.0; var b0 = 0.0; var a = 0.0; var b = 0.0; var n = 0; var late = 0.0
        while (now < 6000 * ms) {
            while (arrives <= now) {
                newest = q(speed * (stamp / 1e9 - 1) + rnd.nextGaussian() * 0.04); trail.add(stamp, newest); behind.measured(stamp, arrives)
                stamp += 33 * ms; arrives = maxOf(arrives, stamp + 55 * ms + (rnd.nextDouble() * 12 * ms).toLong())
            }
            val old = deg(newest); val new = if (trail.at(behind.moment(now), out)) deg(out) else 0.0
            if (now > 2000 * ms) {
                if (lastNow != 0L) { val want = speed * (now - lastNow) / 1e9; a += kotlin.math.abs(old - a0 - want); b += kotlin.math.abs(new - b0 - want); n++; late = maxOf(late, speed * (now / 1e9 - 1) - new) }
                a0 = old; b0 = new; lastNow = now
            }
            now += (if (rnd.nextInt(3) == 0) 33 else 17) * ms
        }
        println("uneven: before %.2f, now %.2f degrees a step; behind at most %.1f".format(a / n, b / n, late))
        assertTrue("${b / n} of ${a / n}", b < a * 0.25); assertTrue("$late", late < speed * 0.085)
    }

    @Test fun whatIsSaidCanBeTypedIntoAnApp() {
        assertEquals("Kumusta, ano'ng balita? \"nino\" - ok...", Phone.plain("Kumusta, ano’ng balita? “niño” – ok…"))
        assertEquals("until the user chooses", Phone.FIRST, Phone.home(null)); assertEquals("none chosen", 0, Phone.home(emptyList()).size)
        assertEquals("removed apps are left out", listOf("Claude"), Phone.home(listOf("gone.app", "com.anthropic.claude")).map { it.name })
        val k = Keyboard.hello(); assertEquals(4376, k.size); assertEquals(11, k[0].toInt()); assertEquals(0x05, k[280].toInt()); assertEquals(0xC0.toByte(), k[280 + k[260] - 1])
    }

    @Test fun aWindowCanBeMovedWhileLyingDown() {
        fun q(yaw: Double, pitch: Double, roll: Double) = com.hyperxr.math.Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(-yaw).toFloat())
            .mul(com.hyperxr.math.Quat.fromAxisAngle(1f, 0f, 0f, Math.toRadians(pitch).toFloat())).mul(com.hyperxr.math.Quat.fromAxisAngle(0f, 0f, 1f, Math.toRadians(roll).toFloat()))
        /** Where the look points on the cylinder, and how far the head is tilted against it. */
        fun look(r: Recline, h: com.hyperxr.math.Quat): FloatArray { val l = r.base.conjugate().mul(h); val f = l.rotate(com.hyperxr.math.Vec3(0f, 0f, -1f)); val s = l.rotate(com.hyperxr.math.Vec3(1f, 0f, 0f))
            return floatArrayOf(kotlin.math.atan2(f.x, -f.z), f.y / kotlin.math.hypot(f.x, f.z), s.y) }
        val r = Recline(); r.settle(q(0.0, 5.0, 0.0)); assertFalse(r.lying)
        var h = q(40.0, 10.0, 0.0); repeat(60) { r.follow(h, look(r, h)[0], 0.016f) }
        assertEquals("sitting, nothing turns", 0f, r.base.angleTo(com.hyperxr.math.Quat()), 1e-3f)
        // back, straight up, and on either side: always straight in front, and still at the same place beside the others
        for ((p, roll) in listOf(60.0 to 0.0, 89.0 to 5.0, 100.0 to 0.0, 0.0 to 85.0, 10.0 to -85.0)) {
            h = q(40.0, p, roll); repeat(90) { r.follow(h, look(r, h)[0], 0.016f) }
            assertTrue(r.lying); look(r, h).let { assertEquals(Math.toRadians(40.0).toFloat(), it[0], 0.02f); assertEquals(0f, it[1], 0.02f); assertEquals(0f, it[2], 0.02f) }
        }
        // left there, it stays when the head turns
        val left = r.base.copy(); r.lies(q(0.0, 50.0, 0.0)); assertEquals(0f, left.angleTo(r.base), 1e-4f)
        // sitting up again: upright, where the look is
        h = q(-30.0, 5.0, 0.0); val a = look(r, h)[0]; repeat(90) { r.follow(h, look(r, h)[0], 0.016f) }
        assertFalse(r.lying); assertEquals(0f, kotlin.math.sin(a - look(r, h)[0]), 0.02f); assertEquals(1f, r.base.rotate(com.hyperxr.math.Vec3(0f, 1f, 0f)).y, 1e-3f)
    }

    @Test fun theWindowComesToSomeoneWhoLies() {
        val p = Placing(); var n = 0; while (!p.update(1f, 1.3f, 0f, 16f)) n++
        assertTrue("$n", n in 180..200)
        val r = Recline(); r.settle(com.hyperxr.math.Quat.fromAxisAngle(1f, 0f, 0f, 1.3f)); assertTrue(r.lying)
    }

    @Test fun aWarmPhoneDoesLess() {
        assertEquals(0, Heat.level(36f, 0, 0)); assertEquals(1, Heat.level(39f, 0, 0)); assertEquals(2, Heat.level(42f, 0, 1)); assertEquals(3, Heat.level(46f, 0, 2))
        // does not go back and forth
        assertEquals(2, Heat.level(41f, 0, 2)); assertEquals(1, Heat.level(40.4f, 0, 2)); assertEquals(1, Heat.level(38f, 0, 1)); assertEquals(0, Heat.level(37.4f, 0, 1))
        // Android's own word counts too, also where the battery tells nothing
        assertEquals(0, Heat.level(0f, 1, 0)); assertEquals(2, Heat.level(0f, 3, 0)); assertEquals(3, Heat.level(30f, 6, 0))
        // a hand in use is followed as before; an empty picture is searched about half as often, and less when warm
        assertEquals(50L, Hands.pause(100, true, 0, false, 0)); assertEquals(200L, Hands.pause(100, false, 2, false, 0))
        assertEquals(400L, Hands.pause(100, false, 9, false, 0)); assertEquals(800L, Hands.pause(100, false, 9, false, 1)); assertEquals(100L, Hands.pause(100, true, 0, false, 1))
    }

    private val shape by lazy { HandShape(java.io.File("src/main/assets/hand/right.bin").readBytes()) }

    /** Draws hands that were really found, for looking at: -Dhands=folder. */
    @Test fun handsToLookAt() {
        val dir = System.getenv("HANDS_TO_LOOK_AT") ?: return
        java.io.File(dir, "hs.txt").readLines().forEachIndexed { k, l ->
            val (a, p, w) = l.split('|'); val xy = p.split(',').map { it.toFloat() }.toFloatArray(); val world = w.split(',').map { it.toFloat() }.toFloatArray(); val asp = a.toFloat()
            for (right in listOf(true, false)) {
                shape.forget(); shape.bend(Found.of(xy, world, 0.6f, asp, HandDepth.metres(xy, world, 0.6f), right, floatArrayOf(.8f, .6f, .5f)), 0f, 0f, 0.03f)
                java.io.File(dir, "hs_$k${if (right) "r" else "l"}.txt").writeText(shape.out.joinToString(",") + "\n" + shape.index.joinToString(","))
            }
        }
    }
}
