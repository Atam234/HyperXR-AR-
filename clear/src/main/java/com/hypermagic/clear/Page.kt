package com.hypermagic.clear

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Presentation
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONObject

/**
 * The web window: Android's own WebView (kept up to date by Google) on a private display whose
 * picture is our texture. Its size matches what the eye can see on a 720p phone, with everything
 * drawn at twice the size, so text is large and sharp. UI thread only.
 *
 * The display never changes its size: up to Android 11 a Presentation closes itself when that happens,
 * and every page is black from then on. Pages use its upper left part, full screen videos all of it.
 */
class Page(private val a: Activity, private val say: (String) -> Unit, private val theater: (Boolean) -> Unit) {
    private var texture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var display: VirtualDisplay? = null
    private var show: Presentation? = null
    private var web: WebView? = null
    private var root: FrameLayout? = null
    private var movie: View? = null
    private var movieEnd: WebChromeClient.CustomViewCallback? = null
    private var pendingUrl: String? = null
    var w = W; private set
    var h = H; private set
    /** The address of a page that was unloaded to save memory. */
    private var parked = ""
    private var asleep = false
    val url: String get() = web?.url ?: parked
    val loaded: Boolean get() = web != null || screen >= 0

    // ------------------------------------------------------------------ an app of the phone in place of a page
    /** The app shown here, null = a web page. */
    @Volatile var app: Phone.App? = null; private set
    val fullW get() = if (app != null) APP_W else FULL_W
    val fullH get() = if (app != null) APP_H else FULL_H
    private var shell: IShell? = null
    @Volatile private var screen = -1
    private var opened = 0

    fun open(x: Phone.App) {
        val web = web != null; close(); closeApp(); parked = ""; pendingUrl = null
        app = x; w = APP_W; h = APP_H; asleep = false
        // the page's screen lets go of the picture a moment after it is closed
        val n = ++opened; ui.postDelayed({ if (n == opened) start(x, n) }, if (web) 400 else 0)
    }
    private fun start(x: Phone.App, n: Int) {
        val t = texture ?: return
        val name = Phone.component(a, x) ?: return say("Install the ${x.name} app first")
        t.setDefaultBufferSize(APP_W, APP_H); surface?.release(); val s = Surface(t); surface = s
        Phone.with(a) { sh ->
            if (n != opened) return@with
            if (sh == null) return@with say("Shizuku is not running. Start it from the first screen")
            shell = sh
            IO.execute {
                val id = runCatching { sh.open(s, APP_W, APP_H, DPI, name) }.getOrDefault(-1)
                val why = if (id < 0) runCatching { sh.error() }.getOrDefault("Shizuku stopped") else ""
                ui.post {
                    if (n != opened) { if (id >= 0) IO.execute { runCatching { sh.close(id) } } }
                    else if (id < 0) { android.util.Log.w("ClearPage", why); say("${x.name} did not open: ${why.take(80)}") }
                    else { screen = id; android.util.Log.i("Clear", "app ${x.id} on screen $id"); if (asleep) drawApp(false) }
                }
            }
        }
    }
    private fun closeApp() { opened++; val id = screen; screen = -1; if (id >= 0) tell { it.close(id) }; if (app != null) { app = null; w = W; h = H; texture?.setDefaultBufferSize(FULL_W, FULL_H); surface?.release(); surface = texture?.let { Surface(it) } } }
    private fun tell(what: (IShell) -> Unit) { val s = shell ?: return; IO.execute { runCatching { what(s) } } }
    /** Off: the app rests, as with the phone's screen off. */
    private fun drawApp(on: Boolean) { val id = screen; val s = if (on) surface else null; if (id >= 0) tell { it.draw(id, s) } }
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    val loading: Boolean get() = (web?.progress ?: 100) < 100

    fun attach(t: SurfaceTexture) {
        texture = t; t.setDefaultBufferSize(fullW, fullH)
        surface?.release(); surface = Surface(t)
        display?.surface = surface; if (!asleep) drawApp(true)
        app?.let { if (screen < 0) start(it, ++opened) }
        pendingUrl?.let { pendingUrl = null; open(it) }
    }

