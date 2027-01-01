package com.hypermagic.clear

import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.sqrt

/** One hand that was found. [p]: the 21 points, each as tangents of the picture and how far away (metres); [right]: a right hand; [skin]: its colour, 0 to 1. */
class Found(val p: FloatArray, val right: Boolean, val skin: FloatArray) {
    companion object {
        /** [xy]: points in widths of the picture, y down; [world]: in metres, turned like the picture; [far]: metres, 0 = not known. */
        fun of(xy: FloatArray, world: FloatArray, tan: Float, asp: Float, far: Float, right: Boolean, skin: FloatArray): Found {
            val mid = (0..20).map { world[it * 3 + 2] }.average().toFloat(); val d = if (far in 0.1f..1.5f) far else 0.4f
            return Found(FloatArray(63) { val i = it / 3
                when (it % 3) { 0 -> (xy[i * 2] - 0.5f) * 2 * tan; 1 -> (0.5f * asp - xy[i * 2 + 1]) * 2 * tan; else -> (d + world[i * 3 + 2] - mid).coerceAtLeast(0.06f) } }, right, skin)
        }
    }
}

/**
 * The surface of a whole hand, bent to the points that were found. Its outline comes from the bones, never from
 * colours, so it cannot have holes or torn fingers. The surface is the generic hand of the WebXR input profiles (MIT licence).
 * [data]: assets/hand/right.bin, see docs/CLEAR.md.
 */
class HandShape(data: ByteArray) {
    val count: Int; val index: ShortArray
    private val joints = FloatArray(75); private val rest: FloatArray; private val face: FloatArray
    private val bones: IntArray; private val weights: FloatArray
    /** For each corner: x, y as tangents, depth in metres, the normal (x right, y up, z to the viewer), and 1 on the hand to 0 behind the wrist. */
    val out: FloatArray
    /** Left, right, top, bottom of it all. */
    val box = FloatArray(4)
    private val eased = FloatArray(63); private var have = false; private var side = true

