package com.hypermagic.clear

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import java.text.Normalizer

/** Apps that are installed on the phone, with the accounts the user has in them, shown in a window through [Shell]. */
object Phone {
    /** [packages]: the names it has in different countries. */
    class App(val id: String, val name: String, vararg val packages: String)
    val APPS = listOf(
        App("gemini", "Gemini", "com.google.android.apps.bard"),
        App("claude", "Claude", "com.anthropic.claude"),
        App("chatgpt", "ChatGPT", "com.openai.chatgpt"),
        App("tiktok", "TikTok", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically"),
    )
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
