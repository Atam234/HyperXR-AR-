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
    val url: String get() = web?.url.orEmpty()
    val loading: Boolean get() = (web?.progress ?: 100) < 100

    fun attach(t: SurfaceTexture) {
        texture = t; t.setDefaultBufferSize(w, h)
        surface?.release(); surface = Surface(t)
        display?.surface = surface
        pendingUrl?.let { pendingUrl = null; open(it) }
    }
    fun detach() { display?.surface = null }

    @SuppressLint("SetJavaScriptEnabled")
    private fun make(): WebView? {
        web?.let { return it }
        val s = surface ?: return null
        val vd = a.getSystemService(DisplayManager::class.java).createVirtualDisplay("clear-page", w, h, DPI, s,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION) ?: return null
        display = vd
        return try {
            val frame = FrameLayout(a).apply { setBackgroundColor(Color.BLACK) }
            val p = object : Presentation(a, vd.display) {
                override fun onCreate(b: Bundle?) { super.onCreate(b); setContentView(frame) }
            }
            p.show()
            val v = WebView(p.context); frame.addView(v)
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
                    val back = url; close(); say("The page used too much memory and was opened again")
                    if (back.isNotEmpty()) open(back)
                    return true
                }
            }
            v.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(r: PermissionRequest) = r.deny()
                override fun onShowCustomView(view: View, end: CustomViewCallback) {
                    movie = view; movieEnd = end; frame.addView(view); v.visibility = View.INVISIBLE; resize(1280, 720); theater(true)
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
        resize(W, H); theater(false)
    }
    private fun resize(nw: Int, nh: Int) {
        if (nw == w && nh == h) return
        w = nw; h = nh; texture?.setDefaultBufferSize(w, h); display?.resize(w, h, DPI)
    }

    fun open(u: String) { val v = make(); if (v == null) pendingUrl = u else { leaveMovie(); v.loadUrl(u) } }
    /** False when there is nothing to go back to. */
    fun back(): Boolean { if (movie != null) { leaveMovie(); return true }; val v = web ?: return false; if (!v.canGoBack()) return false; v.goBack(); return true }

    fun tap(u: Float, v: Float) {
        val t = SystemClock.uptimeMillis(); val x = u * w; val y = v * h
        touch(MotionEvent.ACTION_DOWN, x, y, t, t)
        root?.postDelayed({ touch(MotionEvent.ACTION_UP, x, y, t, SystemClock.uptimeMillis()) }, 60)
    }
    private fun touch(action: Int, x: Float, y: Float, down: Long, at: Long) {
        val e = MotionEvent.obtain(down, at, action, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN
        show?.window?.decorView?.dispatchTouchEvent(e); e.recycle()
    }

    fun scroll(down: Boolean) = js("(function(d){var e=document.elementFromPoint(innerWidth/2,innerHeight/2);while(e&&e!==document.body){var o=getComputedStyle(e).overflowY;" +
        "if((o==='auto'||o==='scroll')&&e.scrollHeight>e.clientHeight){e.scrollBy({top:d,behavior:'smooth'});return;}e=e.parentElement;}scrollBy({top:d,behavior:'smooth'});})((${if (down) 1 else -1})*innerHeight*0.7)")

    fun hardwareKey(e: KeyEvent) { web?.dispatchKeyEvent(e) }
    fun type(text: String) = js("(function(t){var e=document.activeElement;if(!e)return;if(!document.execCommand('insertText',false,t)&&'value' in e){e.value+=t;e.dispatchEvent(new Event('input',{bubbles:true}));}})(${JSONObject.quote(text)})")
    /** Types what was said, with a space after what is already there. */
    fun dictate(text: String) = js("(function(t){${ACTIVE}if(!e)return;var o='value' in e?e.value:e.textContent;if(o&&!/\\s$/.test(o))t=' '+t;if(!document.execCommand('insertText',false,t)&&'value' in e){e.value+=t;e.dispatchEvent(new Event('input',{bubbles:true}));}})(${JSONObject.quote(text)})")
    /** What kind of field has the focus: "search", "password", "text", or "" for none. */
    fun field(done: (String) -> Unit) {
        val v = web ?: return done("")
        v.evaluateJavascript("(function(){${ACTIVE}if(!e||!(e.isContentEditable||/^(INPUT|TEXTAREA)$/.test(e.tagName)||/^(textbox|searchbox|combobox)$/.test(e.getAttribute('role'))))return '';if(e.type==='password')return 'password';" +
            "var f=e.closest('form,[role=search]');return e.type==='search'||e.getAttribute('role')==='searchbox'||e.enterKeyHint==='search'||/^(q|query|search|search_query)$/i.test(e.name||'')||(f&&(f.getAttribute('role')==='search'||/\\/(search|results)\\b/.test(f.getAttribute('action')||'')))?'search':'text';})()") { done(it.trim('"').takeIf { s -> s != "null" }.orEmpty()) }
    }
    fun clearText() = js("(function(){var e=document.activeElement;if(!e)return;document.execCommand('selectAll');document.execCommand('delete');})()")
    fun key(code: Int) {
        val t = SystemClock.uptimeMillis()
        for (x in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) web?.dispatchKeyEvent(KeyEvent(t, t, x, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
    }

    /** Where something is in the page (find.js). */
    fun find(q: JSONObject, done: (JSONObject?) -> Unit) {
        val v = web ?: return done(null)
        v.evaluateJavascript("(function(){$FIND;return hxFind($q);})()") { r -> done(runCatching { JSONObject(r) }.getOrNull()) }
    }
    /** Whether something at (u, v) reacts to a tap, so that merely reading does not press anything. */
    fun reacts(u: Float, v: Float, done: (Boolean) -> Unit) {
        val x = web ?: return done(false)
        x.evaluateJavascript("(function(){var e=document.elementFromPoint($u*innerWidth,$v*innerHeight);while(e&&e.shadowRoot){var i=e.shadowRoot.elementFromPoint($u*innerWidth,$v*innerHeight);if(!i||i===e)break;e=i;}" +
            "if(!e||e.tagName==='VIDEO')return false;return !!e.closest('a[href],button,input,textarea,select,summary,label,[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[role=checkbox],[role=switch],[onclick],[contenteditable=true]')||getComputedStyle(e).cursor==='pointer';})()") { done(it == "true") }
    }
    private val FIND by lazy { a.assets.open("find.js").bufferedReader().use { it.readText() } }
    private fun js(s: String) { web?.evaluateJavascript(s, null) }

    fun pause() { web?.onPause() }
    fun resume() { web?.onResume() }
    fun close() {
        leaveMovie()
        web?.let { root?.removeView(it); it.destroy() }; web = null
        runCatching { show?.dismiss() }; show = null; root = null
        display?.release(); display = null
    }

    private val ACTIVE = "var e=document.activeElement;while(e&&e.shadowRoot&&e.shadowRoot.activeElement)e=e.shadowRoot.activeElement;"

    companion object { const val W = 896; const val H = 672; const val DPI = 320 }
}
