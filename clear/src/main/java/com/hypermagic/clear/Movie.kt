package com.hypermagic.clear

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface

/** A video from the phone, decoded by the phone's video chip straight into the texture at the video's own size. UI thread. */
class Movie(private val c: Context, private val changed: () -> Unit, private val say: (String) -> Unit) {
    private var surface: Surface? = null
    private var p: MediaPlayer? = null
    private var ready = false
    private var uri: Uri? = null
    var aspect = 16f / 9f; private set
    val playing get() = ready && p?.isPlaying == true

    fun attach(t: SurfaceTexture) { surface?.release(); surface = Surface(t); p?.setSurface(surface); if (p == null) uri?.let { open(it) } }

    fun open(u: Uri) {
        close(); uri = u
        val s = surface ?: return
        val m = MediaPlayer(); p = m
        try {
            m.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            m.setSurface(s); m.setDataSource(c, u)
            m.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) { aspect = w.toFloat() / h; changed() } }
            m.setOnPreparedListener { ready = true; it.start(); changed() }
            m.setOnCompletionListener { changed() }
            m.setOnErrorListener { _, _, _ -> close(); say("This phone cannot play that video"); changed(); true }
            m.prepareAsync()
        } catch (t: Exception) { close(); say("The video is not there any more") }
    }
    fun toggle() { val m = p ?: return; if (!ready) return; if (m.isPlaying) m.pause() else m.start(); changed() }
    fun play(on: Boolean) { if (playing != on) toggle() }
    fun skip(ms: Int) { val m = p ?: return; if (ready) m.seekTo((m.currentPosition + ms).coerceIn(0, maxOf(0, m.duration)).toLong(), MediaPlayer.SEEK_CLOSEST_SYNC) }
    fun close() { ready = false; p?.release(); p = null; uri = null }
}
