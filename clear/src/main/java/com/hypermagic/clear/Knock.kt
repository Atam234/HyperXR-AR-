package com.hypermagic.clear

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Finds a finger tap on the headset in the acceleration of the phone: a short, sharp jolt with quiet
 * before and after it. Turning the head is slow, walking and handling the headset go on for longer.
 */
class KnockFinder {
    private var gx = 0f; private var gy = 0f; private var gz = 0f
    private var px = 0f; private var py = 0f; private var pz = 0f
    private var last = 0L; private var quietMs = 0f; private var loudMs = 0f
    private var since = -1f; private var after = 0f; private var afterN = 0; private var again = false
    /** The strongest jolt so far (m/s²), for the report. */
    @Volatile var peak = 0f; private set

    /** One reading (m/s²) at [ns]; true when a tap has just ended. */
    fun update(x: Float, y: Float, z: Float, ns: Long): Boolean {
        val dt = (ns - last) / 1e6f; last = ns
        if (dt <= 0f || dt > 200f) { gx = x; gy = y; gz = z; px = x; py = y; pz = z; quietMs = 0f; since = -1f; return false }
        val dev = len(x - gx, y - gy, z - gz); val step = len(x - px, y - py, z - pz)
        px = x; py = y; pz = z
        // the slow part is gravity; a jolt does not move it
        val k = if (since in 0f..90f || since < 0f && dev > CALM && loudMs < 30f) 0f else dt / (80f + dt)
        gx += (x - gx) * k; gy += (y - gy) * k; gz += (z - gz) * k
        if (since < 0f) {
            if (dev > JOLT && step > JOLT * 0.7f && quietMs >= 150f) { since = 0f; after = 0f; afterN = 0; again = false; peak = max(peak, dev) }
            // a jolt may start with a small reading: only what lasts ends the quiet
            if (dev < CALM) { quietMs += dt; loudMs = 0f } else { loudMs += dt; if (loudMs > 30f || dev > JOLT && quietMs < 150f) quietMs = 0f }
            return false
        }
        since += dt; peak = max(peak, dev)
        if (since > 90f) { after += dev; afterN++; if (dev > JOLT) again = true }
        if (since < 170f) return false
        since = -1f; quietMs = 0f; loudMs = 0f
        return after / max(afterN, 1) < CALM && !again
    }
    private fun len(x: Float, y: Float, z: Float) = sqrt(x * x + y * y + z * z)
    private companion object { const val JOLT = 1.3f; const val CALM = 0.7f }
}

/** Reads on a thread of its own: on a slow phone the readings would keep every key and touch waiting. */
class Knock(context: Context, private val ui: Handler, private val on: () -> Unit) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private var thread: HandlerThread? = null
    val finder = KnockFinder()
    /** Readings so far, for the report. */
    @Volatile var readings = 0; private set
    fun start() {
        if (thread != null) return
        val s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        thread = HandlerThread("knock").also { it.start(); sm.registerListener(this, s, 5000, 0, Handler(it.looper)) }
    }
    fun stop() { sm.unregisterListener(this); thread?.quit(); thread = null }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    override fun onSensorChanged(e: SensorEvent) { if (e.timestamp > hold) read(e.values[0], e.values[1], e.values[2], e.timestamp) }
    private fun read(x: Float, y: Float, z: Float, ns: Long) { readings++; if (finder.update(x, y, z, ns)) ui.post(on) }

    @Volatile private var hold = 0L
    /** For tests: one tap as a headset gives it, where no one can tap. */
    fun pretend() {
        val from = SystemClock.elapsedRealtimeNanos(); hold = Long.MAX_VALUE
        thread?.let { Handler(it.looper).post {
            for (i in 0 until 60) { val t = i * 10f - 253f; val a = if (t < 0) 0f else 10f * exp(-t / 14f) * cos(t * 0.22f); read(9.78f + a * 0.5f, 0f, a * 0.85f, from + i * 10_000_000L) }
            hold = 0L
        } }
    }
}
