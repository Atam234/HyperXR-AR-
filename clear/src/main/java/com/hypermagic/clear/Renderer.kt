package com.hypermagic.clear

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.Surface
import com.hyperxr.math.Quat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** What to draw this frame; filled by [ArActivity] on the GL thread just before drawing. */
class Scene {
    /** The head as the windows see it, see [Recline]; [room]: in the room itself. */
    val head = Quat(); val room = Quat()
    /** Magnifies everything the same, so the camera picture fills more of the view and windows still stick to the room. */
    var zoom = 1f
    var camera = false; var light = 1f
    /** A window: [stream] is the number of its page, or -1 for the video from the phone. [part]: the part of the picture that fills it: left, top, width, height, from 0 to 1. */
    class View { @JvmField var on = false; @JvmField var stream = 0; val area = Area(); val part = floatArrayOf(0f, 0f, 1f, 1f) }
    val views = Array(Desk.MOST) { View() }
    /** The number of the window in use, drawn over the others. */
    var front = 0
    /** Pages and videos turn see-through while a hand is up, so you see it. */
    var solid = 1f
    class Item(val sheet: Sheet, val area: Area = Area()) { var alpha = 1f; var on = false }
    val items = ArrayList<Item>()
    val mark = Area(); var markOn = false
    var cursorA = 0f; var cursorY = 0f; var cursor = 0f; var progress = 0f
    var turned = false
    /** The hand in the camera picture, and how far it moved since, as tangents. It is drawn over the windows; null = no hand. */
    @Volatile var hand: Found? = null
    @Volatile var handX = 0f; @Volatile var handY = 0f
    val eyeShift get() = 0.0175f   // half the distance between the eyes over the distance of the windows (1.8 m)
}

/**
 * Draws straight onto the phone's screen at its full resolution. Every surface is a fine mesh whose
 * corners are bent for the lens in the vertex shader, so nothing is drawn small and stretched
 * afterwards: that second pass is what makes phone VR blurry, and what costs the most.
 */
class Renderer(private val scene: Scene, val sky: Sky, private val bent: HandShape, private val before: (Renderer) -> Unit, private val ready: (camera: SurfaceTexture, pages: List<SurfaceTexture>, movie: SurfaceTexture) -> Unit) : GLSurfaceView.Renderer {
    class Stream { var tex = 0; var st: SurfaceTexture? = null; val waiting = java.util.concurrent.atomic.AtomicInteger(); @Volatile var has = false; val m = FloatArray(16); var stamp = 0L }
    /** A new picture of the room is there. */
    @Volatile var onCamera: () -> Unit = {}
    val camera = Stream(); val pages = Array(Desk.MOST) { Stream() }; val movie = Stream()
    @Volatile var lens = Lens(0.22f, 0.24f, 42f)
    @Volatile var eyesMm = 63f
    /** Pixels per millimetre of the real screen, and its width in pixels. */
    @Volatile var pxPerMm = 10.6f
    @Volatile var realWidth = 0
    /** Tangents of the camera picture, and the head rotation it was taken with (relative to now). */
    @Volatile var camTanX = 0.61f; @Volatile var camTanY = 0.46f
    val camTurn = Quat()
    /** 2: everything, 1: no sharpening and a simpler camera picture, 0: one sample per pixel. */
    @Volatile var quality = 2
    /** The phone is hot: as little work as possible, whatever [quality] says. */
    @Volatile var saving = false
    private val detail get() = if (saving) 0 else quality

    private var w = 0; private var h = 0
    private var mesh = 0; private var count = 0
    private var video = 0; private var sheet = 0; private var shape = 0; private var skin = 0; private var shadow = 0; private var around = 0; private var bake = 0; private var place = 0; private var cut = IntArray(2); private var body = 0
    private val matte = Matte(); private val box = FloatArray(4); private val points = FloatArray(42); private var handOn = false
    private val loc = HashMap<Int, HashMap<String, Int>>()
    private val rot = FloatArray(9); private val mat = FloatArray(16); private val tmp = FloatArray(16)
    private val q = Quat(); private val dot = Area()

