package com.hypermagic.clear

import android.content.Context
import com.hyperxr.viewers.ViewerCatalog

class Prefs(c: Context) {
    private val p = c.applicationContext.getSharedPreferences("clear", Context.MODE_PRIVATE)
    var viewer: String get() = p.getString("viewer", ViewerCatalog.DEFAULT_ID)!!; set(v) = p.edit().putString("viewer", v).apply()
    /** Distance between the two pictures (mm). */
    var eyes: Float get() = p.getFloat("eyes", 63f); set(v) = p.edit().putFloat("eyes", v).apply()
    /** Size of the windows, 1 = normal. */
    var size: Float get() = p.getFloat("size", 1f); set(v) = p.edit().putFloat("size", v.coerceIn(0.7f, 1.4f)).apply()
    /** The hand in front of the camera points, presses, scrolls and carries; off = it is never looked for. */
    var hands: Boolean get() = p.getBoolean("hands", true); set(v) = p.edit().putBoolean("hands", v).apply()
    /** What is around you while the camera is off, see [Sky.ALL]. */
    var sky: String get() = p.getString("sky", "galaxy")!!; set(v) = p.edit().putString("sky", v).apply()
    /** What the taps on the earphones do, see [TapReader.learn]. */
    var taps: String get() = p.getString("taps", "")!!; set(v) = p.edit().putString("taps", v).apply()
    /** The apps on Home, see [Phone.home]; null = not chosen yet. */
    var apps: List<String>? get() = p.getString("apps", null)?.split(' ')?.filter { it.isNotEmpty() }; set(v) = p.edit().putString("apps", v?.joinToString(" ")).apply()
    var report: String get() = p.getString("report", "")!!; set(v) = p.edit().putString("report", v).apply()
    var asked: Boolean get() = p.getBoolean("asked", false); set(v) = p.edit().putBoolean("asked", v).apply()
    /** Videos the user picked: "uri\ttitle", newest first. */
    var videos: List<Pair<String, String>>
        get() = p.getString("videos", "")!!.lines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
        set(v) = p.edit().putString("videos", v.take(12).joinToString("\n") { it.first + "\t" + it.second.replace(Regex("[\\t\\n]"), " ") }).apply()
}
