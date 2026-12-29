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

    /** GL thread: the cube to draw, 0 = none yet. [bake] draws a wide picture, turned by some radians, onto the sides of a cube. */
    fun texture(bake: (wide: Int, turn: Float, cube: Int) -> Unit): Int {
        next?.let { (id, b) ->
            next = null
            val t = IntArray(2); glGenTextures(1, t, 0)
            glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, t[0])
            for ((k, v) in listOf(GL_TEXTURE_MIN_FILTER to GL_LINEAR, GL_TEXTURE_MAG_FILTER to GL_LINEAR, GL_TEXTURE_WRAP_S to GL_REPEAT, GL_TEXTURE_WRAP_T to GL_CLAMP_TO_EDGE)) glTexParameteri(GL_TEXTURE_2D, k, v)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0); b.recycle()
            if (tex == 0) {
                glGenTextures(1, t, 1); tex = t[1]; glBindTexture(GL_TEXTURE_CUBE_MAP, tex)
                glTexStorage2D(GL_TEXTURE_CUBE_MAP, 1, GL_RGBA8, SIDE, SIDE)
                glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            }
            bake(t[0], Math.toRadians(ALL.first { it.id == id }.turn.toDouble()).toFloat(), tex)
            glDeleteTextures(1, t, 0)
            shown = id; Log.i("Clear", "sky $id")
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

        /** Pixels along each side of the cube the picture is drawn onto: as fine in the middle as a picture 4096 wide. */
        const val SIDE = 1280

        /** Turns the wide picture into one side of the cube. The arithmetic for every pixel is done here, once, and not in every frame. */
        const val BAKE_VS = """#version 300 es
layout(location=0) in vec2 aUv;
out highp vec2 vUv;
void main() { vUv = aUv * 2.0 - 1.0; gl_Position = vec4(vUv, 0.0, 1.0); }"""
        const val BAKE = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uImage;
uniform int uSide;
uniform float uYaw;
out vec4 color;
void main() {
    float s = vUv.x, t = vUv.y;
    vec3 d = normalize(uSide == 0 ? vec3(1.0, -t, -s) : uSide == 1 ? vec3(-1.0, -t, s) : uSide == 2 ? vec3(s, 1.0, t) : uSide == 3 ? vec3(s, -1.0, -t) : uSide == 4 ? vec3(s, -t, 1.0) : vec3(-s, -t, -1.0));
    // no smaller copies of the picture: at the seam behind you they would show as a line
    color = vec4(textureLod(uImage, vec2(0.5 + (atan(d.x, -d.z) + uYaw) * 0.15915494, 0.5 - asin(clamp(d.y, -1.0, 1.0)) * 0.31830989), 0.0).rgb, 1.0);
}"""
        const val FS = """#version 300 es
precision mediump float;
in highp vec3 vWay;
uniform mediump samplerCube uImage;
out vec4 color;
void main() { color = vec4(texture(uImage, vWay).rgb, 1.0); }"""
    }
}
