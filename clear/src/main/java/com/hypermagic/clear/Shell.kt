package com.hypermagic.clear

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import kotlin.system.exitProcess

/**
 * Shows apps of the phone on screens of their own. Android lets only its shell do that, so this runs in
 * a process of Shizuku and exists only after the user allowed it there; it ends with this app.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
class Shell() : IShell.Stub() {
    private var context: Context? = null
    /** Shizuku calls this one. */
    constructor(c: Context) : this() { context = c }

    private val screens = HashMap<Int, VirtualDisplay>()
    @Volatile private var problem = ""
    override fun error() = problem

    /** The system checks that the name fits the process, which is the shell's. */
    private class Named(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
        override fun getApplicationContext(): Context = this
        @androidx.annotation.RequiresApi(31)
        override fun getAttributionSource() = android.content.AttributionSource.Builder(android.os.Process.myUid()).setPackageName("com.android.shell").build()
    }

    private val displays: DisplayManager by lazy {
        val at = Class.forName("android.app.ActivityThread")
        val base = runCatching { at.getMethod("getSystemContext").invoke(at.getMethod("currentActivityThread").invoke(null) ?: at.getMethod("systemMain").invoke(null)) as Context }.getOrNull() ?: context!!
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(Named(base))
    }

    /**
     * Android draws its keyboard over the AR view when a text field of an app is touched. It stays away
     * while a keyboard is connected, so one is, that never types. It goes when the last app is closed.
     */
    private var keyboard: java.io.FileOutputStream? = null
    private fun connectKeyboard() {
        if (keyboard != null) return
        try { keyboard = java.io.FileOutputStream("/dev/uhid").apply { write(Keyboard.hello()) }; Thread.sleep(500) }
        catch (t: Throwable) { android.util.Log.w("Clear", "no keyboard: $t") }
    }
    private fun unplug() { if (screens.isEmpty()) { runCatching { keyboard?.close() }; keyboard = null } }

    @Synchronized override fun open(to: Surface, w: Int, h: Int, dpi: Int, component: String): Int {
        problem = ""
        if (!component.matches(Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+"))) { problem = "bad name"; return -1 }
        connectKeyboard()
        val plain = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or TOUCH or END_WITH_SCREEN
        val tries = when { Build.VERSION.SDK_INT >= 34 -> listOf(plain or TRUSTED or OWN_GROUP or UNLOCKED or OWN_FOCUS, plain or TRUSTED, plain); Build.VERSION.SDK_INT >= 33 -> listOf(plain or TRUSTED or OWN_GROUP or UNLOCKED, plain or TRUSTED, plain); else -> listOf(plain) }
        val d = tries.firstNotNullOfOrNull { f -> runCatching { displays.createVirtualDisplay("clear-app", w, h, dpi, to, f) }.onFailure { problem = "$it" }.getOrNull() } ?: return -1
        val id = d.display.displayId; screens[id] = d
        // one copy of the app: one that is open on the phone comes over here
        val out = run("am", "start", "--display", "$id", "--activity-clear-task", "--windowingMode", "1", "-n", component)
        if ("Error" in out || "Exception" in out) { problem = out.trim().takeLast(300); close(id); return -1 }
        return id
    }

    override fun draw(screen: Int, to: Surface?) { screens[screen]?.surface = to }
    @Synchronized override fun close(screen: Int) { screens.remove(screen)?.release(); unplug() }
    override fun destroy() { screens.values.forEach { it.release() }; exitProcess(0) }

    override fun touch(screen: Int, action: Int, x: Float, y: Float, down: Long, at: Long) {
        val e = MotionEvent.obtain(down, at, action, x, y, 0); e.source = InputDevice.SOURCE_TOUCHSCREEN
        send(e, screen); e.recycle()
    }
    override fun key(screen: Int, code: Int) {
        val t = SystemClock.uptimeMillis()
        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) send(KeyEvent(t, t, a, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), screen)
    }
    override fun text(screen: Int, text: String) {
        val keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        for (c in text) keys.getEvents(charArrayOf(c))?.forEach { send(it, screen) }
    }

    private val input: Pair<Any, java.lang.reflect.Method> by lazy {
        val m = Class.forName(if (Build.VERSION.SDK_INT >= 34) "android.hardware.input.InputManagerGlobal" else "android.hardware.input.InputManager").getMethod("getInstance").invoke(null)!!
        m to m.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }
    private val onScreen by lazy { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }
    private fun send(e: InputEvent, screen: Int) { runCatching { onScreen.invoke(e, screen); input.second.invoke(input.first, e, 0) }.onFailure { problem = "$it" } }

    private fun run(vararg c: String): String = try {
        ProcessBuilder(*c).redirectErrorStream(true).start().let { p -> p.inputStream.bufferedReader().readText().also { p.waitFor() } }
    } catch (t: Throwable) { "Error: $t" }

    // hidden in DisplayManager
    private companion object { const val TOUCH = 1 shl 6; const val END_WITH_SCREEN = 1 shl 8; const val TRUSTED = 1 shl 10; const val OWN_GROUP = 1 shl 11; const val UNLOCKED = 1 shl 12; const val OWN_FOCUS = 1 shl 14 }
}

/** What tells the system that a keyboard is there (linux/uhid.h). */
object Keyboard {
    private val KEYS = intArrayOf(
        0x05, 0x01, 0x09, 0x06, 0xA1, 0x01,                                      // a keyboard
        0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,   // shift, ctrl...
        0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
        0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,   // letters, digits...
        0xC0)
    fun hello(): ByteArray {
        val b = java.nio.ByteBuffer.allocate(4 + 128 + 64 + 64 + 2 + 2 + 16 + 4096).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.putInt(11).put("HyperMagic Clear".toByteArray()); b.position(4 + 128 + 64 + 64)
        b.putShort(KEYS.size.toShort()).putShort(3).putInt(0x1209).putInt(0x0001).putInt(1).putInt(0)
        KEYS.forEach { b.put(it.toByte()) }
        return b.array()
    }
}
