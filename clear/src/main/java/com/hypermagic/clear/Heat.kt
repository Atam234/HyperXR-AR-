package com.hypermagic.clear

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

/** How warm the phone is, so the app can do less before the phone slows down or hurts its battery. */
class Heat(private val context: Context) {
    /** 0: fine, 1: warm, 2: hot, 3: too hot to go on. */
    @Volatile var level = 0; private set
    /** Of the battery, in degrees; 0 = not known. For the report: the first and the highest. */
    var now = 0f; private set
    var first = 0f; private set
    var most = 0f; private set
    var charging = false; private set
    /** Test builds: a temperature instead of the battery's. */
    var pretend = 0f

    /** Reads the temperature; true when the level changed. */
    fun look(): Boolean {
        val b = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        now = if (pretend > 0f) pretend else (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        charging = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        if (first == 0f) first = now; if (now > most) most = now
        val status = if (Build.VERSION.SDK_INT >= 29) context.getSystemService(PowerManager::class.java).currentThermalStatus else 0
        val l = level(now, status, level); val change = l != level; level = l
        return change
    }

    companion object {
        private val FROM = floatArrayOf(39f, 42f, 46f)
        /** [c]: degrees of the battery, [status]: what Android itself says (0 to 6), [before]: the level so far, which is only left when it is clearly cooler. */
        fun level(c: Float, status: Int, before: Int): Int {
            val own = FROM.indices.count { c >= FROM[it] - if (before > it) 1.5f else 0f }
            return maxOf(own, (status - 1).coerceIn(0, 3))
        }
    }
}
