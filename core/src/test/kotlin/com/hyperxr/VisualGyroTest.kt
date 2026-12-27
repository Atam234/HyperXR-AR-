package com.hyperxr

import com.hyperxr.headtracking.GrayImage
import com.hyperxr.headtracking.SkinMask
import com.hyperxr.headtracking.StillHold
import com.hyperxr.headtracking.VisualGyro
import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.floor

/**
 * The computational gyroscope on synthetic camera images: a textured "room" (random grey tiles
 * of 5 degrees on a sphere) seen through a 160x120 camera at known orientations.
 */
class VisualGyroTest {
    private val w = 160; private val h = 120; private val f = 130f

    /** A plain room: most of the wall is one colour. */
    private var plain = false

    private fun tile(lat: Int, lon: Int): Int {
        var x = lat * 73856093 xor lon * 19349663
        x = x xor (x ushr 13); x *= 0x5bd1e995; x = x xor (x ushr 15)
        if (plain && x and 3 != 0) return 150
        return 40 + ((x ushr 8) and 0xff) * 170 / 255
    }

    /** Camera image for world_from_camera [o] (camera: x right, y down, z forward). */
    private fun render(o: Quat, blob: Pair<Int, Int>? = null): GrayImage {
        val img = GrayImage(w, h)
        val b = Vec3(); val d = Vec3()
        for (y in 0 until h) for (x in 0 until w) {
            b.set((x - w / 2f) / f, (y - h / 2f) / f, 1f).normalize()
            o.rotate(b, d)
            val lat = Math.toDegrees(asin(d.y.coerceIn(-1f, 1f).toDouble())).toFloat()
            val lon = Math.toDegrees(atan2(d.x.toDouble(), d.z.toDouble())).toFloat()
            var v = tile(floor(lat / 5f).toInt(), floor(lon / 5f).toInt())
            // a "hand" moving across the picture: must not be taken for rotation
            if (blob != null && (x - blob.first) * (x - blob.first) + (y - blob.second) * (y - blob.second) < 18 * 18) v = 200 - ((x + y) % 7) * 20
            img.px[y * w + x] = v.toByte()
        }
        return img
    }

    private val camToHead = Quat.fromAxisAngle(1f, 0f, 0f, Math.PI.toFloat())

    /** Head orientation the tracker should report: the camera's turn since the start, in head axes. */
    private fun expected(o0: Quat, o: Quat): Quat {
        val rel = o0.conjugate(Quat()).mul(o, Quat())
        return camToHead.mul(rel, Quat()).mul(camToHead.conjugate(Quat()), Quat())
    }

    private fun run(path: List<Quat>, blob: Boolean = false): Pair<Float, VisualGyro> {
        val g = VisualGyro(f, f, w / 2f, h / 2f)
        var worst = 0f
        for ((i, o) in path.withIndex()) {
            g.process(render(o, if (blob) (20 + i * 6) to 60 else null), i * 33_333_333L)
            worst = maxOf(worst, VisualGyro.angleDeg(g.orientation, expected(path[0], o)))
        }
        return worst to g
    }

    private fun yawPitch(yawDeg: Float, pitchDeg: Float): Quat =
        Quat.fromAxisAngle(0f, 1f, 0f, Math.toRadians(yawDeg.toDouble()).toFloat())
            .mul(Quat.fromAxisAngle(1f, 0f, 0f, Math.toRadians(pitchDeg.toDouble()).toFloat()), Quat())

    @Test fun followsATurnOfTheHead() {
        // 2.5 deg/frame yaw (75 deg/s at 30 fps) with some pitch, for 24 frames
        val path = (0..24).map { i -> yawPitch(i * 2.5f, i * 0.8f) }
        val (err, g) = run(path)
        assertTrue("worst error $err deg", err < 1.5f)
        assertTrue(g.inliers >= 8)
    }

    @Test fun fastTurnStaysLocked() {
        // 6 deg per frame = 180 deg/s at 30 fps
        val path = (0..12).map { i -> yawPitch(i * 6f, 0f) }
        val (err, _) = run(path)
        assertTrue("worst error $err deg", err < 2.5f)
    }

