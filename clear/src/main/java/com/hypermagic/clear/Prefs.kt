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
    var lookToClick: Boolean get() = p.getBoolean("look", true); set(v) = p.edit().putBoolean("look", v).apply()
    var asked: Boolean get() = p.getBoolean("asked", false); set(v) = p.edit().putBoolean("asked", v).apply()
    /** 0 camera, 1 dimmed, 2 dark. */
    var view: Int get() = p.getInt("view", 0); set(v) = p.edit().putInt("view", v).apply()
    /** Videos the user picked: "uri\ttitle", newest first. */
    var videos: List<Pair<String, String>>
        get() = p.getString("videos", "")!!.lines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
        set(v) = p.edit().putString("videos", v.take(12).joinToString("\n") { it.first + "\t" + it.second.replace(Regex("[\\t\\n]"), " ") }).apply()
}
