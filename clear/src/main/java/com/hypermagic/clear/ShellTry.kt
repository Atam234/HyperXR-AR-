package com.hypermagic.clear

import android.content.Intent
import android.os.Bundle
import android.os.Looper

/** Test builds: [Shell] without Shizuku, started with app_process from adb on Android 11. Removed from the shipped app. */
object ShellTry {
    const val GIVE = "com.hypermagic.clear.GIVE"
    @JvmStatic fun main(a: Array<String>) {
        @Suppress("DEPRECATION") Looper.prepareMainLooper()
        val at = Class.forName("android.app.ActivityThread")
        val shell = Shell(at.getMethod("getSystemContext").invoke(at.getMethod("systemMain").invoke(null)) as android.content.Context)
        val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val send = am.javaClass.methods.first { it.name == "broadcastIntentWithFeature" }
        val i = Intent(GIVE).setPackage("com.hypermagic.clear").putExtras(Bundle().apply { putBinder("shell", shell) })
        println(send.invoke(am, null, null, i, null, null, 0, null, null, null, -1, null, false, false, 0))
        Looper.loop()
    }
}
