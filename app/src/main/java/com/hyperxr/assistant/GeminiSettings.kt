package com.hyperxr.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.hyperxr.diagnostics.Diagnostics
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The user's Gemini key, model and speech language. The key is stored encrypted with a key of the
 * Android Keystore, is only sent to Google's API and is never written to a log.
 */
class GeminiSettings(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("gemini", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()
    /** "" = the smartest free one. */
    var model: String
        get() = prefs.getString("model", "") ?: ""
        set(v) = prefs.edit().putString("model", v).apply()
    /** Language of the speech recognition ("" = [speechTag] decides). */
    var speechLanguage: String
        get() = prefs.getString("speech", "") ?: ""
        set(v) = prefs.edit().putString("speech", v).apply()
    val hasKey: Boolean get() = prefs.contains("key")
    /** Google refused the saved key: the phone's own commands answer until a key is accepted. */
    var refused: Boolean
        get() = prefs.getBoolean("refused", false)
        set(v) = prefs.edit().putBoolean("refused", v).apply()
    val active: Boolean get() = enabled && hasKey && !refused

    /** The chosen speech language; by default Filipino on phones with a Philippine SIM or region. */
    fun speechTag(): String = speechLanguage.ifEmpty {
        val l = java.util.Locale.getDefault()
        val sim = runCatching { app.getSystemService(android.telephony.TelephonyManager::class.java)?.simCountryIso }.getOrNull().orEmpty()
        if (sim.equals("ph", true) || l.country == "PH" || l.language in setOf("fil", "tl")) "fil-PH" else l.toLanguageTag()
    }

    var key: String
        get() {
            val saved = prefs.getString("key", null) ?: return ""
            return runCatching {
                val raw = Base64.decode(saved, Base64.NO_WRAP)
                val c = Cipher.getInstance(ALGORITHM)
                c.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, raw, 0, IV))
                c.doFinal(raw, IV, raw.size - IV).decodeToString()
            }.onFailure { Diagnostics.log("Gemini key unreadable: ${it.javaClass.simpleName}") }.getOrDefault("")
        }
        set(v) {
            refused = false
            if (v.isBlank()) { prefs.edit().remove("key").apply(); return }
            val c = Cipher.getInstance(ALGORITHM)
            c.init(Cipher.ENCRYPT_MODE, secret())
            prefs.edit().putString("key", Base64.encodeToString(c.iv + c.doFinal(v.trim().toByteArray()), Base64.NO_WRAP)).apply()
        }

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private companion object { const val ALGORITHM = "AES/GCM/NoPadding"; const val ALIAS = "hypermagic-gemini"; const val IV = 12 }
}