    override fun onSurfaceCreated(gl: GL10?, c: EGLConfig?) {
        loc.clear()
        video = program(VS, VIDEO); sheet = program(VS, SHEET); shape = program(VS, SHAPE); around = program(AROUND, Sky.FS); bake = program(Sky.BAKE_VS, Sky.BAKE); sky.lost(); skin = program(VS, Matte.HAND); shadow = program(VS, Matte.SHADOW)
        cut = intArrayOf(program(Matte.VS, Matte.SKIN), program(Matte.VS, Matte.SMOOTH)); body = program(Matte.BODY, Matte.LIGHT); matte.create(bent)
        buildMesh()
        scene.items.forEach { it.sheet.lost() }
        for (s in listOf(camera, movie) + pages) {
            val id = IntArray(1); glGenTextures(1, id, 0); s.tex = id[0]; s.has = false; s.waiting.set(0)
            glBindTexture(OES, s.tex)
            glTexParameteri(OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            s.st = SurfaceTexture(s.tex).also { it.setOnFrameAvailableListener { _ -> s.waiting.incrementAndGet(); if (s === camera) onCamera() } }
        }
        ready(camera.st!!, pages.map { it.st!! }, movie.st!!)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height }

    private fun latch(s: Stream) {
        // pictures wait in a queue: taking only one after a slow frame would show an old one from then on
        val n = s.waiting.getAndSet(0); if (n == 0) return
        try { repeat(n.coerceAtMost(8)) { s.st?.updateTexImage() }; s.st?.getTransformMatrix(s.m); s.stamp = s.st?.timestamp ?: 0L; s.has = true } catch (_: RuntimeException) {}
    }

    /** Show every second step of the screen: an even 30 looks smoother than an uneven 40. */
    @Volatile var even = false

    override fun onDrawFrame(gl: GL10?) {
        EGL14.eglSwapInterval(EGL14.eglGetCurrentDisplay(), if (even && !scene.camera) 2 else 1)
        latch(camera); for (p in pages) latch(p); latch(movie)
        before(this)
        glDisable(GL_DEPTH_TEST); glDisable(GL_CULL_FACE)
        glBindVertexArray(mesh)
        makeHand(); place = if (scene.camera) 0 else sky.texture(::bake)
        // the alpha of the screen notes where windows are: only they get a shadow
        glViewport(0, 0, w, h); glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT)
        for (eye in 0..1) eye(eye)
        // nothing behind the app may shine through
        glColorMask(false, false, false, true); glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT); glColorMask(true, true, true, true)
        glBindVertexArray(0)
        val at = pacer.at(if (scene.camera && camera.has) camera.stamp else 0L, System.nanoTime())
        if (at != 0L) EGLExt.eglPresentationTimeANDROID(EGL14.eglGetCurrentDisplay(), EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW), at)
    }
    val pacer = Pacer()

    private var lastNs = 0L; private val skinNow = FloatArray(3)
    /** Bends the surface to the hand that was found, and finds the skin in the camera picture that is about to be shown. */
    private fun makeHand() {
        val s = scene.hand; val t = System.nanoTime(); val dt = ((t - lastNs) / 1e9f).coerceIn(0.001f, 0.2f); lastNs = t
        handOn = false
        if (s == null || !matte.ready) { bent.forget(); return }
        bent.bend(s, scene.handX, scene.handY, dt); bent.box.copyInto(box)
        if (box[1] - box[0] < 0.01f || box[2] - box[3] < 0.01f) return
        handOn = true; s.skin.copyInto(skinNow)
        now = body; glUseProgram(now); glUniform4f(at("uBox"), box[0], box[1], box[2], box[3]); matte.surface(bent)
        glBindVertexArray(mesh)
        for (i in 0..20) { points[i * 2] = s.p[i * 3] + scene.handX; points[i * 2 + 1] = s.p[i * 3 + 1] + scene.handY }
        for (i in 0..1) {
            now = cut[i]; glUseProgram(now); matte.into(i)
            glUniform1i(at("uImage"), 0)
            if (i == 0) {
                if (!camera.has) { glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT); continue }
                handMatrix(); glUniformMatrix4fv(at("uTex"), 1, false, mat, 0)
                glUniform4f(at("uBox"), box[0], box[1], box[2], box[3]); glUniform2fv(at("uP"), 21, points, 0); f("uPalm", Matte.palm(points)); draw(OES, camera.tex)
            } else draw(GL_TEXTURE_2D, matte.raw)
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
    }

    private fun bake(wide: Int, turn: Float, cube: Int) {
        val fb = IntArray(1); glGenFramebuffers(1, fb, 0); glBindFramebuffer(GL_FRAMEBUFFER, fb[0])
        glViewport(0, 0, Sky.SIDE, Sky.SIDE); glDisable(GL_BLEND)
        now = bake; glUseProgram(bake); glUniform1i(at("uImage"), 0); f("uYaw", turn)
        for (i in 0..5) {
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_CUBE_MAP_POSITIVE_X + i, cube, 0)
            glUniform1i(at("uSide"), i); draw(GL_TEXTURE_2D, wide)
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0); glDeleteFramebuffers(1, fb, 0)
    }

    private fun small(tex: Int) { glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, tex) }

    /** The part of the camera picture inside [box]. */
    private fun handMatrix() {
        cameraMatrix(); Matrix.translateM(mat, 0, 0.5f + box[0] / (2 * camTanX), 0.5f - box[2] / (2 * camTanY), 0f)
        Matrix.scaleM(mat, 0, (box[1] - box[0]) / (2 * camTanX), (box[2] - box[3]) / (2 * camTanY), 1f)
    }

    private fun eye(eye: Int) {
        glViewport(eye * (w / 2), 0, w / 2, h)
        glDisable(GL_BLEND)
        if (scene.camera && camera.has) {
            use(video, eye, camTurn, 0f)
            f("uFlat", 1f); glUniform4f(at("uArea"), 0f, 2 * camTanX, camTanY, -camTanY)
            f("uLight", scene.light); f("uSoft", 0.05f); f("uAlpha", 1f); f("uSharp", 0f); f("uFine", if (detail == 2) 1f else 0f); f("uRound", 0f)
            cameraMatrix(); glUniformMatrix4fv(at("uTex"), 1, false, mat, 0)
            glUniform2f(at("uHalf"), camTanX, camTanY)
            glColorMask(true, true, true, false); draw(OES, camera.tex); glColorMask(true, true, true, true)
        }
        if (place != 0) {
            use(around, eye, STILL, 0f)
            f("uFlat", 1f); glUniform4f(at("uArea"), 0f, 2 * SPAN, SPAN, -SPAN); 
            matrix(scene.room, rot); glUniformMatrix3fv(at("uLook"), 1, false, rot, 0)
            draw(GL_TEXTURE_CUBE_MAP, place)
        }
        glEnable(GL_BLEND); glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE)
        scene.head.conjugate(q)
        for (i in 0..scene.views.size) {
            // the window in use comes last, over the others
            val front = i == scene.views.size
            if (!front && i == scene.front) continue
            val v = scene.views[if (front) scene.front else i]; if (!v.on || !ahead(v.area)) continue
            val s = if (v.stream < 0) movie else pages[v.stream]; if (!s.has) continue
            use(video, eye, q, scene.eyeShift); area(v.area)
            f("uLight", if (front) 1f else 0.7f); f("uAlpha", scene.solid); f("uSoft", 0f); f("uSharp", if (detail == 2) 0.35f else 0f); f("uFine", if (detail >= 1) 1f else 0f); f("uRound", 0.02f / scene.zoom)
            Matrix.multiplyMM(tmp, 0, s.m, 0, FLIP, 0)
            v.part.let { Matrix.translateM(tmp, 0, it[0], it[1], 0f); Matrix.scaleM(tmp, 0, it[2], it[3], 1f) }
            System.arraycopy(tmp, 0, mat, 0, 16); glUniformMatrix4fv(at("uTex"), 1, false, mat, 0)
            draw(OES, s.tex)
        }
        for (i in scene.items) if (i.on && i.alpha > 0.02f) {
            val t = i.sheet.texture(); if (t == 0) continue
            use(sheet, eye, q, scene.eyeShift); area(i.area); f("uAlpha", i.alpha * (0.4f + 0.6f * scene.solid))
            draw(GL_TEXTURE_2D, t)
        }
        if (scene.markOn) {
            use(shape, eye, q, scene.eyeShift); area(scene.mark)
            f("uRing", 0f); f("uRound", 0.018f / scene.zoom); glUniform4f(at("uColor"), 0.12f, 0.33f, 0.31f, 0.38f)
            glDrawElements(GL_TRIANGLES, count, GL_UNSIGNED_SHORT, 0)
        }
        if (handOn) {
            // on the windows, a little below the hand
            // over a background, as far away as the windows, so a finger is seen where it points
            val shift = if (scene.camera) 0f else scene.eyeShift
            use(shadow, eye, camTurn, shift); handArea(); glUniform2f(at("uGo"), 0.025f, 0.05f)
            glBlendEquation(GL_FUNC_REVERSE_SUBTRACT); glBlendFuncSeparate(GL_DST_ALPHA, GL_ONE, GL_ZERO, GL_ONE)
            draw(GL_TEXTURE_2D, matte.body)
            glBlendEquation(GL_FUNC_ADD); glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE)
            use(skin, eye, camTurn, shift); handArea(); f("uLight", scene.light); glUniform3fv(at("uSkin"), 1, skinNow, 0)
            val wide = box[1] - box[0]; val tall = box[2] - box[3]
            glUniform2f(at("uLine"), 0.0065f / wide, 0.0065f / tall)
            glUniform4f(at("uPicture"), (-camTanX - box[0]) / wide, (box[2] - camTanY) / tall, (camTanX - box[0]) / wide, (box[2] + camTanY) / tall)
            handMatrix(); glUniformMatrix4fv(at("uTex"), 1, false, mat, 0)
            glUniform1i(at("uSmall"), 1); glUniform1i(at("uBody"), 2); small(matte.soft); glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, matte.body); draw(OES, camera.tex)
        }
        if (scene.cursor > 0.02f) {
            val r = 0.026f / scene.zoom
            dot.yaw = scene.cursorA; dot.width = 2 * r; dot.top = scene.cursorY + r; dot.bottom = scene.cursorY - r
            use(shape, eye, q, scene.eyeShift); area(dot)
            f("uRing", 1f); f("uTurn", scene.progress); f("uShow", scene.cursor)
            glDrawElements(GL_TRIANGLES, count, GL_UNSIGNED_SHORT, 0)
        }
    }

    private fun handArea() { f("uFlat", 1f); glUniform4f(at("uArea"), (box[0] + box[1]) / 2, box[1] - box[0], box[2], box[3]) }

    private val look = com.hyperxr.math.Vec3()
    /** Windows beside or behind the user cost nothing. */
    private fun ahead(a: Area): Boolean {
        scene.head.rotate(look.set(0f, 0f, -1f), look)
        val d = a.yaw - kotlin.math.atan2(look.x, -look.z)
        return kotlin.math.abs(look.y) > 0.8f || kotlin.math.abs(kotlin.math.atan2(kotlin.math.sin(d), kotlin.math.cos(d))) < a.width / 2 + 1.1f
    }

    private var now = 0
    private fun at(n: String): Int = loc.getOrPut(now) { HashMap() }.getOrPut(n) { glGetUniformLocation(now, n) }
    private fun f(n: String, v: Float) = glUniform1f(at(n), v)

    private fun use(p: Int, eye: Int, turn: Quat, shift: Float) {
        now = p; glUseProgram(p)
        matrix(turn, rot); glUniformMatrix3fv(at("uTurnHead"), 1, false, rot, 0)
        f("uEye", if (eye == 0) -shift else shift); f("uZoom", scene.zoom); f("uFlat", 0f)
        glUniform2f(at("uK"), lens.k1, lens.k2)
        val mm = pxPerMm * w / (if (realWidth > 0) realWidth else w)
        val half = w / 2f
        // the lens centres are [eyesMm] apart around the middle of the screen
        val centre = (if (eye == 0) half - eyesMm / 2 * mm else eyesMm / 2 * mm) / half * 2 - 1
        glUniform2f(at("uCentre"), centre, 0f)
        glUniform2f(at("uScale"), lens.screenToLensMm * mm / (half / 2), lens.screenToLensMm * mm / (h / 2f))
        glUniform1i(at("uImage"), 0)
    }

    private fun area(a: Area) {
        glUniform4f(at("uArea"), a.yaw, a.width, a.top, a.bottom)
        glUniform2f(at("uHalf"), a.width / 2, (a.top - a.bottom) / 2)
    }

    private fun draw(target: Int, tex: Int) {
        glActiveTexture(GL_TEXTURE0); glBindTexture(target, tex)
        glDrawElements(GL_TRIANGLES, count, GL_UNSIGNED_SHORT, 0)
    }

    /** Camera buffers are turned for a phone held upright; the phone lies on its side here. */
    private fun cameraMatrix() {
        val m = camera.m
        Matrix.setIdentityM(tmp, 0)
        if (kotlin.math.abs(m[1]) > kotlin.math.abs(m[0])) {
            tmp[0] = 0f; tmp[5] = 0f
            if (!scene.turned) { tmp[1] = 1f; tmp[4] = -1f; tmp[12] = 1f } else { tmp[1] = -1f; tmp[4] = 1f; tmp[13] = 1f }
        } else if (scene.turned) { tmp[0] = -1f; tmp[5] = -1f; tmp[12] = 1f; tmp[13] = 1f }
        val flipped = FloatArray(16)
        Matrix.multiplyMM(flipped, 0, FLIP, 0, tmp, 0)
        Matrix.multiplyMM(mat, 0, m, 0, flipped, 0)
    }

    private fun buildMesh() {
        val nx = 40; val ny = 24
        val v = ByteBuffer.allocateDirect((nx + 1) * (ny + 1) * 8).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (y in 0..ny) for (x in 0..nx) { v.put(x / nx.toFloat()); v.put(y / ny.toFloat()) }
        val i = ByteBuffer.allocateDirect(nx * ny * 12).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (y in 0 until ny) for (x in 0 until nx) {
            val a = (y * (nx + 1) + x).toShort(); val b = (a + 1).toShort(); val c = (a + nx + 1).toShort(); val d = (c + 1).toShort()
            i.put(a); i.put(c); i.put(b); i.put(b); i.put(c); i.put(d)
        }
        count = nx * ny * 6
        val id = IntArray(1); glGenVertexArrays(1, id, 0); mesh = id[0]; glBindVertexArray(mesh)
        val b = IntArray(2); glGenBuffers(2, b, 0)
        glBindBuffer(GL_ARRAY_BUFFER, b[0]); glBufferData(GL_ARRAY_BUFFER, v.capacity() * 4, v.rewind(), GL_STATIC_DRAW)
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, b[1]); glBufferData(GL_ELEMENT_ARRAY_BUFFER, i.capacity() * 2, i.rewind(), GL_STATIC_DRAW)
        glBindVertexArray(0)
    }

    private fun program(vs: String, fs: String): Int {
        fun one(type: Int, src: String): Int {
            val s = glCreateShader(type); glShaderSource(s, src); glCompileShader(s)
            val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + glGetShaderInfoLog(s) }
            return s
        }
        val p = glCreateProgram(); glAttachShader(p, one(GL_VERTEX_SHADER, vs)); glAttachShader(p, one(GL_FRAGMENT_SHADER, fs))
        glLinkProgram(p)
        val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "program: " + glGetProgramInfoLog(p) }
        return p
    }

    companion object {
        /** As far as a headset shows, as a tangent. */
        private const val SPAN = 1.7f
        private val STILL = Quat()
        private const val OES = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        private val FLIP = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)

        /** Column-major 3x3 of a rotation. */
        fun matrix(q: Quat, m: FloatArray) {
            val x = q.x; val y = q.y; val z = q.z; val w = q.w
            m[0] = 1 - 2 * (y * y + z * z); m[1] = 2 * (x * y + z * w); m[2] = 2 * (x * z - y * w)
            m[3] = 2 * (x * y - z * w); m[4] = 1 - 2 * (x * x + z * z); m[5] = 2 * (y * z + x * w)
            m[6] = 2 * (x * z + y * w); m[7] = 2 * (y * z - x * w); m[8] = 1 - 2 * (x * x + y * y)
        }

        private const val VS = """#version 300 es
layout(location=0) in vec2 aUv;
uniform vec4 uArea;       // yaw, width, top, bottom
uniform mat3 uTurnHead;   // world -> head
uniform float uFlat, uEye, uZoom;
uniform vec2 uK, uCentre, uScale;
out highp vec2 vUv;
void main() {
    vUv = aUv;
    float y = mix(uArea.z, uArea.w, aUv.y);
    float a = uArea.x + (aUv.x - 0.5) * uArea.y;
    vec3 p = uFlat > 0.5 ? vec3(uArea.x + (aUv.x - 0.5) * uArea.y, y, -1.0) : vec3(sin(a), y, -cos(a));
    vec3 v = uTurnHead * p;
    v.x -= uEye;
    if (v.z > -0.12) { gl_Position = vec4(0.0, 0.0, 2.0, 1.0); return; }
    vec2 t = v.xy / -v.z * uZoom;
    float d = length(t), s = d / (1.0 + uK.x * d);
    for (int i = 0; i < 7; i++) {
        float r = s * s;
        s -= (s * (1.0 + uK.x * r + uK.y * r * r) - d) / (1.0 + 3.0 * uK.x * r + 5.0 * uK.y * r * r);
    }
    gl_Position = vec4(uCentre + t * (d > 1e-5 ? s / d : 1.0) * uScale, 0.0, 1.0);
}"""

        /** The same, with the direction in the room: the graphics chip can fetch the picture ahead. */
        private val AROUND = VS.replace("out highp vec2 vUv;", "out highp vec2 vUv;\nout highp vec3 vWay;\nuniform mat3 uLook;   // head -> room")
            .replace("    vUv = aUv;", "    vUv = aUv;\n    vWay = uLook * vec3(uArea.x + (aUv.x - 0.5) * uArea.y, mix(uArea.z, uArea.w, aUv.y), -1.0);")

        private const val ROUND = """
uniform vec2 uHalf;
uniform float uRound;
float inside(vec2 uv) {
    vec2 d = abs(uv - 0.5) * 2.0 * uHalf - (uHalf - uRound);
    float o = length(max(d, 0.0)) - uRound;
    return clamp(0.5 - o / max(fwidth(o), 1e-6), 0.0, 1.0);
}"""

        /** Camera, pages and videos: four samples inside each screen pixel, so small text does not break up, then a light sharpening. */
        private const val VIDEO = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vUv;