    @Test fun movingHandIsNotRotation() {
        val path = (0..20).map { yawPitch(0f, 0f) }  // head still, a "hand" sweeps the view
        val (err, _) = run(path, blob = true)
        assertTrue("worst error $err deg", err < 0.5f)
    }

    @Test fun lookingBackClosesTheLoop() {
        // look 40 degrees right and come back: the keyframe map pulls the drift back
        val out = (0..16).map { i -> yawPitch(i * 2.5f, 0f) }
        val back = (15 downTo 0).map { i -> yawPitch(i * 2.5f, 0f) }
        val path = out + back
        val g = VisualGyro(f, f, w / 2f, h / 2f)
        for ((i, o) in path.withIndex()) g.process(render(o), i * 33_333_333L)
        val err = VisualGyro.angleDeg(g.orientation, expected(path[0], path.last()))
        assertTrue("error back at the start $err deg", err < 1f)
        assertTrue(g.keyframeCount >= 2)
    }

    /** Horizontal motion blur over [deg] degrees of turn. */
    private fun blurred(yaw: Float, deg: Float) = GrayImage(w, h).also { out ->
        val parts = (0..4).map { render(yawPitch(yaw + deg * (it / 4f - 0.5f), 0f)) }
        for (i in out.px.indices) out.px[i] = (parts.sumOf { it.px[i].toInt() and 0xff } / 5).toByte()
    }

    @Test fun robustFollowsAVeryFastBlurredTurnAndHoldsTheRoom() {
        // a slow phone: 12 pictures a second, a quick look aside at up to 200 degrees a second and back
        val yaws = listOf(0f, 0f, 3f, 12f, 28f, 44f, 56f, 60f, 60f, 57f, 45f, 29f, 13f, 4f, 0f, 0f, 0f, 0f, 0f, 0f)
        fun end(robust: Boolean): Float {
            val g = VisualGyro(f, f, w / 2f, h / 2f, robust = robust)
            for ((i, y) in yaws.withIndex()) g.process(blurred(y, if (i == 0) 0f else (y - yaws[i - 1]) * 0.25f), i * 83_000_000L)
            return VisualGyro.angleDeg(g.orientation, Quat())
        }
        println("fast look aside: plain ${end(false)} deg off, robust ${end(true)} deg off")
        assertTrue("off by ${end(true)}", end(true) < 1f)
    }

    @Test fun robustFindsTheRoomAgainAfterTheCameraWasCovered() {
        val g = VisualGyro(f, f, w / 2f, h / 2f, robust = true)
        var i = 0
        fun see(img: GrayImage) { g.process(img, i++ * 33_333_333L) }
        for (k in 0..24) see(render(yawPitch(k * 2f, 0f)))
        repeat(10) { see(GrayImage(w, h)) }                     // covered, while the head turns back
        assertTrue(g.lost)
        repeat(15) { see(render(yawPitch(5f, 0f))) }
        val err = VisualGyro.angleDeg(g.orientation, expected(yawPitch(0f, 0f), yawPitch(5f, 0f)))
        assertTrue("off by $err", err < 1f); assertTrue(!g.lost)
    }

    @Test fun robustIsNotFooledByAHand() {
        val g = VisualGyro(f, f, w / 2f, h / 2f, robust = true)
        repeat(20) { g.process(render(yawPitch(0f, 0f), (20 + it * 6) to 60), it * 33_333_333L) }
        assertTrue(VisualGyro.angleDeg(g.orientation, Quat()) < 0.5f)
    }

    /** A close hand and arm: [r] wide, at (hx, hy), with its own texture that moves along with it, over the picture. */
    private fun withHand(img: GrayImage, hx: Int, hy: Int, r: Int): GrayImage {
        for (y in 0 until h) for (x in 0 until w) {
            val dx = x - hx; val dy = y - hy
            if (dx * dx + dy * dy < r * r || (dy > 0 && kotlin.math.abs(dx) < r * 0.6f)) img.px[y * w + x] = (90 + ((dx + 200) / 7 * 37 + (dy + 200) / 9 * 53) % 100).toByte()
        }
        return img
    }

