package com.hypermagic.clear

import android.opengl.GLES30.*
import kotlin.math.hypot

/**
 * Cuts the hand out of the camera picture, on the GPU, anew for the very picture that is shown, so nothing trails behind:
 * [SKIN] small: how much each spot is hand, by its colour, and only near the bones that were found;
 * [SMOOTH] small: neighbours of the same colour decide together, which closes holes at bright knuckles and nails;
 * [EDGE] fine: joint bilateral upsampling, so the outline follows the outline in the picture.
 */
class Matte {
    private val tex = IntArray(3); private val fbo = IntArray(3); private var done = 0L; private var last = 0f; private var ok = false
    val fine get() = tex[2]
    val soft get() = tex[1]
    val raw get() = tex[0]

    fun create() {
        done = 0L; glGenTextures(3, tex, 0); glGenFramebuffers(3, fbo, 0); ok = true
        for (i in 0..2) {
            val n = size(i)
            glBindTexture(GL_TEXTURE_2D, tex[i]); glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, n, n, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            for ((k, v) in listOf(GL_TEXTURE_MIN_FILTER to GL_LINEAR, GL_TEXTURE_MAG_FILTER to GL_LINEAR, GL_TEXTURE_WRAP_S to GL_CLAMP_TO_EDGE, GL_TEXTURE_WRAP_T to GL_CLAMP_TO_EDGE)) glTexParameteri(GL_TEXTURE_2D, k, v)
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[i]); glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex[i], 0)
            ok = ok && glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
    }

    /** Whether there is something new to cut out. */
    fun due(stamp: Long, where: Float) = ok && (stamp != done || where != last).also { done = stamp; last = where }

    fun into(i: Int) { glBindFramebuffer(GL_FRAMEBUFFER, fbo[i]); val n = size(i); glViewport(0, 0, n, n); glDisable(GL_BLEND) }

    companion object {
        private fun size(i: Int) = if (i == 2) 448 else 144

        /** Left, right, top, bottom around the hand and the arm, then the 21 points, all as tangents of the picture; [xy]: points with y down, in widths of the picture, whose height is [asp]. */
        fun outline(xy: FloatArray, tan: Float, asp: Float): FloatArray {
            val p = FloatArray(42) { (if (it % 2 == 0) xy[it] - 0.5f else 0.5f * asp - xy[it]) * 2 * tan }
            val m = palm(p) * 0.45f
            // the arm goes on from the wrist, away from the middle finger
            val ax = p[0] + (p[0] - p[18]) * ARM; val ay = p[1] + (p[1] - p[19]) * ARM
            val x = (0..20).map { p[it * 2] } + ax; val y = (0..20).map { p[it * 2 + 1] } + ay
            return floatArrayOf(x.min() - m, x.max() + m, y.max() + m, y.min() - m) + p
        }

        /** The size of the palm, also when it is seen from a steep angle. */
        fun palm(p: FloatArray): Float {
            fun d(a: Int, b: Int) = hypot(p[a * 2] - p[b * 2], p[a * 2 + 1] - p[b * 2 + 1])
            return maxOf(d(0, 9), d(0, 5), maxOf(d(0, 17), d(5, 17) * 1.3f)).coerceAtLeast(0.02f)
        }
        const val ARM = 2.6f

        const val VS = """#version 300 es
layout(location=0) in vec2 aUv;
out highp vec2 vUv;
void main() { vUv = aUv; gl_Position = vec4(aUv * 2.0 - 1.0, 0.0, 1.0); }"""

        const val SKIN = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vUv;
uniform samplerExternalOES uImage;
uniform mat4 uTex;
uniform vec4 uBox;       // left, right, top, bottom
uniform vec2 uP[21];
uniform float uPalm, uOver;
out vec4 color;
vec3 at(vec2 uv) { return texture(uImage, (uTex * vec4(clamp(uv, 0.001, 0.999), 0.0, 1.0)).xy).rgb; }
float bone(vec2 p, vec2 a, vec2 b) { vec2 v = b - a, w = p - a; return length(w - v * clamp(dot(w, v) / max(dot(v, v), 1e-7), 0.0, 1.0)); }
void main() {
    const float e = 0.25 / 144.0;
    vec3 m = (at(vUv + vec2(e, e)) + at(vUv + vec2(-e, e)) + at(vUv + vec2(e, -e)) + at(vUv + vec2(-e, -e))) * 0.25;
    vec2 p = vec2(mix(uBox.x, uBox.y, vUv.x), mix(uBox.z, uBox.w, vUv.y));
    float d = min(bone(p, uP[0], uP[5]), min(bone(p, uP[0], uP[17]), min(bone(p, uP[5], uP[9]), min(bone(p, uP[9], uP[13]), bone(p, uP[13], uP[17])))));
    d = min(d, min(bone(p, uP[0], uP[1]), bone(p, uP[0], uP[9])));
    for (int f = 0; f < 5; f++) for (int i = 1; i < 4; i++) d = min(d, bone(p, uP[f * 4 + i], uP[f * 4 + i + 1]));
    d = min(d, bone(p, uP[0], uP[0] + (uP[0] - uP[9]) * $ARM) * 0.62) / uPalm;
    // the bones never decide alone: they were found in an older picture
    float core = 1.0 - smoothstep(0.05, 0.13, d), reach = 1.0 - smoothstep(0.27 - 0.05 * uOver, 0.42 - 0.08 * uOver, d);   // over a background, scraps of the room show more
    float y = dot(m, vec3(0.299, 0.587, 0.114)), cr = 0.713 * (m.r - y), cb = 0.564 * (m.b - y);
    float a = smoothstep(0.018 - 0.010 * core, 0.040 - 0.016 * core, cr) * smoothstep(0.040 - 0.018 * core, 0.075 - 0.030 * core, cr - cb) * smoothstep(0.05, 0.12, y);
    a *= (1.0 - smoothstep(0.18, 0.24, cr)) * reach;   // redder than any skin: cloth, flowers
    color = vec4(m, a);
}"""

        const val SMOOTH = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uImage;
out vec4 color;
void main() {
    const float e = 1.0 / 144.0;
    vec4 c = texture(uImage, vUv); float s = 0.0, n = 0.0;
    for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) {
        vec4 t = texture(uImage, vUv + vec2(x, y) * e); vec3 d = t.rgb - c.rgb;
        float w = exp(-float(x * x + y * y) / 5.0 - dot(d, d) / 0.02); s += t.a * w; n += w;
    }
    color = vec4(c.rgb, s / n);
}"""

        const val EDGE = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vUv;
uniform samplerExternalOES uImage;
uniform sampler2D uSmall;
uniform mat4 uTex;
out vec4 color;
void main() {
    vec3 c = texture(uImage, (uTex * vec4(vUv, 0.0, 1.0)).xy).rgb; float s = 0.0, n = 1e-5;
    ivec2 b = ivec2(floor(vUv * 144.0 - 0.5));
    for (int y = -1; y <= 2; y++) for (int x = -1; x <= 2; x++) {
        ivec2 i = clamp(b + ivec2(x, y), ivec2(0), ivec2(143));
        vec4 t = texelFetch(uSmall, i, 0); vec3 d = t.rgb - c; vec2 o = vUv * 144.0 - 0.5 - vec2(b + ivec2(x, y));
        float w = exp(-dot(o, o) / 2.2 - dot(d, d) / 0.012) + 1e-4; s += t.a * w; n += w;
    }
    color = vec4(smoothstep(0.40, 0.66, s / n));
}"""

        /** The shadow of the hand, taken from what lies under it: only windows have one. */
        const val SHADOW = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uImage;
uniform vec2 uGo;
out vec4 color;
void main() {
    float s = 0.0;
    for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) s += texture(uImage, vUv - uGo + vec2(x, y) * 0.018).a;
    vec2 e = smoothstep(vec2(0.0), vec2(0.06), min(vUv, 1.0 - vUv));
    color = vec4(vec3(s / 9.0 * 0.17 * e.x * e.y), 0.0);
}"""

        const val HAND = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vUv;
uniform samplerExternalOES uImage;
uniform sampler2D uSmall;
uniform mat4 uTex;
uniform float uLight;
uniform vec4 uEdge;
uniform float uOver;     // 1: nothing of the room is shown around the hand
out vec4 color;
void main() {
    vec4 e = mix(vec4(1.0), smoothstep(vec4(0.0), vec4(0.08), vec4(vUv.x, 1.0 - vUv.x, vUv.y, 1.0 - vUv.y)), uEdge);
    float a = texture(uSmall, vUv).r * e.x * e.y * e.z * e.w;
    vec3 c = texture(uImage, (uTex * vec4(vUv, 0.0, 1.0)).xy).rgb;
    if (uOver > 0.5) {
        // a rim of the room would shine on a background: the edge is taken further in, and turns round and dark like on a real finger
        const float d = 1.6 / 448.0;
        float n = (a * 2.0 + texture(uSmall, vUv + vec2(d, d)).r + texture(uSmall, vUv + vec2(-d, d)).r + texture(uSmall, vUv + vec2(d, -d)).r + texture(uSmall, vUv + vec2(-d, -d)).r) / 6.0;
        a = smoothstep(0.55, 0.95, n) * e.x * e.y * e.z * e.w;
        float s = texture(uSmall, vUv + 0.018).r + texture(uSmall, vUv - 0.018).r + texture(uSmall, vUv + vec2(0.018, -0.018)).r + texture(uSmall, vUv + vec2(-0.018, 0.018)).r;
        c = mix(c, c * c * (3.0 - 2.0 * c), 0.35) * mix(0.76, 1.06, smoothstep(0.8, 4.0, s));
    }
    color = vec4(c * uLight * a, a);
}"""
    }
}
