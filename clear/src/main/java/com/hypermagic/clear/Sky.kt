package com.hypermagic.clear

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.util.Log
import java.util.concurrent.Executors

/** A place to be in while the camera is off: a picture all around. [turn]: which part of it lies ahead, in degrees. */
class Place(val id: String, val name: String, val turn: Float, vararg val words: String)

/** Shows one [Place] at a time; the picture is read on its own thread, and only one is ever kept. */
class Sky(private val assets: AssetManager) {
    private val reader = Executors.newSingleThreadExecutor()
    @Volatile private var want = NONE
    @Volatile private var next: Pair<String, Bitmap>? = null
    @Volatile private var most = 4096
    private var tex = 0; @Volatile private var shown = NONE
    var turn = 0f; private set

    /** [NONE] = black. */
    fun show(id: String) { if (id != want) { want = id; next = null; read() } }

    private fun read() {
        val id = want; if (id == NONE) return
        reader.execute {
            if (id != want || id == shown || next?.first == id) return@execute
            try {
                val o = BitmapFactory.Options().apply { inSampleSize = if (most < 4096) 2 else 1 }
                assets.open("sky/$id.webp").use { BitmapFactory.decodeStream(it, null, o) }?.let { if (id == want) next = id to it else it.recycle() }
            } catch (t: Throwable) { Log.w("Sky", "$id: $t") }   // not enough memory: it stays black
        }
    }

    /** GL thread: the picture to draw, 0 = none yet. */
    fun texture(): Int {
        next?.let { (id, b) ->
            next = null
            if (tex == 0) { val t = IntArray(1); glGenTextures(1, t, 0); tex = t[0] }
            glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, tex)
            for ((k, v) in listOf(GL_TEXTURE_MIN_FILTER to GL_LINEAR, GL_TEXTURE_MAG_FILTER to GL_LINEAR, GL_TEXTURE_WRAP_S to GL_REPEAT, GL_TEXTURE_WRAP_T to GL_CLAMP_TO_EDGE)) glTexParameteri(GL_TEXTURE_2D, k, v)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0); b.recycle()
            shown = id; turn = Math.toRadians(ALL.first { it.id == id }.turn.toDouble()).toFloat(); Log.i("Clear", "sky $id")
        }
        if (want == NONE && tex != 0) { glDeleteTextures(1, intArrayOf(tex), 0); tex = 0; shown = NONE }
        return if (shown == NONE) 0 else tex
    }

    /** The GPU forgot everything. GL thread. */
    fun lost() { tex = 0; shown = NONE; val m = IntArray(1); glGetIntegerv(GL_MAX_TEXTURE_SIZE, m, 0); most = m[0]; read() }
    fun shutdown() { want = NONE; reader.shutdown() }

    companion object {
        const val NONE = "black"
        val ALL = listOf(
            Place("galaxy", "Galaxy", 7f, "galaxy", "universe", "milky", "uniberso", "kalawakan", "space"),
            Place("nebula", "Nebula", 7f, "nebula"),
            Place("earth", "Earth", 0f, "earth", "mundo", "planet"),
            Place("stars", "Starry night", 18f, "stars", "starry", "night", "gabi", "bituin"),
            Place("forest", "Forest", 0f, "forest", "nature", "gubat", "kalikasan", "trees"),
            Place("mountain", "Mountain", 65f, "mountain", "mountains", "bundok"),
            Place("beach", "Beach", 36f, "beach", "dalampasigan", "sea"),
            Place("lake", "Lake", 43f, "lake", "lawa", "water"),
            Place("snow", "Snow", -72f, "snow", "winter", "niyebe"),
            Place("meadow", "Meadow", -36f, "meadow", "grass", "field", "damuhan", "bukid"),
            Place("sunrise", "Sunrise", 36f, "sunrise", "morning", "umaga"),
            Place("sunset", "Sunset sea", 61f, "sunset", "takipsilim", "dagat"),
            Place("clouds", "Clouds", 36f, "sky", "clouds", "langit", "ulap"),
            Place("city", "City at night", 36f, "city", "lungsod", "syudad"),
        )
        fun small(assets: AssetManager): Map<String, Bitmap> = ALL.mapNotNull { p -> runCatching { assets.open("sky/${p.id}_s.webp").use { BitmapFactory.decodeStream(it) } }.getOrNull()?.let { "sky:${p.id}" to it } }.toMap()

        private val ABOUT = Regex("""\b(?:backgrounds?|environment|scenery|surroundings|paligid|likuran|tanawin|lugar)\b""")
        /** The place that is asked for, [NONE] for black, "" for the choice of places, null = something else was said. */
        fun said(text: String): String? {
            val t = text.lowercase(); if (!ABOUT.containsMatchIn(t)) return null
            val w = Regex("[a-z]+").findAll(t).map { it.value }.toSet()
            ALL.firstOrNull { p -> p.words.any { it in w } }?.let { return it.id }
            return if ("black" in w || "itim" in w) NONE else if (w.size <= 5) "" else null
        }

        const val FS = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uImage;
uniform mat3 uLook;     // head -> room
uniform vec2 uSpan;
uniform float uYaw;
out vec4 color;
void main() {
    vec3 d = normalize(uLook * vec3((vUv.x - 0.5) * 2.0 * uSpan.x, (0.5 - vUv.y) * 2.0 * uSpan.y, -1.0));
    // no smaller copies of the picture: at the seam behind you they would show as a line
    color = vec4(textureLod(uImage, vec2(0.5 + (atan(d.x, -d.z) + uYaw) * 0.15915494, 0.5 - asin(clamp(d.y, -1.0, 1.0)) * 0.31830989), 0.0).rgb, 1.0);
}"""
    }
}
