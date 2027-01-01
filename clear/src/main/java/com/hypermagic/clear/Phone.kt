package com.hypermagic.clear

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import java.text.Normalizer

/** Apps that are installed on the phone, with the accounts the user has in them, shown in a window through [Shell]. */
object Phone {
    /** [id]: its package; [others]: the names it has in different countries. */
    class App(val id: String, val name: String, vararg others: String) { val packages = listOf(id) + others }
    val TIKTOK = App("com.ss.android.ugc.trill", "TikTok", "com.zhiliaoapp.musically")
    /** On Home until the user chooses. */
    val FIRST = listOf(App("com.google.android.apps.bard", "Gemini"), App("com.anthropic.claude", "Claude"), App("com.openai.chatgpt", "ChatGPT"))
    /** As many as fit on Home. */
    const val MOST = 5

    /** Every app that can be started, by name; empty until [load] is done. */
    @Volatile var all: List<App> = emptyList(); private set
    fun load(c: Context, done: () -> Unit) {
        val x = c.applicationContext; val ui = android.os.Handler(android.os.Looper.getMainLooper())
        READ.execute {
            val pm = x.packageManager
            val l = runCatching { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0) }.getOrDefault(emptyList())
            all = l.map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinctBy { it.first }
                .filter { it.first != x.packageName && it.first != SHIZUKU }.sortedBy { it.second.lowercase() }.map { App(it.first, it.second) }
            ui.post(done)
        }
    }
    private val READ = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val icons = android.util.LruCache<String, Bitmap>(60)
    fun icon(id: String): Bitmap? = icons.get(id)
    /** Reads the pictures of these apps, then calls [done] if any is new. */
    fun icons(c: Context, ids: List<String>, done: () -> Unit) {
        val want = ids.filter { icons.get(it) == null }; if (want.isEmpty()) return
        val pm = c.applicationContext.packageManager; val ui = android.os.Handler(android.os.Looper.getMainLooper())
        READ.execute {
            for (id in want) runCatching {
                val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                pm.getApplicationIcon(id).apply { setBounds(0, 0, 96, 96); draw(android.graphics.Canvas(b)) }
                icons.put(id, b)
            }
            ui.post(done)
        }
    }

    fun find(id: String): App? = all.firstOrNull { it.id == id } ?: FIRST.firstOrNull { it.id == id } ?: TIKTOK.takeIf { it.id == id }
    /** The apps on Home; those that were removed from the phone are left out. */
    fun home(chosen: List<String>?): List<App> = if (chosen == null) FIRST else chosen.mapNotNull { find(it) }.take(MOST)
    const val SHIZUKU = "moe.shizuku.privileged.api"

    /** What the user has to do next. */
    enum class Step { INSTALL, START, ALLOW, READY }

    fun step(c: Context): Step {
        if (given != null) return Step.READY
        val on = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)
        return when {
            on && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false) -> Step.READY
            on -> Step.ALLOW
            runCatching { c.packageManager.getPackageInfo(SHIZUKU, 0) }.isSuccess -> Step.START
            else -> Step.INSTALL
        }
    }

    /** The activity that starts the app, null = not installed. */
    fun component(c: Context, a: App): String? = if (BuildConfig.TEST && '/' in a.packages[0]) a.packages[0] else a.packages.firstNotNullOfOrNull { c.packageManager.getLaunchIntentForPackage(it)?.component?.flattenToString() }

    fun allow(done: () -> Unit) {
        val l = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(code: Int, result: Int) { Shizuku.removeRequestPermissionResultListener(this); done() }
        }
        Shizuku.addRequestPermissionResultListener(l)
        runCatching { Shizuku.requestPermission(41) }.onFailure { Shizuku.removeRequestPermissionResultListener(l); done() }
    }

    /** Test builds: a shell that was started without Shizuku. */
    @Volatile var given: IShell? = null
    @Volatile private var shell: IShell? = null
    private var asked = false
    private val waiting = ArrayList<(IShell?) -> Unit>()
    private val link = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) { shell = b?.takeIf { it.pingBinder() }?.let { IShell.Stub.asInterface(it) }; tell() }
        override fun onServiceDisconnected(n: ComponentName?) { shell = null }
    }
    private fun tell() { asked = false; val l = waiting.toList(); waiting.clear(); l.forEach { it(shell) } }

    /** UI thread. Calls [then] with the shell, null when Shizuku does not run or does not allow it. */
    fun with(c: Context, then: (IShell?) -> Unit) {
        (given ?: shell)?.let { if (it.asBinder().pingBinder()) return then(it) }
        if (step(c) != Step.READY) return then(null)
        waiting += then
        if (asked) return
        asked = true
        // another version after every update: Shizuku would go on running the old code
        val v = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime / 1000 % Int.MAX_VALUE }.getOrDefault(1).toInt().coerceAtLeast(1)
        try { Shizuku.bindUserService(Shizuku.UserServiceArgs(ComponentName(c.packageName, Shell::class.java.name)).daemon(false).processNameSuffix("apps").version(v), link) }
        catch (t: Throwable) { Log.w("Clear", t); shell = null; tell() }
    }

    /** What a keyboard can type: accents and curly marks become plain ones. */
    fun plain(t: String) = Normalizer.normalize(t.replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"').replace("…", "...").replace('–', '-').replace('—', '-'), Normalizer.Form.NFD).filter { it.code in 32..126 }
}
