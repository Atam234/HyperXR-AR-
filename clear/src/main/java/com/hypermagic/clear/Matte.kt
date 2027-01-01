package com.hypermagic.clear

import android.opengl.GLES30.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.hypot

/**
 * The pictures the hand is put together from, on the GPU, anew for the very camera picture that is shown:
 * [SKIN] and [SMOOTH], small: how much each spot is skin, by its colour and near the bones that were found;
 * the surface ([HandShape]) drawn by [BODY] and [LIGHT]: where there is hand, and how the light falls on it.
 * [HAND] puts them together: the surface gives the outline, the camera the real skin, and where the camera
 * shows none (strong light, a shadow, a finger that moved on) the surface has the colour of the hand itself.
 */
class Matte {
    private val tex = IntArray(3); private val fbo = IntArray(3); private var ok = false
    private val buf = IntArray(2); private var vao = 0; private var corners = 0; private var put: java.nio.FloatBuffer? = null
    val body get() = tex[2]
    val soft get() = tex[1]
    val raw get() = tex[0]

    fun create(shape: HandShape) {
        glGenTextures(3, tex, 0); glGenFramebuffers(3, fbo, 0); ok = true
        for (i in 0..2) {
            val n = size(i)
            glBindTexture(GL_TEXTURE_2D, tex[i]); glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, n, n, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            for ((k, v) in listOf(GL_TEXTURE_MIN_FILTER to GL_LINEAR, GL_TEXTURE_MAG_FILTER to GL_LINEAR, GL_TEXTURE_WRAP_S to GL_CLAMP_TO_EDGE, GL_TEXTURE_WRAP_T to GL_CLAMP_TO_EDGE)) glTexParameteri(GL_TEXTURE_2D, k, v)
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[i]); glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex[i], 0)
            if (i == 2) {
                val d = IntArray(1); glGenRenderbuffers(1, d, 0); glBindRenderbuffer(GL_RENDERBUFFER, d[0]); glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, n, n)
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, d[0])
            }
            ok = ok && glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        val a = IntArray(1); glGenVertexArrays(1, a, 0); vao = a[0]; glBindVertexArray(vao); glGenBuffers(2, buf, 0)
        glBindBuffer(GL_ARRAY_BUFFER, buf[0])
        for ((k, n, at) in listOf(Triple(0, 3, 0), Triple(1, 3, 12), Triple(2, 1, 24))) { glEnableVertexAttribArray(k); glVertexAttribPointer(k, n, GL_FLOAT, false, 28, at) }
        val x = ByteBuffer.allocateDirect(shape.index.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().put(shape.index)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buf[1]); glBufferData(GL_ELEMENT_ARRAY_BUFFER, shape.index.size * 2, x.rewind(), GL_STATIC_DRAW); corners = shape.index.size
        glBindVertexArray(0); glBindBuffer(GL_ARRAY_BUFFER, 0)
        put = ByteBuffer.allocateDirect(shape.out.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }

    val ready get() = ok

    fun into(i: Int) { glBindFramebuffer(GL_FRAMEBUFFER, fbo[i]); val n = size(i); glViewport(0, 0, n, n); glDisable(GL_BLEND) }

    /** Draws the surface with the program in use. */
    fun surface(shape: HandShape) {
        into(2); glClearColor(0f, 0f, 0f, 0f); glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LESS); glDepthMask(true); glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glBindVertexArray(vao); glBindBuffer(GL_ARRAY_BUFFER, buf[0])
        val p = put!!; p.clear(); p.put(shape.out).rewind(); glBufferData(GL_ARRAY_BUFFER, shape.out.size * 4, p, GL_STREAM_DRAW)
        glDrawElements(GL_TRIANGLES, corners, GL_UNSIGNED_SHORT, 0); glDisable(GL_DEPTH_TEST); glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    companion object {
        private fun size(i: Int) = if (i == 2) 512 else 144

        /** The size of the palm, also when it is seen from a steep angle. [p]: x, y of the points. */
        fun palm(p: FloatArray): Float {
            fun d(a: Int, b: Int) = hypot(p[a * 2] - p[b * 2], p[a * 2 + 1] - p[b * 2 + 1])
            return maxOf(d(0, 9), d(0, 5), maxOf(d(0, 17), d(5, 17) * 1.3f)).coerceAtLeast(0.02f)
        }
        const val ARM = 2.6f

        const val BODY = """#version 300 es
layout(location=0) in vec3 aAt;
layout(location=1) in vec3 aFace;
layout(location=2) in float aHand;
uniform vec4 uBox;       // left, right, top, bottom
out vec3 vFace;
out float vHand;
void main() {
    vFace = aFace; vHand = aHand;
    gl_Position = vec4((aAt.x - uBox.x) / (uBox.y - uBox.x) * 2.0 - 1.0, (aAt.y - uBox.z) / (uBox.w - uBox.z) * 2.0 - 1.0, clamp(aAt.z / 1.6, 0.01, 0.99) * 2.0 - 1.0, 1.0);
}"""

        /** Red: light from above, green: how much the surface turns away, blue: fades behind the wrist. */
        const val LIGHT = """#version 300 es
precision highp float;
in vec3 vFace;
in float vHand;
out vec4 color;
void main() {
    vec3 n = normalize(vFace);
    float away = 1.0 - clamp(n.z, 0.0, 1.0);
    color = vec4(0.5 + 0.5 * dot(n, normalize(vec3(-0.25, 0.75, 0.6))), away * away, smoothstep(0.0, 1.0, vHand), 1.0);
}"""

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
uniform float uPalm;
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
    float core = 1.0 - smoothstep(0.05, 0.13, d), reach = 1.0 - smoothstep(0.27, 0.42, d);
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

        /** The shadow of the hand, taken from what lies under it: only windows have one. */
        const val SHADOW = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uImage;
uniform vec2 uGo;
out vec4 color;
void main() {
    float s = 0.0;
    for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) { vec4 t = texture(uImage, vUv - uGo + vec2(x, y) * 0.018); s += t.a * t.b; }
    vec2 e = smoothstep(vec2(0.0), vec2(0.06), min(vUv, 1.0 - vUv));
    color = vec4(vec3(s / 9.0 * 0.17 * e.x * e.y), 0.0);
}"""

        const val HAND = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vUv;
uniform samplerExternalOES uImage;
uniform sampler2D uSmall;   // how much is skin
uniform sampler2D uBody;    // the surface
uniform mat4 uTex;
uniform float uLight;
uniform vec3 uSkin;
uniform vec2 uLine;         // width of the outline
uniform vec4 uPicture;      // the camera picture in this box: left, top, right, bottom
out vec4 color;
void main() {
    vec4 b = texture(uBody, vUv); vec4 m = b * 2.0;
    for (int i = 0; i < 8; i++) { float a = float(i) * 0.7854; m += texture(uBody, vUv + vec2(cos(a), sin(a)) * uLine); }
    m /= 10.0;
    if (m.a < 0.02) { color = vec4(0.0); return; }
    vec4 t = m / m.a;                                  // the surface itself, also just outside it
    float line = smoothstep(0.22, 0.45, m.a) * (1.0 - smoothstep(0.62, 0.92, m.a));
    vec3 own = uSkin * (0.42 + 0.80 * t.r) * (1.0 - 0.35 * t.g);
    vec2 in4 = smoothstep(vec2(0.0), vec2(0.05), vUv - uPicture.xy) * smoothstep(vec2(0.0), vec2(0.05), uPicture.zw - vUv);
    float real = smoothstep(0.35, 0.75, texture(uSmall, vUv).a) * in4.x * in4.y;
    vec3 c = mix(own, texture(uImage, (uTex * vec4(vUv, 0.0, 1.0)).xy).rgb * (1.0 - 0.25 * t.g), real);
    c = mix(c, vec3(1.0), max(line * 0.8, 0.22 * smoothstep(0.55, 0.95, t.g)));
    float a = smoothstep(0.25, 0.55, m.a) * t.b;
    color = vec4(c * uLight * a, a);
}"""
    }
}