    private fun skinOf(hx: Int, hy: Int, r: Int) = SkinMask().look(1L) { x, y -> val dx = x * w - hx; val dy = y * h - hy; dx * dx + dy * dy < r * r || (dy > 0 && kotlin.math.abs(dx) < r * 0.6f) }

    /** The head rests; a hand comes up, waits, waves about and leaves. [box]: from which frame the hand is known. */
    private fun handVisit(r: Int, known: Int?, turn: Float = 0f): Float {
        val g = VisualGyro(f, f, w / 2f, h / 2f, robust = true)
        var worst = 0f
        for (i in 0..59) {
            val hy = if (i < 10) 200 else if (i < 22) 200 - (i - 10) * 11 else if (i < 48) 70 else 70 + (i - 48) * 14
            val hx = if (i in 28..47) 80 + ((i - 28) * 3) - (if (i > 38) (i - 38) * 6 else 0) else 80
            g.ignore = if (known != null && i >= known && i < 56) floatArrayOf((hx - r) / 160f, (hy - r) / 120f, (hx + r) / 160f, 1f) else null
            val o = yawPitch(turn * i, 0f)
            g.process(withHand(render(o), hx, hy, r), i * 50_000_000L)
            worst = maxOf(worst, VisualGyro.angleDeg(g.orientation, expected(yawPitch(0f, 0f), o)))
        }
        return worst
    }

    @Test fun aHandFoundByItsSkinDoesNotCarryABareWallAway() {
        fun visit(masked: Boolean, turn: Float): Float {
            plain = true
            val g = VisualGyro(f, f, w / 2f, h / 2f, robust = true); val sk = SkinMask(); var worst = 0f
            for (i in 0..59) {
                val hy = if (i < 10) 200 else if (i < 22) 200 - (i - 10) * 11 else if (i < 48) 70 else 70 + (i - 48) * 14
                val hx = if (i in 28..47) 80 + (i - 28) * 3 else 80; val r = 38
                val m = sk.look(i * 33_333_333L) { x, y -> val dx = x * w - hx; val dy = y * h - hy; dx * dx + dy * dy < r * r || (dy > 0 && kotlin.math.abs(dx) < r * 0.6f) }
                g.mask = if (masked) m else null
                val o = yawPitch(turn * i, 0f)
                g.process(withHand(render(o), hx, hy, r), i * 33_333_333L)
                worst = maxOf(worst, VisualGyro.angleDeg(g.orientation, expected(yawPitch(0f, 0f), o)))
            }
            return worst
        }
        val still = visit(true, 0f); val turning = visit(true, 0.5f)
        println("skin mask: still $still, turning $turning, without ${visit(false, 0f)}")
        assertTrue("still $still deg", still < 0.5f); assertTrue("turning $turning deg", turning < 2f)
    }

    @Test fun skinIsToldFromTheRoomAndARoomOfItsColourIsLeftAlone() {
        assertTrue(SkinMask.skin(101, 111, 149)); assertTrue(SkinMask.skin(110, 110, 149))
        assertTrue(!SkinMask.skin(181, 121, 129)); assertTrue(!SkinMask.skin(77, 127, 126))
        val k = SkinMask(); assertTrue(k.look(1L) { _, _ -> false } == null)
        assertTrue(k.look(2L) { x, _ -> x > 0.5f } != null)
        var last: ByteArray? = null
        for (i in 1..400) last = k.look(2L + i * 33_333_333L) { x, _ -> x > 0.5f }
        assertTrue("a wooden wall is not a hand", last == null && k.useless)
    }

    @Test fun aCloseHandDoesNotCarryTheRoomAway() {
        val got = listOf(25, 38, 50).flatMap { r -> listOf(null, 18).map { k -> Triple(r, k, handVisit(r, k)) } } + Triple(38, 18, handVisit(38, 18, 0.5f))
        plain = true
        val bare = listOf(25, 38).flatMap { r -> listOf(null, 18).map { k -> Triple(r, k, handVisit(r, k)) } }
        println("plain room: $bare")
        for ((r, k, e) in bare) assertTrue("plain room, size $r known $k: $e deg", e < 2f)
        println("hand (size, known from, worst degrees): $got")
        for ((r, k, e) in got) assertTrue("size $r known $k: $e deg", e < 1.5f)
    }

