package com.hypermagic.clear

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.telephony.TelephonyManager
import java.util.Locale

/** Listens once with the phone's own speech recognition, only after Voice is pressed. UI thread. */
class Voice(private val a: Activity) {
    private var r: SpeechRecognizer? = null
    val listening get() = r != null

    /** [partly]: the words so far, while still speaking. [done]: what was heard, or null and why not. */
    fun listen(partly: (String) -> Unit, done: (String?, String) -> Unit) {
        if (r != null) return
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return done(null, "Allow the microphone on the phone, then press again")
        }
        if (!SpeechRecognizer.isRecognitionAvailable(a)) return done(null, "This phone has no speech recognition")
        val s = SpeechRecognizer.createSpeechRecognizer(a); r = s
        fun end(text: String?, why: String) { if (r === s) { r = null; s.destroy(); done(text, why) } }
        s.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) { val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull(); end(t, "I did not hear anything") }
            override fun onError(e: Int) = end(null, if (e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) "Voice needs the internet" else "I did not hear anything")
            override fun onReadyForSpeech(b: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(b: Bundle?) { if (r === s) b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(partly) }
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        s.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language()))
    }
    fun cancel() { r?.destroy(); r = null }

    /** Filipino on phones with a Philippine SIM or region (it understands English words too), else the phone's language. */
    private fun language(): String {
        val l = Locale.getDefault()
        val sim = runCatching { a.getSystemService(TelephonyManager::class.java)?.simCountryIso }.getOrNull().orEmpty()
        return if (sim.equals("ph", true) || l.country == "PH" || l.language in setOf("fil", "tl")) "fil-PH" else l.toLanguageTag()
    }
}