    /** Another window is in use: videos stop, nothing is drawn any more, and the last picture stays in the texture. */
    fun sleep() {
        if (asleep) return
        asleep = true
        if (app != null) return drawApp(false)
        js("[].forEach.call(document.querySelectorAll('video,audio'),function(v){if(!v.paused){v.hxWas=1;v.pause();}})")
        web?.onPause()
        root?.postDelayed({ if (asleep) display?.surface = null }, 300)
    }
    /** In use again. */
    fun wake() {
        if (!asleep) return
        asleep = false
        app?.let { return if (screen < 0) start(it, ++opened) else drawApp(true) }
        if (web == null) { if (parked.isNotEmpty()) open(parked); return }
        display?.surface = surface; web?.onResume()
        js("[].forEach.call(document.querySelectorAll('video,audio'),function(v){if(v.hxWas){v.hxWas=0;v.play();}})")
    }
    /** Frees the memory of a sleeping page; it loads again when it is used. */
    fun unload() {
        if (app != null) { opened++; val id = screen; screen = -1; if (id >= 0) tell { it.close(id) }; return }
        if (web == null) return; val u = url; display?.surface = null; close(); parked = u
    }
    fun release() { closeApp(); close(); parked = ""; surface?.release(); surface = null }

    @SuppressLint("SetJavaScriptEnabled")
    private fun make(): WebView? {
        web?.let { return it }
        val s = surface ?: return null
        val vd = a.getSystemService(DisplayManager::class.java).createVirtualDisplay("clear-page", FULL_W, FULL_H, DPI, s,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION) ?: return null
        display = vd
        return try {
            val frame = FrameLayout(a).apply { setBackgroundColor(Color.BLACK) }
            val p = object : Presentation(a, vd.display) {
                override fun onCreate(b: Bundle?) { super.onCreate(b); setContentView(frame) }
            }
            p.setOnDismissListener { if (show === p) reopen("The page closed and was opened again") }
            p.show()
            val v = WebView(p.context); frame.addView(v, FrameLayout.LayoutParams(W, H, Gravity.TOP or Gravity.LEFT))
            v.settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true; loadWithOverviewMode = true
                allowFileAccess = false; allowContentAccess = false
            }
            v.webViewClient = object : WebViewClient() {
                /** Web pages only: a page cannot open other apps from here. */
                override fun shouldOverrideUrlLoading(view: WebView, r: WebResourceRequest) = r.url.scheme !in setOf("https", "http")
                override fun onPageStarted(view: WebView, url: String, icon: android.graphics.Bitmap?) { leaveMovie() }
                override fun onReceivedError(view: WebView, r: WebResourceRequest, e: WebResourceError) { if (r.isForMainFrame) say("The page did not open. Check the internet.") }
                override fun onRenderProcessGone(view: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean {
                    reopen("The page used too much memory and was opened again")
                    return true
                }
            }
            v.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(r: PermissionRequest) = r.deny()
                override fun onShowCustomView(view: View, end: CustomViewCallback) {
                    movie = view; movieEnd = end; frame.addView(view, FrameLayout.LayoutParams(FULL_W, FULL_H, Gravity.TOP or Gravity.LEFT))
                    v.visibility = View.INVISIBLE; w = FULL_W; h = FULL_H; theater(true)
                }
                override fun onHideCustomView() = leaveMovie()
            }
            v.requestFocus()
            show = p; root = frame; web = v
            v
        } catch (t: Throwable) {
            android.util.Log.w("ClearPage", t); say("Android's web view is not available"); vd.release(); display = null; null
        }
    }

    private fun leaveMovie() {
        val m = movie ?: return
        movie = null; root?.removeView(m); web?.visibility = View.VISIBLE
        movieEnd?.onCustomViewHidden(); movieEnd = null
        w = W; h = H; theater(false)
    }
    private fun reopen(why: String) { if (asleep) return unload(); val back = url; close(); say(why); if (back.isNotEmpty()) open(back) }

    fun open(u: String) {
        if (app != null) { closeApp(); val n = opened; ui.postDelayed({ if (n == opened) open(u) }, 400); return }
        parked = ""; val v = make(); if (v == null) pendingUrl = u else { leaveMovie(); v.loadUrl(u) }
    }
    /** False when there is nothing to go back to. */
    fun back(): Boolean { if (app != null) { key(KeyEvent.KEYCODE_BACK); return true }; if (movie != null) { leaveMovie(); return true }; val v = web ?: return false; if (!v.canGoBack()) return false; v.goBack(); return true }

    fun tap(u: Float, v: Float) {
        val t = SystemClock.uptimeMillis(); val x = u * w; val y = v * h
        touch(MotionEvent.ACTION_DOWN, x, y, t, t)
        ui.postDelayed({ touch(MotionEvent.ACTION_UP, x, y, t, SystemClock.uptimeMillis()) }, 60)
    }
    private fun touch(action: Int, x: Float, y: Float, down: Long, at: Long) {
        if (app != null) { val id = screen; if (id >= 0) tell { it.touch(id, action, x, y, down, at) }; return }
        val e = MotionEvent.obtain(down, at, action, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN
        show?.window?.decorView?.dispatchTouchEvent(e); e.recycle()
    }

    private var swiping = false
    /**
     * Next or back: the swipe a finger makes, which every page understands, feeds and short videos alike.
     * A page that did not move is scrolled by script, and one that still did not gets an arrow key.
     */
    fun scroll(down: Boolean) {
        if (app != null && !swiping) { swiping = true; swipe(down); ui.postDelayed({ swiping = false }, 600); return }
        val v = web ?: return
        if (swiping) return
        swiping = true
        v.evaluateJavascript(WHERE) { before ->
            swipe(down)
            v.postDelayed({
                ifStill(before) {
                    js("(function(d){var e=document.elementFromPoint(innerWidth/2,innerHeight/2);while(e&&e!==document.body){var o=getComputedStyle(e).overflowY;" +
                        "if((o==='auto'||o==='scroll')&&e.scrollHeight>e.clientHeight){e.scrollBy({top:d,behavior:'smooth'});return;}e=e.parentElement;}scrollBy({top:d,behavior:'smooth'});})((${if (down) 1 else -1})*innerHeight*0.7)")
                    v.postDelayed({ ifStill(before) { field { if (it.isEmpty()) key(if (down) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP) } }; swiping = false }, 500)
                }
                v.postDelayed({ swiping = false }, 600)
            }, 750)
        }
        v.postDelayed({ swiping = false }, 2500)
    }
    private fun swipe(down: Boolean) {
        // an app has its text field at the bottom: the finger stays above it
        val low = if (app != null) 0.72f else 0.84f
        val t = SystemClock.uptimeMillis(); val x = w * 0.5f; val from = h * if (down) low else low - 0.66f + (if (app != null) 0.12f else 0f); val way = h * (if (app != null) 0.54f else 0.66f) * if (down) -1 else 1
        touch(MotionEvent.ACTION_DOWN, x, from, t, t)
        val steps = 14
        // slower towards the end: far enough for the next video, but a feed does not fly away
        for (i in 1..steps) ui.postDelayed({
            val k = i / steps.toFloat(); val y = from + way * (1 - (1 - k) * (1 - k))
            touch(MotionEvent.ACTION_MOVE, x, y, t, SystemClock.uptimeMillis())
            if (i == steps) touch(MotionEvent.ACTION_UP, x, y, t, SystemClock.uptimeMillis())
        }, i * 18L)
    }
    private fun ifStill(before: String?, then: () -> Unit) { web?.evaluateJavascript(WHERE) { if (it == before) then() } }

    /** Fullscreen video: a few seconds on or back. */
    fun skip(on: Boolean) = js("(function(){var l=[].slice.call(document.querySelectorAll('video')),v=l.filter(function(e){return !e.paused})[0]||l[0];if(v)v.currentTime+=${if (on) 10 else -10};})()")

    fun hardwareKey(e: KeyEvent) { if (app != null) { if (e.action == KeyEvent.ACTION_DOWN) { val c = e.unicodeChar; if (c >= 32) type(c.toChar().toString()) else key(e.keyCode) }; return }; web?.dispatchKeyEvent(e) }
    fun type(text: String) { if (app != null) { val id = screen; val t = Phone.plain(text); if (id >= 0) tell { it.text(id, t) } } else js("(function(t){var e=document.activeElement;if(!e)return;if(!document.execCommand('insertText',false,t)&&'value' in e){e.value+=t;e.dispatchEvent(new Event('input',{bubbles:true}));}})(${JSONObject.quote(text)})") }
    /** Types what was said, with a space after what is already there. */
    fun dictate(text: String) { if (app != null) type("$text ") else js("(function(t){${ACTIVE}if(!e)return;var o='value' in e?e.value:e.textContent;if(o&&!/\\s$/.test(o))t=' '+t;if(!document.execCommand('insertText',false,t)&&'value' in e){e.value+=t;e.dispatchEvent(new Event('input',{bubbles:true}));}})(${JSONObject.quote(text)})") }
    /** What kind of field has the focus: "search", "password", "text", or "" for none. */
    fun field(done: (String) -> Unit) {
        if (app != null) return done("text")
        val v = web ?: return done("")
        v.evaluateJavascript("(function(){${ACTIVE}if(!e||!(e.isContentEditable||/^(INPUT|TEXTAREA)$/.test(e.tagName)||/^(textbox|searchbox|combobox)$/.test(e.getAttribute('role'))))return '';if(e.type==='password')return 'password';" +
            "var f=e.closest('form,[role=search]');return e.type==='search'||e.getAttribute('role')==='searchbox'||e.enterKeyHint==='search'||/^(q|query|search|search_query)$/i.test(e.name||'')||(f&&(f.getAttribute('role')==='search'||/\\/(search|results)\\b/.test(f.getAttribute('action')||'')))?'search':'text';})()") { done(it.trim('"').takeIf { s -> s != "null" }.orEmpty()) }
    }
    fun clearText() { if (app != null) { val id = screen; if (id >= 0) tell { s -> s.key(id, KeyEvent.KEYCODE_MOVE_END); repeat(60) { s.key(id, KeyEvent.KEYCODE_DEL) } } } else js("(function(){var e=document.activeElement;if(!e)return;document.execCommand('selectAll');document.execCommand('delete');})()") }
    fun key(code: Int) {
        if (app != null) { val id = screen; if (id >= 0) tell { it.key(id, code) }; return }
        val t = SystemClock.uptimeMillis()
        for (x in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) web?.dispatchKeyEvent(KeyEvent(t, t, x, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
    }

    /** Where something is in the page (find.js). */
    fun find(q: JSONObject, done: (JSONObject?) -> Unit) {
        val v = web ?: return done(null)
        v.evaluateJavascript("(function(){$FIND;return hxFind($q);})()") { r -> done(runCatching { JSONObject(r) }.getOrNull()) }
    }
    /** Where the page is: everything that scrolls under the middle, what is there, and where the video in view is. */
    private val WHERE = "(function(){var r=[location.href,Math.round(scrollY)],e=document.elementFromPoint(innerWidth/2,innerHeight/2),c=e;while(e){r.push(Math.round(e.scrollTop));e=e.parentElement;}" +
        "if(c)r.push(Math.round(c.getBoundingClientRect().top));[].forEach.call(document.querySelectorAll('video'),function(v){var b=v.getBoundingClientRect();if(b.bottom>0&&b.top<innerHeight)r.push(Math.round(b.top),v.currentSrc);});return r.join('|');})()"
    private val FIND by lazy { a.assets.open("find.js").bufferedReader().use { it.readText() } }
    private fun js(s: String) { web?.evaluateJavascript(s, null) }

    fun pause() { if (app != null) return drawApp(false); web?.onPause() }
    fun resume() { if (app != null) return drawApp(true); web?.onResume() }
    fun close() {
        leaveMovie()
        web?.let { root?.removeView(it); it.destroy() }; web = null
        val p = show; show = null; root = null; runCatching { p?.dismiss() }
        display?.release(); display = null
    }

    private val ACTIVE = "var e=document.activeElement;while(e&&e.shadowRoot&&e.shadowRoot.activeElement)e=e.shadowRoot.activeElement;"

    companion object { const val W = 896; const val H = 672; const val DPI = 320; const val FULL_W = 1280; const val FULL_H = 720
        /** An app gets the shape of a phone, as wide as one (360 dp), so it lays itself out as it always does. */
        const val APP_W = 720; const val APP_H = 960
        /** Calls to the shell: in order, and never on the threads that draw. */
        private val IO = java.util.concurrent.Executors.newSingleThreadExecutor() }
}