    /** Like [handVisit] without any hand detector, but with the motion sensors: [turn] degrees a picture from picture 30 on, noticed [late] pictures after. */
    private fun heldVisit(r: Int, turn: Float, late: Int, hand: Boolean = true): Pair<Float, Float> {
        val g = VisualGyro(f, f, w / 2f, h / 2f, robust = true)
        var rest = 0f; var end = 0f
        for (i in 0..69) {
            val hy = if (i < 5) 200 else if (i < 17) 200 - (i - 5) * 11 else if (i < 24) 70 + (i % 5) * 6 else 70 + (i - 24) * 25
            val o = yawPitch(turn * maxOf(0, i - 29).coerceAtMost(25), 0f)
            val before = g.orientation.copy()
            if (hand) g.mask = skinOf(80 + (i % 9) * 4, hy, r)
            g.process(render(o).let { if (hand) withHand(it, 80 + (i % 9) * 4, hy, r) else it }, i * 50_000_000L)
            StillHold.apply(before, g.orientation, turn == 0f || i < 30 + late || i > 62, g.tracking, 0.05f)
            end = VisualGyro.angleDeg(g.orientation, expected(yawPitch(0f, 0f), o))
            if (i < 30) rest = maxOf(rest, end)
        }
        return rest to end
    }

    @Test fun nothingInThePictureMovesTheRoomWhileThePhoneRests() {
        for (bare in listOf(false, true)) { plain = bare
            for (r in listOf(25, 38, 50, 70)) { val (rest, _) = heldVisit(r, 0f, 0); println("resting, hand $r, plain $bare: $rest deg"); assertTrue("hand $r: $rest deg", rest < 0.6f) }
            for (turn in listOf(0.2f, 0.5f, 2f)) for (late in listOf(0, 3, 6)) for (hand in listOf(false, true)) {
                val (_, end) = heldVisit(38, turn, late, hand); println("turn $turn, sensors $late late, hand $hand, plain $bare: off by $end deg"); assertTrue("turn $turn late $late hand $hand: $end deg", end < 1.5f)
            }
        }
    }

    /** The motion sensors never notice the turn (some phones only pretend to have them): the window must still stay on the room. */
    @Test fun aTurnCountsEvenWhenTheSensorsMissIt() {
        for (bare in listOf(false, true)) { plain = bare
            for (turn in listOf(0.2f, 0.5f, 2f)) {
                val g = VisualGyro(f, f, w / 2f, h / 2f, robust = true); var worst = 0f; var frozen = 0
                for (i in 0..49) {
                    val o = yawPitch(turn * maxOf(0, i - 10), 0f); val before = g.orientation.copy()
                    g.process(render(o), i * 33_000_000L); StillHold.apply(before, g.orientation, true, g.tracking, 0.033f)
                    val step = VisualGyro.angleDeg(g.orientation, before); if (i in 12..49 && step < turn * 0.3f) frozen++
                    worst = maxOf(worst, VisualGyro.angleDeg(g.orientation, expected(yawPitch(0f, 0f), o)))
                }
                println("sensors blind, turn $turn, plain $bare: $worst deg, frozen $frozen"); assertTrue("$turn: $worst", worst < 2f); assertTrue("windows that stop and jump: $frozen of 38", frozen <= 2)
            }
        }
    }