    init {
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN); require(b.int == 0x31444E48) { "not a hand" }
        count = b.int; val n = b.int
        for (i in joints.indices) joints[i] = b.float
        rest = FloatArray(count * 3) { b.float }; face = FloatArray(count * 3) { b.float }
        bones = IntArray(count * 4) { b.get().toInt() and 255 }; weights = FloatArray(count * 4) { b.float }
        index = ShortArray(n) { b.short }; out = FloatArray(count * 7)
        // the fingertip that is found lies a little further out than the last joint of the surface
        for (t in intArrayOf(4, 9, 14, 19, 24)) for (k in 0..2) joints[t * 3 + k] += (joints[t * 3 + k] - joints[t * 3 - 3 + k]) * 0.45f
    }

    fun forget() { have = false }

    // every bone: turns, stretches along itself and moves; 0 is the palm
    private val spin = Array(25) { Quat() }; private val from = Array(25) { Vec3() }; private val to = Array(25) { Vec3() }; private val way = Array(25) { Vec3() }; private val long = FloatArray(25)
    private val palm = FloatArray(9); private var thick = 1f
    private fun bind(i: Int) = Vec3(joints[i * 3], joints[i * 3 + 1], joints[i * 3 + 2])
    private fun minus(a: Vec3, b: Vec3) = Vec3(a.x - b.x, a.y - b.y, a.z - b.z)

    /** [gx], [gy]: how far the hand went since. [dt] in seconds: small shakes of the points are smoothed, depth more than place. */
    fun bend(f: Found, gx: Float, gy: Float, dt: Float) {
        if (side != f.right) { side = f.right; have = false }
        val near = if (have) 1f - exp(-dt / 0.045f) else 1f; val deep = if (have) 1f - exp(-dt / 0.14f) else 1f; have = true
        for (i in 0..20) {
            eased[i * 3] += (f.p[i * 3] + gx - eased[i * 3]) * near; eased[i * 3 + 1] += (f.p[i * 3 + 1] + gy - eased[i * 3 + 1]) * near
            eased[i * 3 + 2] += (f.p[i * 3 + 2] - eased[i * 3 + 2]) * deep
        }
        // a left hand is a right one in a mirror
        val m = if (side) 1f else -1f
        val t = Array(21) { Vec3(eased[it * 3] * eased[it * 3 + 2] * m, eased[it * 3 + 1] * eased[it * 3 + 2], -eased[it * 3 + 2]) }
        palm(t)
        for (i in 0..24) { from[i].set(bind(0)); to[i].set(t[0]); long[i] = 0f; spin[i].set(spin[0]) }
        for (f5 in 0..4) {
            // thumb: joints 1 to 4; the others 5 to 24, whose first one lies inside the palm
            val first = if (f5 == 0) 1 else 1 + f5 * 5; val mp = 1 + f5 * 4; val q = spin[0].copy()
            for (k in 0..2) {
                val j = first + k; val d = minus(bind(j + 1), bind(j)); val l = d.length(); d.normalize()
                val e = minus(t[mp + k + 1], t[mp + k]); val g = e.length().coerceAtLeast(1e-4f); e.normalize()
                Quat.fromTo(q.rotate(d), e).mul(q.copy(), q).normalize()
                spin[j].set(q); from[j].set(bind(j)); to[j].set(t[mp + k]); way[j].set(d); long[j] = (g / l).coerceIn(0.5f * thick, 1.6f * thick)
            }
            val e = first + 3; spin[e].set(spin[e - 1]); from[e].set(from[e - 1]); to[e].set(to[e - 1]); way[e].set(way[e - 1]); long[e] = long[e - 1]
        }
        skin(m)
    }

    /** The palm is stretched to the wrist and the first joints of the fingers. */
    private fun palm(t: Array<Vec3>) {
        fun basis(w: Vec3, i: Vec3, mid: Vec3, l: Vec3): Array<Vec3> { val a = minus(mid, w); val b = minus(i, l); return arrayOf(a, b, a.cross(b).normalize()) }
        val s = basis(bind(0), bind(6), bind(11), bind(21)); val d = basis(t[0], t[5], t[9], t[17])
        thick = ((d[0].length() / s[0].length() + d[1].length() / s[1].length()) / 2).coerceIn(0.4f, 2.5f)
        fun square(b: Array<Vec3>): Quat { val y = Vec3(b[0].x, b[0].y, b[0].z).normalize(); val z = b[2]; return Quat.fromBasis(y.cross(z), y, z) }
        square(d).mul(square(s).conjugate(Quat()), spin[0]).normalize()
        // columns d times the inverse of columns s
        val det = s[0].dot(s[1].cross(s[2])); val r = arrayOf(s[1].cross(s[2]), s[2].cross(s[0]), s[0].cross(s[1]))
        val c = arrayOf(d[0], d[1], Vec3(d[2].x * thick, d[2].y * thick, d[2].z * thick))
        for (row in 0..2) for (col in 0..2) { var v = 0f
            for (k in 0..2) v += (if (row == 0) c[k].x else if (row == 1) c[k].y else c[k].z) * (if (col == 0) r[k].x else if (col == 1) r[k].y else r[k].z) / det
            palm[row * 3 + col] = v }
    }

    private val v = Vec3(); private val n = Vec3(); private val r = Vec3()
    private fun skin(m: Float) {
        box[0] = 9f; box[1] = -9f; box[2] = -9f; box[3] = 9f
        val w = bind(0); val arm = minus(bind(10), bind(0)).let { minus(bind(11), w) }.normalize()
        for (i in 0 until count) {
            var x = 0f; var y = 0f; var z = 0f; var nx = 0f; var ny = 0f; var nz = 0f
            for (k in 0..3) {
                val g = weights[i * 4 + k]; if (g < 0.001f) continue
                val b = bones[i * 4 + k]
                v.set(rest[i * 3] - from[b].x, rest[i * 3 + 1] - from[b].y, rest[i * 3 + 2] - from[b].z)
                if (long[b] == 0f) r.set(palm[0] * v.x + palm[1] * v.y + palm[2] * v.z, palm[3] * v.x + palm[4] * v.y + palm[5] * v.z, palm[6] * v.x + palm[7] * v.y + palm[8] * v.z)
                else {
                    val a = way[b]; val along = v.dot(a) * (long[b] - thick)
                    v.set(v.x * thick + a.x * along, v.y * thick + a.y * along, v.z * thick + a.z * along); spin[b].rotate(v, r)
                }
                x += g * (r.x + to[b].x); y += g * (r.y + to[b].y); z += g * (r.z + to[b].z)
                spin[b].rotate(n.set(face[i * 3], face[i * 3 + 1], face[i * 3 + 2]), r); nx += g * r.x; ny += g * r.y; nz += g * r.z
            }
            val d = (-z).coerceAtLeast(0.04f); val l = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f); val o = i * 7
            val px = x * m / d; val py = y / d
            out[o] = px; out[o + 1] = py; out[o + 2] = d; out[o + 3] = nx * m / l; out[o + 4] = ny / l; out[o + 5] = nz / l
            val up = (rest[i * 3] - w.x) * arm.x + (rest[i * 3 + 1] - w.y) * arm.y + (rest[i * 3 + 2] - w.z) * arm.z
            out[o + 6] = ((up + 0.022f) / 0.032f).coerceIn(0f, 1f)
            if (px < box[0]) box[0] = px; if (px > box[1]) box[1] = px; if (py > box[2]) box[2] = py; if (py < box[3]) box[3] = py
        }
        val e = (box[1] - box[0] + box[2] - box[3]) * 0.03f; box[0] -= e; box[1] += e; box[2] += e; box[3] -= e
    }
}
