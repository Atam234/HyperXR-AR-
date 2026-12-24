package com.hypermagic.clear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

/** What a button of a headset or remote means here. */
enum class Tap { PRESS, NEXT, BACK }

/**
 * The button of Bluetooth earphones. Android hands it to the app that played sound last, so while the
 * AR view is open this one plays silence; that also keeps the earphones awake, so the first press counts.
 */
class Headset(private val context: Context, private val ui: Handler, private val on: (Tap) -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    /** For the report: the last thing the headset sent, and how often. */
    var heard = "nothing"; private set
    var count = 0; private set
    private var session: MediaSession? = null
    private var silence: AudioTrack? = null
    private val once = Once()

    val connected: Boolean get() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == 26 /* TYPE_BLE_HEADSET */ }

    fun start() {
        if (session != null) return
        watchVolume()
        // the app that holds the sound is the one the buttons go to
        @Suppress("DEPRECATION") runCatching { audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) }
        try {
            session = MediaSession(context, "HyperMagic Clear").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onMediaButtonEvent(i: Intent): Boolean {
                        @Suppress("DEPRECATION") val e = i.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                        return key(e)
                    }
                }, ui)
                val can = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
                setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "HyperMagic Clear").build())
                setPlaybackState(PlaybackState.Builder().setActions(can).setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
                isActive = true
            }
            val rate = 8000
            silence = AudioTrack(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                rate * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE).apply { write(ShortArray(rate) { (it and 1).toShort() }, 0, rate); setLoopPoints(0, rate, -1); play() }
        } catch (t: Throwable) { Log.w("ClearHeadset", t) }
    }

    private val focus = AudioManager.OnAudioFocusChangeListener { }

    // Many earphones send no key at all, but change the volume. Louder is a press, and the volume goes back.
    private var volume = 0
    private var lowered = false
    private val volumeChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return
            val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (now > volume) { set(volume); sent("volume up", Tap.PRESS) } else volume = now
        }
    }
    private fun set(v: Int) { runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } }
    private fun watchVolume() {
        val most = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        // at the very top louder would change nothing
        if (volume == most) { volume = most - 1; lowered = true; set(volume) }
        val f = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(volumeChanged, f, null, ui, Context.RECEIVER_EXPORTED) else context.registerReceiver(volumeChanged, f, null, ui)
    }
    /** The Louder button, since the volume key presses here. */
    fun louder() { volume = (volume + 1).coerceAtMost(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) - 1); set(volume) }

    /** Anything a headset or remote sends that means [t]. */
    fun sent(what: String, t: Tap) {
        heard = what; count++
        if (once.ok(SystemClock.uptimeMillis())) { Log.i("Clear", "headset $what"); on(t) }
    }

    fun stop() {
        if (session != null) {
            runCatching { context.unregisterReceiver(volumeChanged) }
            if (lowered) { lowered = false; if (volume == audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) - 1) set(volume + 1) }
            @Suppress("DEPRECATION") audio.abandonAudioFocus(focus)
        }
        runCatching { silence?.release() }; silence = null
        runCatching { session?.isActive = false; session?.release() }; session = null
    }

    /** A key of earphones or of a remote; false when it means nothing here. */
    fun key(e: KeyEvent): Boolean {
        val t = of(e.keyCode) ?: return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) sent(KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_"), t)
        return true
    }

    /** Any button of a Bluetooth remote that is not a full keyboard in use ([typing]); each kind sends other codes. */
    fun remote(e: KeyEvent, typing: Boolean): Boolean {
        val d = e.device ?: return false
        val outside = if (Build.VERSION.SDK_INT >= 29) d.isExternal else !d.isVirtual
        if (!outside || !presses(e.keyCode, d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC, typing)) return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) sent(KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_"), Tap.PRESS)
        return true
    }
    /** The trigger of a remote that counts as a joystick. */
    fun motion(e: MotionEvent) {
        if (e.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK) return
        val down = listOf(MotionEvent.AXIS_GAS, MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER).any { e.getAxisValue(it) > 0.5f }
        if (down && !trigger) sent("trigger", Tap.PRESS)
        trigger = down
    }
    private var trigger = false

    /** Some earphones send two codes for one press. */
    class Once { private var last = -1000L; fun ok(now: Long): Boolean { val far = now - last > 250; if (far) last = now; return far } }

    companion object {
        fun presses(code: Int, keyboard: Boolean, typing: Boolean): Boolean = when (code) {
            KeyEvent.KEYCODE_UNKNOWN, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> false
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_NUMPAD_ENTER -> !typing
            else -> !keyboard || KeyEvent.isGamepadButton(code) || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_CAMERA
        }
        fun of(code: Int): Tap? = when (code) {
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> Tap.PRESS
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> Tap.NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> Tap.BACK
            else -> null
        }
    }
}
