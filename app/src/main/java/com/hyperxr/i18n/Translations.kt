package com.hyperxr.i18n

import android.content.Context
import org.json.JSONObject

/** Loads the English texts (assets/i18n/en.json) into [I18n]. HyperMagic is shown in English only. */
object Translations {
    @Synchronized
    fun load(context: Context) {
        if (I18n.version > 0) return
        val table = HashMap<String, String>()
        runCatching {
            val o = JSONObject(context.assets.open("i18n/en.json").bufferedReader().use { it.readText() })
            for (k in o.keys()) table[k] = o.getString(k)
        }.onFailure { com.hyperxr.diagnostics.Diagnostics.log("Translations: failed (${it.message})") }
        I18n.use("en", table)
    }
}
