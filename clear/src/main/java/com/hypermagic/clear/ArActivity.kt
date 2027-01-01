package com.hypermagic.clear

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import com.hyperxr.assistant.LocalStep
import com.hyperxr.assistant.PageCommands
import com.hyperxr.assistant.RuntimeSnapshot
import com.hyperxr.assistant.WindowAction
import com.hyperxr.browser.UrlInput
import com.hyperxr.math.Quat
import com.hyperxr.math.Vec3
import com.hyperxr.viewers.ViewerCatalog
import com.hyperxr.voice.VoiceCommand
import com.hyperxr.voice.VoiceCommands
import org.json.JSONObject
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** The AR view: the room, one large window, and a bar of buttons under it, used by looking, by the headset's button or by voice. */
class ArActivity : Activity() {
    private enum class Mode { HOME, PAGE, MOVIE }

    private lateinit var prefs: Prefs
    private lateinit var head: Head
    private lateinit var eye: Eye
    private lateinit var hands: Hands
    private lateinit var headset: Headset
    /** A small phone (4 GB or less): what cannot be seen on its screen is left out from the start. */
    private val light by lazy { ActivityManager.MemoryInfo().let { getSystemService(ActivityManager::class.java).getMemoryInfo(it); it.totalMem < 4_600_000_000L } }
    private lateinit var knock: Knock
    private var knocks = 0
    private lateinit var gl: GLSurfaceView
    private lateinit var renderer: Renderer
    /** One window. [a], [y]: where it was put, away from straight ahead. */
    private inner class Win(val slot: Int) {
        val page: Page = Page(this@ArActivity, ::say) { on -> theater = on; bar() }
        @Volatile var mode = Mode.HOME
        @Volatile var theater = false
        val zoom = Zoom()
        @Volatile var a = 0f; @Volatile var y = 0f
        var used = 0L; var played = false
    }
    @Volatile private var wins: List<Win> = emptyList()
    /** The window in use: buttons, voice and the keyboard act on it. */
    @Volatile private lateinit var cur: Win
    private var pageTextures: List<SurfaceTexture> = emptyList()
    private val freed = LongArray(Desk.MOST)
    private val page get() = cur.page
    private lateinit var movie: Movie
    private lateinit var voice: Voice
    private val ui = Handler(Looper.getMainLooper())
    private val scene = Scene()
    private val home = Scene.Item(Sheet(1024, 580)); private val dock = Scene.Item(Sheet(1024, 344)); private val keys = Scene.Item(Sheet(1024, 530))
    /** The places to choose from. */
    private val places = Scene.Item(Sheet(1024, 640)); private val small by lazy { Sky.small(assets) }; private lateinit var sky: Sky