    /** A head that starts, turns at up to [speed] degrees a second and stops; pictures 30 a second, measured 45 ms after they are shown. */
    @Test fun theWindowStaysOnThePictureThatIsShown() {
        for (speed in listOf(30f, 100f, 200f)) {
            fun yaw(t: Float) = if (t < 0.3f) 0f else speed * ((t - 0.3f) / 2 - kotlin.math.sin((t - 0.3f) * 6.283f) / 12.566f)
            val trail = com.hyperxr.headtracking.PoseTrail(); var fed = 0; var newest = 0f; var worst = 0f; var before = 0f; val q = Quat()
            for (tick in 0 until 78) {
                val now = tick / 60f; val shown = (now * 30).toInt() / 30f
                while (fed / 30f + 0.045f <= now) { newest = yaw(fed / 30f); trail.add((fed / 30f * 1e9f).toLong() + 1, yawPitch(newest, 0f)); fed++ }
                if (fed < 2) continue
                assertTrue(trail.at((shown * 1e9f).toLong() + 1, q))
                worst = maxOf(worst, VisualGyro.angleDeg(q, yawPitch(yaw(shown), 0f))); before = maxOf(before, kotlin.math.abs(newest - yaw(shown)))
            }
            println("turning at $speed deg/s: window off by $worst deg, was $before"); assertTrue("$speed: $worst", worst < speed * 0.012f)
        }
    }

    @Test fun restIsToldFromTurning() {
        fun run(shake: Float, degPerS: Float): Float {
            val r = com.hyperxr.headtracking.RestFinder(); val rnd = java.util.Random(3); var n = 0
            for (i in 0 until 400) { val t = i * 10_000_000L
                r.acceleration(9.8f + rnd.nextGaussian().toFloat() * shake, rnd.nextGaussian().toFloat() * shake, 0f, t)
                r.rotation(yawPitch(degPerS * i / 100f + rnd.nextGaussian().toFloat() * 0.15f, 0f), t)
                if (i > 200 && r.still) n++ }
            return n / 199f
        }
        assertTrue("on a table", run(0.03f, 0f) > 0.95f); assertTrue("on a quiet head", run(0.06f, 0f) > 0.95f)
        assertTrue("slow turn", run(0.03f, 5f) < 0.05f); assertTrue("turn", run(0.1f, 60f) < 0.01f)
    }

    @Test fun gravityLevelsTheView() {
        val g = VisualGyro(f, f, w / 2f, h / 2f)
        g.reset(Quat.fromAxisAngle(1f, 0f, 0f, 0.3f))  // believes it is pitched 17 degrees
        repeat(400) { g.applyGravity(Vec3(0f, 9.8f, 0f), 0.02f) }  // the accelerometer says level
        val up = g.orientation.conjugate(Quat()).rotate(Vec3(0f, 1f, 0f))
        assertTrue("up after correction $up", up.y > 0.999f)
    }

    @Test fun compassStopsYawDrift() {
        val g = VisualGyro(f, f, w / 2f, h / 2f)
        val north = Vec3(0f, -0.5f, -1f)  // field in the head frame, dipping down
        g.applyHeading(north, 0.05f)       // stores north
        g.reset(Quat.fromAxisAngle(0f, 1f, 0f, 0.2f))  // ~11 degrees of yaw drift
        g.applyHeading(north, 0.05f)       // reset forgets north: stores again
        val drifted = g.orientation.copy()
        g.reset(Quat())
        g.applyHeading(north, 1f)
        g.orientation.set(drifted)
        repeat(200) { g.applyHeading(north, 0.05f) }
        assertTrue("yaw left ${VisualGyro.angleDeg(g.orientation, Quat())}", VisualGyro.angleDeg(g.orientation, Quat()) < 0.5f)
    }

    @Test fun featuresPersistAndFrameIsFast() {
        val path = (0..60).map { i -> yawPitch(i * 1.5f, kotlin.math.sin(i / 8f) * 6f) }
        val g = VisualGyro(f, f, w / 2f, h / 2f)
        val imgs = path.map { render(it) }
        // warm-up (JIT), then timed run
        for ((i, im) in imgs.withIndex()) g.process(im.copy(), i * 33_333_333L)
        g.reset()
        var total = 0L; var worst = 0f
        for ((i, im) in imgs.withIndex()) {
            g.process(im.copy(), i * 33_333_333L); total += g.lastProcessUs
            worst = maxOf(worst, VisualGyro.angleDeg(g.orientation, expected(path[0], path[i])))
        }
        println("VisualGyro: ${total / imgs.size} us/frame, worst ${"%.2f".format(worst)} deg, features ${g.featureCount}")
        assertTrue("worst error $worst deg", worst < 1.5f)
        assertTrue(g.featureCount >= 20)
    }
}
