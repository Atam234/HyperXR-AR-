package com.hypermagic.clear

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent

/** What a button of a headset or remote means here. */
enum class Tap { PRESS, NEXT, BACK }

/**
 * The button of Bluetooth earphones. Android hands it to the app that played sound last, so while the
 * AR view is open this one plays silence; that also keeps the earphones awake, so the first press counts.
 */
class Headset(private val context: Context, private val ui: Handler, private val on: (Tap) -> Unit) {
    private var session: MediaSession? = null
    private var silence: AudioTrack? = null
    private val once = Once()

    val connected: Boolean get() = context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == 26 /* TYPE_BLE_HEADSET */ }

    fun start() {
        if (session != null) return
        try {
            session = MediaSession(context, "HyperMagic Clear").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onMediaButtonEvent(i: Intent): Boolean {
                        @Suppress("DEPRECATION") val e = i.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                        return key(e)
                    }
                }, ui)
                val can = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
                setPlaybackState(PlaybackState.Builder().setActions(can).setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
                isActive = true
            }
            val rate = 8000
            silence = AudioTrack(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                rate * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE).apply { write(ShortArray(rate), 0, rate); setLoopPoints(0, rate, -1); play() }
        } catch (t: Throwable) { Log.w("ClearHeadset", t) }
    }

    fun stop() {
        runCatching { silence?.release() }; silence = null
        runCatching { session?.isActive = false; session?.release() }; session = null
    }

    /** A key of earphones or of a remote; false when it means nothing here. */
    fun key(e: KeyEvent): Boolean {
        val t = of(e.keyCode) ?: return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && once.ok(SystemClock.uptimeMillis())) { Log.i("Clear", "headset ${KeyEvent.keyCodeToString(e.keyCode)}"); on(t) }
        return true
    }

    /** Some earphones send two codes for one press. */
    class Once { private var last = -1000L; fun ok(now: Long): Boolean { val far = now - last > 250; if (far) last = now; return far } }

    companion object {
        fun of(code: Int): Tap? = when (code) {
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> Tap.PRESS
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> Tap.NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> Tap.BACK
            else -> null
        }
    }
}