uniform samplerExternalOES uImage;
uniform mat4 uTex;
uniform float uLight, uSoft, uSharp, uFine, uAlpha;
out vec4 color;$ROUND
vec3 at(vec2 uv) { return texture(uImage, (uTex * vec4(clamp(uv, 0.001, 0.999), 0.0, 1.0)).xy).rgb; }
void main() {
    vec2 dx = dFdx(vUv), dy = dFdy(vUv);
    vec3 c;
    if (uFine < 0.5) c = at(vUv);
    else c = (at(vUv + dx * 0.125 + dy * 0.375) + at(vUv - dx * 0.125 - dy * 0.375) + at(vUv + dx * 0.375 - dy * 0.125) + at(vUv - dx * 0.375 + dy * 0.125)) * 0.25;
    if (uSharp > 0.0) {
        vec3 wide = (at(vUv + dx) + at(vUv - dx) + at(vUv + dy) + at(vUv - dy)) * 0.25;
        c = clamp(c + (c - wide) * uSharp, 0.0, 1.0);
    }
    float a = 1.0;
    if (uSoft > 0.0) { vec2 e = smoothstep(vec2(0.0), vec2(uSoft), min(vUv, 1.0 - vUv)); a = e.x * e.y; }
    else a = inside(vUv);
    a *= uAlpha;
    color = vec4(c * uLight * a, a);
}"""

        private const val SHEET = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uImage;
uniform float uAlpha;
out vec4 color;
void main() { color = texture(uImage, vUv, -0.6) * uAlpha; }"""

        private const val SHAPE = """#version 300 es
precision highp float;
in vec2 vUv;
uniform vec4 uColor;
uniform float uRing, uTurn, uShow;
out vec4 color;$ROUND
void main() {
    if (uRing < 0.5) { color = uColor * inside(vUv); return; }
    vec2 p = vUv * 2.0 - 1.0; float r = length(p), w = fwidth(r);
    float dot_ = smoothstep(0.24 + w, 0.24 - w, r);
    float dark = smoothstep(0.38 + w, 0.38 - w, r) * 0.6;
    float ring = smoothstep(w, -w, abs(r - 0.78) - 0.12);
    float a = atan(p.x, -p.y) / 6.2831853; a = a < 0.0 ? a + 1.0 : a;
    ring *= step(a, uTurn) * step(0.001, uTurn);
    vec3 c = vec3(dot_) + vec3(0.30, 0.82, 0.78) * ring;
    color = vec4(c, max(max(dot_, dark), ring)) * uShow;
}"""
    }
}
