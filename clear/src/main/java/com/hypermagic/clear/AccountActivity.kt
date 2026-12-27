package com.hypermagic.clear

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Google's own sign-in page, on the phone's screen where typing is easy. The web window in the AR view
 * shares its cookies, so YouTube is signed in there too. The app never reads what is typed.
 */
class AccountActivity : Activity() {
    private var web: WebView? = null
    private lateinit var where: TextView
    private var problem = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val dp = resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()
        where = TextView(this).apply { textSize = 14f; setTextColor(Color.WHITE); setPadding(d(16), 0, d(8), 0); maxLines = 3 }
        val bar = LinearLayout(this).apply {
            setBackgroundColor(Color.rgb(14, 20, 32)); gravity = android.view.Gravity.CENTER_VERTICAL
            addView(where, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(context).apply { text = "Close"; isAllCaps = false; setOnClickListener { finish() } }, LinearLayout.LayoutParams(-2, d(48)))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(14, 20, 32)); addView(bar, LinearLayout.LayoutParams(-1, d(60))) }
        if (Build.VERSION.SDK_INT >= 30) col.setOnApplyWindowInsetsListener { v, i -> i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()).let { v.setPadding(it.left, it.top, it.right, it.bottom) }; i }
        setContentView(col)
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { back() }
        val v = try { WebView(this) } catch (t: Throwable) { where.text = "Android's web view is not available"; return }
        web = v; col.addView(v, LinearLayout.LayoutParams(-1, 0, 1f))
        v.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false }
        v.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, r: WebResourceRequest) = r.url.scheme != "https"
            override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) { problem = ""; tell() }
            override fun onPageFinished(view: WebView, url: String) { CookieManager.getInstance().flush(); tell() }
            override fun onReceivedError(view: WebView, r: WebResourceRequest, e: WebResourceError) { if (r.isForMainFrame) { problem = "The page did not open. Check the internet."; tell() } }
            override fun onReceivedSslError(view: WebView, h: android.webkit.SslErrorHandler, e: android.net.http.SslError) { h.cancel(); problem = "The connection is not safe. Check the internet and the date of this phone."; tell() }
            override fun onRenderProcessGone(view: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean { col.removeView(view); view.destroy(); web = null; finish(); return true }
        }
        tell(); v.loadUrl(SIGN_IN)
    }
    /** Always shows whose page it is, so a password goes only to Google. */
    private fun tell() {
        val host = web?.url?.let { android.net.Uri.parse(it).host }.orEmpty()
        where.text = problem.ifEmpty { if (signedIn()) "✓ Signed in. Press Close, then Start AR" else host.ifEmpty { "Opening Google" } }
    }

    private fun back() { val v = web; if (v != null && v.canGoBack()) v.goBack() else finish() }
    // Android 13 and newer: the callback set in onCreate
    @SuppressLint("GestureBackNavigation") @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()
    override fun onPause() { runCatching { CookieManager.getInstance().flush() }; super.onPause() }
    override fun onDestroy() { web?.let { (it.parent as? android.view.ViewGroup)?.removeView(it); it.destroy() }; web = null; super.onDestroy() }

    companion object {
        private const val SIGN_IN = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Dm%26next%3D%252F"
        /** YouTube sets these only for an account that is signed in; only their names are looked at. */
        fun signed(cookies: String?) = cookies.orEmpty().split(';').any { it.trim().substringBefore('=').let { n -> n == "SAPISID" || n == "LOGIN_INFO" || n == "__Secure-3PAPISID" } }
        fun signedIn() = runCatching { signed(CookieManager.getInstance().getCookie("https://www.youtube.com")) }.getOrDefault(false)
        fun signOut(done: () -> Unit) { runCatching { CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush(); done() } }.onFailure { done() } }
    }
}