    // written on the UI thread, read while drawing
    private var mode: Mode get() = cur.mode; set(m) { cur.mode = m }
    @Volatile private var typing = false; set(v) { field = v; if (v) choosing = false }
    @Volatile private var choosing = false
    /** What there is to choose: apps, [appsAt] is the part of the list that is shown; else backgrounds. */
    private var listing = false; private var appsAt = 0
    private var theater: Boolean get() = cur.theater; set(t) { cur.theater = t }
    @Volatile private var size = 1f
    private val zoom get() = cur.zoom
    @Volatile private var view = 0
    @Volatile private var aspect = 4f / 3f
    @Volatile private var pressed = false
    @Volatile private var signed = false
    @Volatile private var lastUsed = 0L
    private var note = ""; private var cameraTexture: SurfaceTexture? = null
    private var resumed = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this); size = prefs.size; view = if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) 0 else 2
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        head = Head(this, debuggable && intent.getBooleanExtra("cam", false)); hands = Hands(this, head) { ui.post { say("Hand control does not work on this phone. Use the headset button") } }; eye = Eye(this, head, hands, light); hands.on = prefs.hands; hands.onAct = ::touched; voice = Voice(this)
        // the tap itself shakes the look a little: what was looked at just before counts
        knock = Knock(this, ui) { knocks++; Log.i(TAG, "knock"); // a tap on an earphone shakes the phone too: what the earphone sends counts then
            val at = SystemClock.uptimeMillis()
            if (!Headset.works && prefs.taps.isEmpty()) ui.postDelayed({ if (resumed && placing.done && headset.rawAt < at - 600) signed = true }, if (headset.connected) 450 else 0)
        }
        headset = Headset(this, ui, ::tapped)
        headset.learned = TapReader.read(prefs.taps)
        cur = Win(0); wins = listOf(cur)
        movie = Movie(this, { aspect = movie.aspect; bar() }, ::say)
        scene.items += listOf(home, dock, keys, places)
        sky = Sky(assets); if (view == 2) sky.show(prefs.sky)
        renderer = Renderer(scene, sky, HandShape(assets.open("hand/right.bin").use { it.readBytes() }), ::frame) { c, p, m -> runOnUiThread { surfaces(c, p, m) } }
        gl = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(Smooth(if (light) listOf(0) else listOf(4, 2, 0)))
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            if (light) renderer.quality = 1
            renderer.even = light
            // one picture of the room, one drawing: even steps, and no work for the same picture twice
            // drawn once its own rotation is measured, not guessed; if that takes too long, without
            val meet = Meet()
            renderer.onCamera = {
                val now = SystemClock.uptimeMillis(); cameraAt = now
                if (!head.byCamera || meet.picture(now)) requestRender()
                else { val t = meet.ticket; ui.postDelayed({ if (meet.late(t)) requestRender() }, Meet.LONGEST) }
            }
            head.followed = { if (meet.rotation(SystemClock.uptimeMillis())) requestRender() }
        }
        setContentView(gl)
        gl.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> optics(v.width) }
        drawHome(); bar(); drawKeys(); Phone.load(this) { drawHome(); if (choosing) drawPlaces() }
        intent.data?.let { playVideo(it) }
        if (debuggable) {
            val given = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context, i: android.content.Intent) { Phone.given = IShell.Stub.asInterface(i.extras?.getBinder("shell")); Log.i(TAG, "shell given") }
            }
            val f = android.content.IntentFilter(ShellTry.GIVE); val from = "android.permission.DUMP"
            registerReceiver(given, f, from, null, RECEIVER_EXPORTED)
        }
        test(intent)
    }

    /** Edges smoothed by the GPU itself, which costs little on phone chips. */
    private class Smooth(private val tries: List<Int>) : GLSurfaceView.EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, d: EGLDisplay): EGLConfig {
            for (alpha in listOf(8, 0)) for (samples in tries) {
                val want = intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, alpha, EGL10.EGL_RENDERABLE_TYPE, 0x40,
                    EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL10.EGL_SAMPLES, samples, EGL10.EGL_NONE)
                val out = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
                if (egl.eglChooseConfig(d, want, out, 1, n) && n[0] > 0) return out[0]!!
            }
            error("No OpenGL ES 3 screen")
        }
    }

    private fun optics(width: Int) {
        val m = resources.displayMetrics
        // some phones report nonsense here; then the density Android uses is closer
        val dpi = if (m.xdpi in m.densityDpi * 0.6f..m.densityDpi * 1.6f) m.xdpi else m.densityDpi.toFloat()
        val v = ViewerCatalog.byId(prefs.viewer) ?: ViewerCatalog.all.first()
        renderer.pxPerMm = dpi / 25.4f; renderer.realWidth = width; renderer.eyesMm = prefs.eyes
        renderer.lens = Lens(v.k1, v.k2, v.screenToLensMm)
    }

    @Volatile private var cameraAt = 0L
    /** The user was told once what the hand can do. */
    private var met = false
    /** A touch or a pinch waits to be pressed where it was made. */
    @Volatile private var touchAt: Hands.Palm? = null
    private val screen = Touchscreen()
    private fun touched(act: AirTouch.Act, at: Hands.Palm) {
        if (!placing.done) return
        when (act) {
            AirTouch.Act.PRESS -> touchAt = at
            AirTouch.Act.DOWN, AirTouch.Act.UP -> ui.post { if (!moving) { signAt = SystemClock.uptimeMillis(); flick(act == AirTouch.Act.DOWN) } }
            else -> Unit
        }
    }
    /** Off: the camera picture is not searched for a hand at all. */
    private fun setHands(on: Boolean) {
        prefs.hands = on; hands.on = on; eye.show(view < 2 || seeks); touchAt = null; met = false; drawHome(); bar()
        say(if (on) "Hands on. Point, then tap with the finger. Swipe to scroll" else "Hands off. Use the headset button")
    }
    private val heat by lazy { Heat(this) }; private var heatAt = 0L
    /** The phone became warmer or cooler: does less, and says what rests. */
    private fun cool() {
        val l = heat.level; val rested = hands.heat >= 2
        Log.i(TAG, "heat ${heat.now}, level $l")
        hands.heat = l; renderer.saving = l >= 2; eye.show(view < 2 || seeks)
        window.attributes = window.attributes.apply {
            // the light of the screen is a good part of the warmth; never brighter than it was
            screenBrightness = if (l < 2) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                else minOf(0.5f, runCatching { android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)).coerceAtLeast(0.1f)
        }
        val plug = if (heat.charging) " Unplug the charger." else ""
        if (l == 3) say("The phone is too hot. Stop for some minutes.$plug")
        else if (l == 2 && !rested) say((if (hands.on) "The phone is hot. Hands rest until it cools down." else "The phone is hot. The screen is darker until it cools down.") + plug)
        else if (l < 2 && rested) say("The phone is cooler" + if (hands.on) ". Hands work again" else "")
    }
    /** A hand is looked for, so the camera picture is needed for it. */
    private val seeks get() = hands.on && hands.heat < 2
    private var beats = 0
    /** Draws by the clock while the camera gives no pictures. */
    private val beat = object : Runnable {
        override fun run() {
            if (!resumed) return
            val byCamera = view < 2 && SystemClock.uptimeMillis() - cameraAt < 250
            val want = if (byCamera) GLSurfaceView.RENDERMODE_WHEN_DIRTY else GLSurfaceView.RENDERMODE_CONTINUOUSLY
            if (gl.renderMode != want) gl.renderMode = want
            val cm = hands.distance * 100
            if (!met && placing.done && note.isEmpty() && cm > 0) { met = true; say("Hand at %.0f cm. Point, then tap with the finger".format(cm)) }
            if (page.app != null && ++beats % 15 == 0) headset.again()
            if (SystemClock.uptimeMillis() - heatAt > 10_000) { heatAt = SystemClock.uptimeMillis(); if (heat.look()) cool() }
            ui.postDelayed(this, 200)
        }
    }

    private fun surfaces(c: SurfaceTexture, p: List<SurfaceTexture>, m: SurfaceTexture) {
        cameraTexture = c; pageTextures = p; wins.forEach { it.page.attach(p[it.slot]) }; movie.attach(m)
        if (resumed) { eye.stop(); eye.start(c, view < 2 || seeks) }
    }

    override fun onResume() {
        super.onResume()
        resumed = true; hideBars()
        val d = if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        head.rotation = d?.rotation ?: 1; scene.turned = head.rotation == 3
        // back after a while: the window waits in its place; only if the room is not recognised does it come to you
        if (placing.done && head.byCamera && head.frames > 0) { head.lose(); returned = SystemClock.uptimeMillis() } else { placing = Placing(); ahead() }
        head.start(); gl.onResume(); ui.removeCallbacks(beat); beat.run(); page.resume(); headset.start(); knock.start()
        ui.postDelayed({ if (resumed && headset.connected && note.isEmpty()) say("Headset connected. Tap the headset, or press its button") }, 4000)
        cameraTexture?.let { eye.start(it, view < 2 || seeks) }
        ui.postDelayed({ eye.error?.let { say(it) } }, 6000)
        lastUsed = SystemClock.uptimeMillis()
    }
    override fun onPause() {
        resumed = false; moving = false; headset.stop(); knock.stop(); report(); voice.cancel(); movie.play(false); page.pause()
        eye.stop(); head.stop(); gl.onPause()
        super.onPause()
    }
    /** What reached the app, shown on the first screen: a screenshot of it tells what does not work on a phone. */
    private fun report() {
        prefs.report = "Taps on the headset: $knocks (strongest %.1f, ${knock.readings} readings)\n".format(knock.finder.peak) +
            "Headset button: ${headset.count}, last: ${headset.heard}, connected: ${if (headset.connected) "yes" else "no"}\n" +
            "Battery: %.0f to %.0f degrees, heat ${heat.level}, charging: ${if (heat.charging) "yes" else "no"}\n".format(heat.first, heat.most) +
            "Turned: camera %.0f, sensor %.0f degrees, not matched ${head.unmatched} (${head.gapMs} ms)\n".format(head.byPicture, head.bySensor) +
            "Skin in sight: %.0f%%, light: $light, quality ${renderer.quality}${if (renderer.even) " even" else ""}\n".format(eye.skinShare * 100) +
            "Hand: ${if (hands.on) "on" else "off"}, looked ${hands.looks} times, seen ${hands.found}, used ${hands.acts}, %.0f ms each, at %.0f cm, depth sensor: ${if (eye.depthSensor) "yes" else "no"}\n".format(hands.costMs, hands.lastDistance * 100) +
            "Phone resting: ${head.held} of ${head.frames} pictures, shake %.2f, turn %.1f, ${head.sensorName}\n".format(head.rest.shake, Math.toDegrees(head.rest.turned.toDouble())) +
            "Picture: %.0f per second, camera ${eye.size}, tracking ${if (head.byCamera) "camera" else "sensor"} ${head.frames}, lost ${head.lost}\n".format(fps) +
            renderer.pacer.let { "Uneven steps: ${it.uneven * 100 / it.steps.coerceAtLeast(1)}%, before ${it.unevenBefore * 100 / it.steps.coerceAtLeast(1)}%" } +
            listOfNotNull(eye.error, hands.problem.ifEmpty { null }).joinToString("") { "\nProblem: $it" }
    }
    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        voice.cancel(); movie.close(); wins.forEach { it.page.release() }; eye.shutdown(); hands.shutdown(); head.shutdown(); sky.shutdown()
        super.onDestroy()
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.data?.let { playVideo(it) }; test(i) }
    private val debuggable get() = BuildConfig.TEST
    /** Test builds: adb types what would be said, or presses a button. */
    private fun test(i: Intent) {
        if (!debuggable) return
        eye.wide = i.getBooleanExtra("wide", eye.wide)
        nap = i.getIntExtra("nap", nap.toInt()).toLong(); hands.rest = i.getIntExtra("rest", hands.rest.toInt()).toLong()
        i.getStringExtra("points")?.split(';')?.forEachIndexed { n, s ->
            val (a, b) = if ('|' in s) s.split('|').map { l -> l.trim().split(',').map { it.toFloat() }.toFloatArray() } else listOf(FloatArray(0), FloatArray(0))
            ui.postDelayed({ Log.i(TAG, "window at %.2f %.2f".format(placeA, placeY)); hands.points = a to b }, n * i.getIntExtra("every", 7000).toLong())
        }
        // "press down@20;tap 0.4 0.8@40;hear Hello@50"
        i.getStringExtra("plan")?.split(';')?.forEach { p ->
            val w = p.substringBeforeLast('@').split(' ', limit = 2)
            ui.postDelayed({ Log.i(TAG, "plan $p"); when (w[0]) { "press" -> press(w[1]); "hear" -> heard(w[1]); "tap" -> w[1].split(' ').let { page.tap(it[0].toFloat(), it[1].toFloat()) } } }, p.substringAfterLast('@').toLong() * 1000)
        }
        if (i.hasExtra("heat")) { heat.pretend = i.getIntExtra("heat", 0).toFloat(); heatAt = 0L }
        i.getStringExtra("app")?.let { mode = Mode.PAGE; page.open(Phone.App("test", "Test", it)); bar() }
        i.getStringExtra("hand")?.let { hands.photo = android.graphics.BitmapFactory.decodeFile(it) }
        // "MIC@60;PRESS@120": what the headset sends, and after how many seconds
        i.getStringExtra("taps")?.split(';')?.forEach { p -> ui.postDelayed({ Log.i(TAG, "tap $p, window at %.2f %.2f".format(placeA, placeY)); tapped(Tap.valueOf(p.substringBefore('@'))) }, p.substringAfter('@').toLong() * 1000) }
        if (i.getBooleanExtra("tap", false)) ui.postDelayed({ knock.pretend() }, 20000)
        i.getStringExtra("say")?.let { command(it) }; i.getStringExtra("hear")?.let { heard(it) }; i.getStringExtra("press")?.let { press(it) }; i.getStringExtra("open")?.let { openPage(it) }
        Log.i(TAG, "fps %.0f, quality %d, byCamera %s, camera %s, error %s, yaw %.1f, seen %d, lost %d, placed %s, palm %s %.0f ms, at %.2f %.2f, searching %s".format(fps, renderer.quality, head.byCamera, eye.size, eye.error, Math.toDegrees(head.yaw.toDouble()), head.frames, head.lost, placing.done, hands.palm != null, hands.costMs, placeA, placeY, head.searching))
    }
    /** Test builds: time (ms) to leave the slow emulator between frames. */
    @Volatile private var nap = 0L
    override fun onWindowFocusChanged(on: Boolean) { super.onWindowFocusChanged(on); if (on) hideBars() }

    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars()); it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else @Suppress("DEPRECATION") {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    // ------------------------------------------------------------------ drawing (GL thread)
    private val dir = Vec3(); private val then = Quat(); private val back = Quat(); private var thenStamp = 0L; private var haveThen = false
    private val aim = Aim(); private var aimMode: Mode? = null
    private var lastA = 0f; private var lastY = 0f; private var movedAt = 0L
    private var lastNs = 0L; private var slowSum = 0f; private var slowN = 0; private var slowRuns = 0; private var warm = 0
    private var dockAlpha = 1f; private var cursor = 1f
    @Volatile var fps = 0f; private set

    // where the window was put, away from straight ahead
    private var placeA: Float get() = cur.a; set(v) { cur.a = v }
    private var placeY: Float get() = cur.y; set(v) { cur.y = v }
    /** The window in use comes straight ahead, and the others with it. */
    private fun ahead() { val c = cur; val a = c.a; val y = c.y; for (w in wins) { w.a = turn(w.a - a); w.y -= y } }
    /** From one window to the next, and another window that is looked at. */
    @Volatile private var step = 0f; @Volatile private var beside: Win? = null
    private val areas = Array(Desk.MOST) { Area() }
    private var held = false; private var gripA = 0f; private var gripY = 0f
    @Volatile private var signAt = 0L; @Volatile private var returned = 0L

    /** While an open palm is up, the window goes where the hand goes; lowered, it stays there. */
    private fun carry(dt: Float) {
        val p = if (placing.done) hands.palm else null
        if (p == null) {
            if (held) { held = false; put() } else if (moving && SystemClock.uptimeMillis() - movingSince > 30_000) put()
            return
        }
        lastUsed = SystemClock.uptimeMillis()
        // sitting up or lying down since the window was put: it comes in front of the face first
        if (!held && recline.lies(scene.room) != recline.lying) { fetched = p; recline.settle(scene.room); tell(); ahead() }
        if (p === fetched) return
        if (!held) { held = true; gripA = turn(placeA - p.a); gripY = placeY - p.y }
        val k = 1f - exp(-dt * 12f)
        placeA = turn(placeA + turn(p.a + gripA - placeA) * k)
        placeY += ((p.y + gripY).coerceIn(-0.6f, 0.9f) - placeY) * k
    }
    /** Move, or holding the earphone: the window goes where the user looks until the next press. UI thread. */
    private fun grab() {
        if (!placing.done) return
        beside?.let { if (it in wins) use(it) }
        movingSince = SystemClock.uptimeMillis(); looked = false; moving = true
        click(); say("Look where you want the window, then press to leave it")
    }
    /** What the headset sent. */
    private fun tapped(t: Tap) {
        if (moving) { signed = true; return }
        when (t) {
            Tap.PRESS -> signed = true
            Tap.MOVE -> grab()
            Tap.MIC -> if (TapReader.hold(Tap.MOVE in headset.learned.values, typing, facing) == Tap.MOVE) grab() else { click(); dictate() }
            else -> { signAt = SystemClock.uptimeMillis(); flick(t == Tap.DOWN) }
        }
    }
    private fun put() { moving = false; ui.post { say("The window stays here") } }
    /** The user looks at the window or its buttons. */
    @Volatile private var facing = false
    @Volatile private var looked = false
    /** The window goes along with the look until the next press. */
    @Volatile private var moving = false; @Volatile private var movingSince = 0L
    private fun turn(a: Float) = atan2(sin(a), cos(a))
    private fun centre() { toFace = true }
    /** To the front of the face, sitting or lying. */
    @Volatile private var toFace = false
    private val recline = Recline(); private var fetched: Hands.Palm? = null
    private fun tell() { hands.toWindows = recline.base.conjugate(Quat()) }

    @Volatile private var placing = Placing();

    private fun frame(r: Renderer) {
        val t = System.nanoTime(); val dt = if (lastNs == 0L) 0.016f else ((t - lastNs) / 1e9f).coerceIn(0.001f, 0.2f); lastNs = t
        if (nap > 0) Thread.sleep(nap) else pace(dt)
        val showCamera = view < 2
        head.pose(scene.room, if (showCamera && r.camera.has) r.camera.stamp else 0L)
        if (toFace) {
            toFace = false; ahead(); recline.settle(scene.room); tell()
            // lying, the windows turn with the head instead of the room
            if (!recline.lying) { head.recenter(); head.pose(scene.room, if (showCamera && r.camera.has) r.camera.stamp else 0L) }
        }
        recline.base.conjugate(back).mul(scene.room, scene.head).normalize()
        scene.zoom = if (showCamera) ZOOM else 1f
        scene.camera = showCamera; scene.light = if (view == 1) 0.4f else 1f
        r.camTanX = eye.tanX; r.camTanY = eye.tanY
        if (r.camera.has) {
            if (r.camera.stamp != thenStamp) { thenStamp = r.camera.stamp; haveThen = head.poseAt(eye.takenAt(thenStamp), then) || !showCamera && head.at(thenStamp, then) }
            if (haveThen) scene.room.conjugate(back).mul(then, r.camTurn).normalize() else r.camTurn.identity()
        }

        val c = cur; val m = c.mode; val z = 1f / scene.zoom; val big = m == Mode.MOVIE || c.theater
        carry(dt)
        scene.hand = hands.drawn; scene.handX = hands.goneX; scene.handY = hands.goneY
        scene.solid += ((if (moving) 0.7f else 1f) - scene.solid) * (dt * 6f).coerceAtMost(1f)
        fun put(a: Area, o: Win, width: Float, top: Float, bottom: Float) { a.yaw = o.a; a.width = width * z; a.top = top * z + o.y; a.bottom = bottom * z + o.y }
        /** Sets where a window is; returns its lower edge. */
        fun lay(o: Win, to: Area): Float {
            val watching = o.mode == Mode.MOVIE || o.theater
            val asp = if (o.mode == Mode.MOVIE) aspect else if (o.theater) 16f / 9f else if (o.mode == Mode.HOME) 1024f / 580f else o.page.w / o.page.h.toFloat()
            var w = windowWidth(showCamera, watching, o.mode == Mode.HOME, size, r.camTanX * scene.zoom, r.camTanY * scene.zoom * 2 * asp); var h = w / asp
            val tallest = (if (o.mode == Mode.PAGE && o.page.app != null) 0.88f else 1.05f) * size; if (h > tallest) { w *= tallest / h; h = tallest }
            val mid = if (watching) 0.06f else 0.12f
            put(to, o, w, mid + h / 2, mid - h / 2)
            return mid - h / 2
        }
        val all = wins
        val wide = max(windowWidth(showCamera, true, false, size, r.camTanX * scene.zoom, 9f), 1f) * z + 0.05f
        if (step > 0f && abs(wide - step) > 0.02f) { for (o in all) if (o !== c) o.a = Desk.spread(o.a, c.a, wide / step); step = wide } else if (step == 0f) step = wide
        for (v in scene.views) v.on = false
        for (o in all) if (o !== c) lay(o, areas[o.slot])
        val area = areas[c.slot]; val under = lay(c, area) - 0.03f; lay(c, home.area)
        for (i in listOf(dock, keys)) put(i.area, c, 1f, under, under - i.sheet.h / 1024f)
        // in front of the window, so the choice is where you look
        put(places.area, c, 0.96f, 0.36f, 0.36f - 0.96f * places.sheet.h / places.sheet.w)
        places.on = choosing && !typing; home.on = m == Mode.HOME && !places.on; keys.on = typing; dock.on = !typing && !choosing

        // where the middle of the view points
        scene.head.rotate(dir.set(0f, 0f, -1f), dir)
        var a = atan2(dir.x, -dir.z); var y = dir.y / max(hypot(dir.x, dir.z), 0.05f)
        val now = SystemClock.uptimeMillis()
        if (returned > 0 && (!head.searching || now - returned > 4000)) {
            if (head.searching) { placing = Placing(); ahead() }
            returned = 0
        }
        if (!placing.done) {
            val q = scene.room
            recline.settle(q); tell()
            if (!recline.lying) head.recenter()
            val yaw = head.yaw
            val roll = atan2(2 * (q.x * q.y + q.w * q.z), 1 - 2 * (q.x * q.x + q.z * q.z))
            placing.update(yaw, asin(q.rotate(Vec3(0f, 0f, -1f)).y.coerceIn(-1f, 1f)), roll, dt * 1000); lastUsed = now
        }
        if (abs(a - lastA) + abs(y - lastY) > 0.03f * z) { lastA = a; lastY = y; movedAt = now }

        // a finger that points counts instead of the look; the view itself still moves the zoom
        val lookA = a; val lookY = y
        val finger = if (placing.done && !moving && !held) touchAt ?: hands.point else null
        if (finger != null) { a = finger.a; y = finger.y; lastUsed = now; movedAt = now }
        if (touchAt != null) { touchAt = null; if (finger != null) pressed = true }

        val item = scene.items.firstOrNull { it.on && it.area.contains(a, y) && it.alpha > 0.15f }
            ?: if (finger == null || m == Mode.PAGE && area.contains(a, y)) null else scene.items.firstOrNull { it.on && it.alpha > 0.15f && it.area.near(a, y, 0.03f * z) }
        val button = if (finger == null) item?.sheet?.hit(item.area.u(a), item.area.v(y)) else item?.sheet?.near(item.area.u(a), item.area.v(y), 0.03f * z / item.area.width)
        val onWindow = m == Mode.PAGE && item == null && area.contains(a, y)
        val other = if (item != null || area.contains(a, y)) null else all.firstOrNull { it !== c && areas[it.slot].contains(a, y) }
        beside = other
        facing = item != null || other != null || area.contains(a, y)
        if (moving && !held && placing.done) {
            lastUsed = now
            if (!looked) { looked = true; gripA = turn(placeA - a); gripY = (placeY - y).coerceIn(-0.6f, 0.6f) }
            val from = placeY
            if (recline.follow(scene.room, a, dt)) Log.i(TAG, "lying ${recline.lying}")
            tell()
            val k = 1f - exp(-dt * 25f)
            placeA = turn(placeA + turn(a + gripA - placeA) * k)
            placeY += ((y + gripY).coerceIn(-0.6f, 0.9f) - placeY) * k
            // the cylinder turns: what stands beside the window rises and sinks with it
            if (recline.lying) for (o in all) if (o !== c) o.y += placeY - from
        }
        val going = held || moving
        // the part of the picture that fills the window
        val inside = !going && m != Mode.HOME && item == null && area.contains(lookA, lookY)
        c.zoom.look(if (inside) area.u(lookA) else null, if (inside) area.v(lookY) else null, dt)
        for (o in all) if (o.mode != Mode.HOME) scene.views[o.slot].let { v ->
            val isPage = o.mode == Mode.PAGE; val t = o.zoom.times
            val pw = if (isPage) o.page.w / o.page.fullW.toFloat() else 1f; val ph = if (isPage) o.page.h / o.page.fullH.toFloat() else 1f
            v.part[0] = o.zoom.pageU(0f) * pw; v.part[1] = o.zoom.pageV(0f) * ph; v.part[2] = pw / t; v.part[3] = ph / t
            areas[o.slot].let { v.area.yaw = it.yaw; v.area.width = it.width; v.area.top = it.top; v.area.bottom = it.bottom }
            v.stream = if (isPage) o.slot else -1; v.on = true
        }
        scene.front = c.slot
        // the button, or the point, that a tap presses
        val hand = hands.seen && finger == null
        val inMovie = m == Mode.MOVIE && item == null && area.contains(a, y)
        val touched = button?.id ?: if (onWindow) PAGE else if (inMovie) "play" else if (other != null) "win:${other.slot}" else null
        when (val t = screen.update(finger != null && hands.one, a, y, touched == PAGE, dt * 1000)) {
            // counts where the finger was held before the tap
            AirTouch.Act.PRESS -> touchAt = Hands.Palm(screen.a, screen.y)
            AirTouch.Act.DOWN, AirTouch.Act.UP -> ui.post { flick(t == AirTouch.Act.DOWN) }
            else -> Unit
        }
        if (aimMode != m) { aimMode = m; aim.clear() }
        aim.update(touched, a, y, if (onWindow) 0.03f * z else 0f, hand, dt * 1000)
        val sign = signed; signed = false
        val shown = if (hand || now - signAt < 350) aim.key ?: button?.id else button?.id
        scene.markOn = going
        if (going) area.let { scene.mark.yaw = it.yaw; scene.mark.width = it.width; scene.mark.top = it.top; scene.mark.bottom = it.bottom }
        else if (other != null && button == null) { scene.markOn = true; areas[other.slot].let { scene.mark.yaw = it.yaw; scene.mark.width = it.width; scene.mark.top = it.top; scene.mark.bottom = it.bottom } }
        else if (shown != null) for (i in scene.items) if (i.on) i.sheet.buttons.firstOrNull { it.id == shown }?.let { b ->
            val g = i.area; val s = i.sheet; val th = g.top - g.bottom
            scene.markOn = true
            scene.mark.yaw = g.yaw + (b.box.centerX() / s.w - 0.5f) * g.width; scene.mark.width = b.box.width() / s.w * g.width
            scene.mark.top = g.top - b.box.top / s.h * th; scene.mark.bottom = g.top - b.box.bottom / s.h * th
        }
        if ((pressed || sign) && moving) {
            // the end of the hold itself does not count
            pressed = false; if (now - movingSince > 600) { signAt = now; click(); put() }
        }
        else if (pressed || sign) {
            // the headset's button presses at once what is looked at; a tap, what was looked at just before it
            val key = if (sign) aim.key ?: button?.id else button?.id ?: if (onWindow) PAGE else if (inMovie) "play" else if (other != null) "win:${other.slot}" else null
            pressed = false; lastUsed = now; signAt = now
            if (key != null) {
                click()
                if (key == PAGE) { if (sign) tapPage(aim.a, aim.y) else tapPage(a, y) } else act(key)
            } else if (sign) ui.post { say("Look at a button or a page first, then tap") }
        }
        val point = hand && aim.key == PAGE && !held
        scene.cursorA = if (point) aim.a else a; scene.cursorY = if (point) aim.y else y
        val turn = if (now - signAt < 350) 1f else if (held) 0f else if (hands.pinched) 1f else hands.grip
        scene.progress = turn
        val busy = button != null || now - movedAt < 2500 || turn > 0f
        // with the hands on, the finger is the pointer: no dot in the way
        cursor += ((if (busy && !seeks && !(big && item == null)) 1f else 0f) - cursor) * (dt * 6f).coerceAtMost(1f); scene.cursor = cursor

        // the bar steps back while something is watched
        val near = abs(turn(a - placeA)) < 0.62f * z && y < dock.area.top + 0.05f * z && y > dock.area.bottom - 0.15f * z
        val want = if (m == Mode.HOME || near || now - lastUsed < 3500) 1f else if (big) 0f else 0.3f
        dockAlpha += (want - dockAlpha) * (dt * 5f).coerceAtMost(1f); dock.alpha = dockAlpha
    }

    /**
     * Keeps the picture smooth: only when the phone cannot hold it is less work done per pixel. The
     * resolution always stays that of the screen.
     */
    private fun pace(dt: Float) {
        fps += (1f / dt - fps) * 0.05f
        if (warm++ < 300) return   // the first seconds are always uneven
        slowSum += dt; slowN++
        if (slowN < 150) return
        val avg = slowSum / slowN; slowSum = 0f; slowN = 0
        slowRuns = if (avg > if (view < 2) 1f / 27f else if (renderer.even) 1f / 26f else 1f / 45f) slowRuns + 1 else 0
        if (slowRuns < 2) return
        // even steps first: they help more than less detail does
        if (view == 2 && !renderer.even) { renderer.even = true; slowRuns = 0; warm = 180; Log.i(TAG, "even at ${1 / avg} fps"); return }
        if (renderer.quality == 0) return
        slowRuns = 0; warm = 180; renderer.quality--
        Log.i(TAG, "quality ${renderer.quality} at ${1 / avg} fps")
    }

    private fun tapPage(a: Float, y: Float) {
        val u = zoom.pageU(areas[cur.slot].u(a)); val v = zoom.pageV(areas[cur.slot].v(y))
        lastUsed = SystemClock.uptimeMillis()
        ui.post { page.tap(u, v); ui.postDelayed({ checkField() }, 700) }
    }
    /** A short sound: the press was understood. */
    private fun click() { ui.post { sound.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, 0.7f) } }
    private val sound by lazy { getSystemService(AudioManager::class.java) }
    private fun act(id: String) { ui.post { press(id) } }

    // ------------------------------------------------------------------ buttons (UI thread)
    private fun press(id: String) {
        Log.i(TAG, "press $id")
        when {
            id.startsWith("app:") -> openApp(id.removePrefix("app:"))
            // the app itself when it can be shown, else its website
            id == "web:tiktok" && Phone.step(this) == Phone.Step.READY && Phone.component(this, Phone.TIKTOK) != null -> openApp(Phone.TIKTOK.id)
            id.startsWith("web:") -> TILES.firstOrNull { it.id == id }?.let { openPage(it.url) }
            id.startsWith("video:") -> prefs.videos.getOrNull(id.removePrefix("video:").toInt())?.let { playVideo(Uri.parse(it.first)) }
            id.startsWith("win:") -> wins.firstOrNull { it.slot == id.removePrefix("win:").toInt() }?.let { use(it) }
            id.startsWith("sky:") -> place(id.removePrefix("sky:"))
            id.startsWith("key:") -> page.type(id.removePrefix("key:"))
            else -> when (id) {
                "home" -> goHome()
                "loud" -> headset.louder()
                "hands" -> setHands(!prefs.hands)
                "new" -> newWindow()
                "close" -> closeWindow()
                "back" -> if (!page.back()) goHome()
                "up" -> page.scroll(false)
                "down" -> page.scroll(true)
                "voice" -> listen()
                "mic" -> dictate()
                "keys" -> { typing = true; drawKeys() }
                "hide" -> { typing = false }
                "space" -> page.type(" ")
                "del" -> page.key(KeyEvent.KEYCODE_DEL)
                "clear" -> page.clearText()
                "enter" -> { page.key(KeyEvent.KEYCODE_ENTER); typing = false }
                "smaller" -> { size = (size - 0.1f).coerceAtLeast(0.7f); prefs.size = size }
                "bigger" -> { size = (size + 0.1f).coerceAtMost(1.4f); prefs.size = size }
                "zoom" -> { zoom.next(); bar() }
                "view" -> { setView((view + 1) % 3); if (view == 2) choose() }
                "sky" -> choose()
                "apps" -> { typing = false; listing = true; appsAt = 0; choosing = true; drawPlaces() }
                "before", "after" -> { appsAt += if (id == "after") 1 else -1; drawPlaces() }
                "camera" -> { choosing = false; setView(0) }
                "done" -> { choosing = false; bar() }
                "move" -> grab()
                "center" -> { moving = false; centre() }
                "play" -> { movie.toggle() }
                "less" -> movie.skip(-10_000)
                "more" -> movie.skip(10_000)
            }
        }
    }

    /** Down or up: the next video or more of the page; in a full screen video, ten seconds. */
    private fun flick(down: Boolean) {
        if (choosing && listing) return press(if (down) "after" else "before")
        if (!placing.done || typing || choosing) return
        Log.i(TAG, "flick $down")
        when {
            mode == Mode.HOME -> return say("Open YouTube or TikTok first, then scroll")
            mode == Mode.MOVIE -> movie.skip(if (down) 10_000 else -10_000)
            theater -> page.skip(down)
            else -> page.scroll(down)
        }
        click()
    }

    // ------------------------------------------------------------------ several windows (UI thread)
    /** Another window comes into use where it is; the one used so far stops and keeps its picture. */
    private fun use(w: Win) {
        val o = cur; if (w === o) return
        run++; typing = false; moving = false; o.used = SystemClock.uptimeMillis()
        if (o.mode == Mode.MOVIE) { o.played = movie.playing; movie.play(false) }
        cur = w; w.used = Long.MAX_VALUE
        if (o.mode == Mode.HOME) drop(o) else o.page.sleep()   // an empty window does not stay
        w.page.wake(); if (w.mode == Mode.MOVIE && w.played) movie.play(true)
        // pages take most of the memory: a small phone keeps three, the others load again when used
        Desk.tooMany(wins.filter { it.page.loaded && it !== w }, if (light) 2 else Desk.MOST) { it.used }.forEach { it.page.unload() }
        lastUsed = SystemClock.uptimeMillis(); bar()
        Log.i(TAG, "windows ${wins.joinToString { "${it.slot}${if (it === cur) "*" else ""} ${it.mode} at %.2f".format(it.a) + if (it.page.loaded) " loaded" else "" }}")
    }
    private fun drop(w: Win) {
        wins = wins - w; if (w.mode == Mode.MOVIE) movie.close()
        w.page.release(); freed[w.slot] = SystemClock.uptimeMillis()
        gl.queueEvent { renderer.pages[w.slot].let { it.has = false; it.waiting.set(0) } }
    }
    private fun newWindow() {
        if (mode == Mode.HOME) return say("This window is empty. Choose what to open in it")
        if (wins.size >= Desk.MOST) return say("${Desk.MOST} windows are open. Close one first")
        val o = cur
        val w = Win((0 until Desk.MOST).filter { s -> wins.none { it.slot == s } }.minByOrNull { freed[it] }!!)
        pageTextures.getOrNull(w.slot)?.let { w.page.attach(it) }
        w.a = o.a; w.y = o.y
        o.a = Desk.beside(o.a, wins.filter { it !== o }.map { it.a }, if (step > 0f) step else 0.8f)
        val left = turn(o.a - w.a) < 0
        wins = wins + w; use(w); drawHome()
        say("New window. The other one is on the " + if (left) "left" else "right")
    }
    private fun closeWindow() {
        val o = cur; val n = wins.filter { it !== o }.maxByOrNull { it.used } ?: return goHome()
        // the last one used comes here, so you do not have to look for it
        n.a = o.a; n.y = o.y; use(n)
        if (o in wins) drop(o); bar(); say("Closed. Windows open: ${wins.size}")
    }
    private fun closeOthers() { wins.filter { it !== cur }.forEach(::drop); bar() }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // the phone runs out of memory: better one page that has to load again than an app that is closed
        if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_MODERATE) wins.forEach { if (it !== cur) it.page.unload() }
    }

    private fun setView(v: Int) { view = v; renderer.even = light; eye.show(v < 2 || seeks); sky.show(if (v == 2) prefs.sky else Sky.NONE); if (v < 2) choosing = false; drawHome(); bar() }
    /** Another place around you; the choice stays open to try the next one. */
    private fun place(id: String) { prefs.sky = id; if (view == 2) { sky.show(id); bar() } else setView(2); if (choosing) drawPlaces() }
    private fun choose() { if (view != 2) setView(2); typing = false; listing = false; choosing = true; drawPlaces() }
    private fun drawApps() {
        val pages = Phone.all.chunked(15); appsAt = appsAt.coerceIn(0, maxOf(0, pages.size - 1))
        val now = pages.getOrElse(appsAt) { emptyList() }
        places.sheet.draw(Sheet.grid(now.map { "app:${it.id}" to it.name }, 5, 24f, 60f, 1000f, 540f, rows = 3) + Sheet.grid(listOf("before" to "Previous", "after" to "Next", "done" to "Done"), 3, 24f, 554f, 1000f, 620f),
            note = note.ifEmpty { if (pages.isEmpty()) "Reading your apps…" else "Choose an app, ${appsAt + 1} of ${pages.size}" }, strong = setOf("done"),
            pictures = now.mapNotNull { a -> Phone.icon(a.id)?.let { "app:${a.id}" to it } }.toMap())
        Phone.icons(this, now.map { it.id }) { if (choosing && listing) drawApps() }
    }
    private fun drawPlaces() {
        if (listing) return drawApps()
        val cells = (Sky.ALL.map { it.id to it.name } + (Sky.NONE to "Black")).map { "sky:${it.first}" to it.second }
        places.sheet.draw(Sheet.grid(cells, 5, 24f, 60f, 1000f, 540f) + Sheet.grid(listOf("camera" to "Camera on", "done" to "Done"), 2, 24f, 554f, 1000f, 620f),
            note = note.ifEmpty { "Choose a background" }, strong = setOf("sky:${prefs.sky}", "done"), pictures = small)
    }
    private fun goHome() { run++; if (mode == Mode.MOVIE) movie.close(); page.pause(); typing = false; choosing = false; mode = Mode.HOME; theater = false; zoom.set(1f); drawHome(); bar() }

    private fun openPage(url: String) { if (mode == Mode.MOVIE) movie.close(); page.resume(); mode = Mode.PAGE; typing = false; choosing = false; zoom.set(1f); page.open(url); bar() }
    private fun openApp(id: String) {
        val x = Phone.find(id) ?: return
        if (Phone.component(this, x) == null) return say("Install the ${x.name} app on this phone first")
        if (Phone.step(this) != Phone.Step.READY) return say("Go to the first screen of this app and press Connect my apps")
        // an app can be open only once: go to the window that has it
        wins.firstOrNull { it.mode == Mode.PAGE && it.page.app?.id == x.id }?.let { if (it !== cur) use(it) else page.resume(); return }
        if (mode == Mode.MOVIE) movie.close()
        mode = Mode.PAGE; theater = false; typing = false; choosing = false; zoom.set(1f); page.open(x); bar(); say("Opening ${x.name}")
    }
    private fun playVideo(u: Uri) { wins.firstOrNull { it.mode == Mode.MOVIE }?.let { use(it) }; page.pause(); typing = false; aspect = 16f / 9f; mode = Mode.MOVIE; zoom.set(1f); movie.open(u); bar() }

    /** A text field took the focus: the keyboard comes by itself. */
    private fun checkField() { if (mode == Mode.PAGE) page.find(JSONObject().put("op", "field")) { if (it?.optBoolean("focused") == true) { typing = true; drawKeys() } } }

    private fun say(t: String) {
        Log.i(TAG, "say $t")
        note = t; lastUsed = SystemClock.uptimeMillis(); bar()
        ui.removeCallbacks(quiet); ui.postDelayed(quiet, 7000)
    }
    private val quiet = Runnable { note = ""; bar() }

    private fun drawHome() {
        val cells = TILES.map { it.id to it.name } + Phone.home(prefs.apps).map { a -> "app:${a.id}" to if (TILES.any { it.name == a.name }) "${a.name} app" else a.name } + ("apps" to "All my apps") + prefs.videos.take(3).mapIndexed { i, v -> "video:$i" to v.second }
        home.sheet.draw(Sheet.grid(cells, 3, 40f, 140f, 984f, 545f), "HyperMagic Clear", if (prefs.hands) "Point at a button, then tap with the finger, or tap the headset" else "Look at a button and tap the headset with a finger", big = true)
    }

    private fun bar() {
        if (typing) drawKeys()
        if (choosing) drawPlaces()
        val v = "view" to listOf("Camera on", "Camera dim", "Camera off")[view]
        val h = listOfNotNull(("sky" to "Background").takeIf { view == 2 }, "hands" to if (prefs.hands) "Hands on" else "Hands off")
        val cells = when (mode) {
            Mode.HOME -> listOf("voice" to "Voice", "mic" to "Search mic", v, "move" to "Move", "center" to "Center", "smaller" to "Smaller", "bigger" to "Bigger") + h + if (wins.size > 1) listOf("close" to "Close window") else emptyList()
            Mode.PAGE -> listOf("home" to "Home", "back" to "Back", "up" to "Up", "down" to "Down", "mic" to "Type mic", "keys" to "Keyboard", "voice" to "Voice", v, "move" to "Move", "center" to "Center", "smaller" to "Smaller", "bigger" to "Bigger", "zoom" to zoom.label, "loud" to "Louder", "new" to "New window", "close" to "Close window") + h
            Mode.MOVIE -> listOf("home" to "Home", "less" to "− 10 s", "play" to if (movie.playing) "Pause" else "Play", "more" to "+ 10 s", "voice" to "Voice", v, "move" to "Move", "center" to "Center", "smaller" to "Smaller", "bigger" to "Bigger", "zoom" to zoom.label, "loud" to "Louder", "new" to "New window", "close" to "Close window") + h
        }
        dock.sheet.draw(Sheet.grid(cells, if (mode == Mode.PAGE) 5 else 4, 24f, 60f, 1000f, 324f), note = note, strong = lit())
    }

    private fun drawKeys() {
        val rows = listOf("1234567890", "qwertyuiop", "asdfghjkl@", "zxcvbnm.-_").flatMap { r -> r.map { "key:$it" to it.toString() } }
        keys.sheet.draw(Sheet.grid(rows, 10, 20f, 58f, 1004f, 354f, gap = 8f) +
            Sheet.grid(listOf("mic" to "Type mic", "clear" to "Clear", "hide" to "Hide"), 3, 20f, 366f, 1004f, 436f, gap = 8f) +
            Sheet.grid(listOf("space" to "Space", "del" to "Delete", "enter" to "Enter"), 3, 20f, 444f, 1004f, 514f, gap = 8f),
            note = note.ifEmpty { "Press Type mic and speak, or look at a letter and tap the headset" }, strong = lit() + "enter")
    }

    /** The microphones. */
    private fun lit() = setOf("voice", "mic")

    // ------------------------------------------------------------------ the headset's button, controllers, keyboards
    override fun dispatchTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN) pressed = true; return true }
    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) pressed = true
        headset.motion(e)
        if (e.actionMasked == MotionEvent.ACTION_SCROLL && mode == Mode.PAGE) page.scroll(e.getAxisValue(MotionEvent.AXIS_VSCROLL) < 0)
        return true
    }
    private var typedAt = -100_000L
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (headset.key(e)) return true
        // volume up presses, of a small remote or of the phone itself; volume down stays what it is
        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP) { if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) headset.volumeKey(); return true }
        if (e.isPrintingKey && e.keyCode != KeyEvent.KEYCODE_SPACE) typedAt = SystemClock.uptimeMillis()
        if (headset.remote(e, SystemClock.uptimeMillis() - typedAt < 60_000)) return true
        if (mode == Mode.PAGE && e.source and InputDevice.SOURCE_KEYBOARD == InputDevice.SOURCE_KEYBOARD && (e.isPrintingKey || e.keyCode in EDIT)) { page.hardwareKey(e); return true }
        return super.dispatchKeyEvent(e)
    }

    // ------------------------------------------------------------------ voice
    private fun listen() = hear { command(it) }

    private fun hear(then: (String) -> Unit) {
        if (voice.listening) return
        run++
        val was = movie.playing; movie.play(false)
        fun show(t: String) { say(t); ui.removeCallbacks(quiet) }
        show("Listening…")
        voice.listen({ show("$it…") }) { text, why -> if (was) movie.play(true); if (text.isNullOrBlank()) say(why) else then(text) }
    }

    /** What is said becomes text: in the page's text field, or from Home a Google search. */
    private fun dictate() {
        if (mode != Mode.PAGE) return hear(::heard)
        page.field { if (it == "password") say("Use the keyboard for passwords") else hear(::heard) }
    }

    private fun heard(text: String) {
        val id = ++run
        if (mode != Mode.PAGE) { openPage("https://www.google.com/search?q=" + Uri.encode(text)); return say("Searching for “$text”") }
        focusField(id, SystemClock.uptimeMillis() + 8_000) {
            page.field { kind ->
                if (kind == "password") return@field say("Use the keyboard for passwords")
                page.dictate(text)
                // a search starts by itself; a message waits for you to send it
                if (kind == "search") { typing = false; say("Searching for “$text”"); ui.postDelayed({ if (id == run) page.key(KeyEvent.KEYCODE_ENTER) }, 400) }
                else say("Typed “$text”")
            }
        }
    }

    /** Runs [then] once a text field of the page has the focus, tapping the best one if none has. */
    private fun focusField(id: Int, until: Long, then: () -> Unit) {
        // in an app the text goes where the cursor is
        if (page.app != null) return then()
        look(JSONObject().put("op", "field"), id, until) { r ->
            if (r == null) return@look say("There is no text field on this page")
            if (r.optBoolean("focused")) return@look then()
            page.tap(r.optDouble("x").toFloat(), r.optDouble("y").toFloat())
            fun wait() {
                ui.postDelayed({
                    if (id == run) page.find(JSONObject().put("op", "field")) { f ->
                        if (id != run) Unit
                        else if (f?.optBoolean("focused") == true) then()
                        else if (SystemClock.uptimeMillis() > until) say("The text field did not open")
                        else wait()
                    }
                }, 300)
            }
            wait()
        }
    }

    private fun snapshot() = RuntimeSnapshot(apps = (TILES.map { it.id to it.name } + (Phone.all + Phone.FIRST).map { "app:${it.id}" to it.name }).distinctBy { it.second.lowercase() }.map { VoiceCommands.Named(it.first, it.second) })

    fun command(text: String) {
        Regex("""\b(?:hands?|kamay)\b.*\b(on|off)\b|\b(on|off)\b.*\b(?:hands?|kamay)\b""").find(text.lowercase())?.let { return setHands("on" in it.groupValues.drop(1)) }
        Sky.said(text)?.let { if (it.isEmpty()) choose() else { place(it); say("Background: " + (Sky.ALL.firstOrNull { p -> p.id == it }?.name ?: "Black")) }; return }
        when (Desk.said(text)) {
            Desk.Said.NEW -> return newWindow()
            Desk.Said.CLOSE -> return closeWindow()
            Desk.Said.CLOSE_ALL -> { closeOthers(); goHome(); return say("All windows are closed") }
            null -> Unit
        }
        if (mode != Mode.HOME && zoom.said(text)) return say(zoom.label)
        say("“$text”")
        val steps = PageCommands.parse(text, snapshot(), if (mode == Mode.PAGE) page.url else "")
        if (steps == null) say("Try: “Open YouTube”, “Search for SpongeBob”, “Click the first video”") else steps(steps, 0, ++run, false)
    }

    /** Changes when something else is asked, which ends the steps still waiting. */
    private var run = 0

    private fun steps(all: List<LocalStep>, i: Int, id: Int, fresh: Boolean) {
        if (id != run || i >= all.size) return
        val more = i < all.lastIndex
        fun next(waitMs: Long) = ui.postDelayed({ steps(all, i + 1, id, false) }, waitMs).let { }
        fun nextPage() { if (more) loaded(id, SystemClock.uptimeMillis()) { steps(all, i + 1, id, true) } }
        fun press(q: JSONObject, lost: () -> Unit) {
            if (mode != Mode.PAGE) return say("Open a page first, for example: “Open YouTube”")
            look(q, id, SystemClock.uptimeMillis() + if (fresh) 20_000 else 5_000) { r ->
                if (r == null) return@look lost()
                page.tap(r.optDouble("x").toFloat(), r.optDouble("y").toFloat()); say("Pressed “${r.optString("name")}”"); nextPage()
            }
        }
        when (val s = all[i]) {
            is LocalStep.Page -> { openPage(s.url); say("Opening ${s.what}"); nextPage() }
            is LocalStep.Launcher -> {
                when (val c = s.cmd) {
                    is VoiceCommand.OpenApp -> { press(c.appId); say("Opening ${c.title}"); return nextPage() }
                    is VoiceCommand.Search -> { openPage(UrlInput.resolve(c.query)); say("Searching for “${c.query}”"); return nextPage() }
                    VoiceCommand.Recenter -> centre()
                    VoiceCommand.CloseWindows -> { closeOthers(); goHome() }
                    VoiceCommand.HideWindows, VoiceCommand.Library -> goHome()
                    is VoiceCommand.Background -> if (c.choice == "camera") setView(0) else if (c.choice == "dim") setView(1) else return say("That is not in this app")
                    else -> return say("That is not in this app")
                }
                next(300)
            }
            is LocalStep.Window -> {
                if (mode != Mode.PAGE) return if (s.action is WindowAction.Back) goHome() else say("Open a page first, for example: “Open YouTube”")
                when (val w = s.action) {
                    is WindowAction.Scroll -> page.scroll(w.down)
                    WindowAction.Back -> press("back")
                    WindowAction.Enter -> page.key(KeyEvent.KEYCODE_ENTER)
                    WindowAction.Clear -> page.clearText()
                    is WindowAction.OpenUrl -> openPage(w.url)
                    else -> Unit
                }
                next(800)
            }
            is LocalStep.Press -> press(JSONObject().put("op", "press").put("label", s.label)) {
                if (s.orSearch) { openPage(UrlInput.resolve(s.label)); say("Searching for “${s.label}”"); nextPage() } else say("“${s.label}” is not on this page")
            }
            is LocalStep.PressNth -> press(JSONObject().put("op", "nth").put("kind", s.kind).put("n", s.n)) { say("That is not on this page") }
            is LocalStep.TypeText -> {
                if (mode != Mode.PAGE) return say("Open a page first, for example: “Open YouTube”")
                val until = SystemClock.uptimeMillis() + if (fresh) 20_000 else 8_000
                focusField(id, until) { page.type(s.text); say("Typed “${s.text}”"); next(500) }
            }
            is LocalStep.Media -> if (mode == Mode.MOVIE) { movie.play(s.play); next(300) }
                else page.find(JSONObject().put("op", if (s.play) "resume" else "pause")) { r -> if (r?.optBoolean("ok") == true) next(300) else say("There is no video on this page") }
        }
    }

    private fun loaded(id: Int, since: Long, then: () -> Unit) {
        ui.postDelayed({
            val t = SystemClock.uptimeMillis() - since
            if (id == run) if (t > 45_000 || t > 1500 && !page.loading) then() else loaded(id, since, then)
        }, 300)
    }

    /** Asks the page until it has what was named: pages go on building themselves after they have loaded. */
    private fun look(q: JSONObject, id: Int, until: Long, done: (JSONObject?) -> Unit) {
        page.find(q) { r ->
            if (id != run) return@find
            if (r != null && (r.has("x") || r.optBoolean("focused"))) done(r)
            else if (SystemClock.uptimeMillis() > until) done(null)
            else ui.postDelayed({ if (id == run) look(q, id, until, done) }, 500)
        }
    }

    private class Tile(val id: String, val name: String, val url: String)
    private companion object {
        const val TAG = "Clear"
        const val PAGE = "page point"
        /** The phone's camera sees less than the headset shows; everything is magnified alike to fill it. */
        const val ZOOM = 1.35f
        val EDIT = setOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
        val TILES = listOf(
            Tile("web:youtube", "YouTube", "https://m.youtube.com"),
            Tile("web:google", "Google", "https://www.google.com"),
            Tile("web:facebook", "Facebook", "https://m.facebook.com"),
            Tile("web:tiktok", "TikTok", "https://www.tiktok.com"),
            Tile("web:maps", "Maps", "https://www.google.com/maps"),
            Tile("web:wikipedia", "Wikipedia", "https://en.m.wikipedia.org"),
        )
    }
}
