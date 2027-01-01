package com.hyperxr.openxr

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

/**
 * Runs the HyperXR OpenXR runtime self test: a real OpenXR session through the runtime library,
 * shown in the viewer (side by side, lens-corrected) for a few seconds, then the report.
 */
class RuntimeTestActivity : Activity() {
    private lateinit var text: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        text = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            textSize = 16f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(48, 48, 48, 48)
            text = "Starting the HyperMagic runtime… put the phone in the viewer: coloured markers stay fixed in the space around you."
        }
        setContentView(text)
        val seconds = intent.getIntExtra(EXTRA_SECONDS, 15)
        Thread({
            val report = try { OpenXrNative.nativeRuntimeSelfTest(this, seconds) } catch (t: Throwable) { "Failed: ${t.message}" }
            runOnUiThread { text.text = "HyperMagic runtime test\n\n$report\n\nPress back to leave." }
        }, "hx-runtime-test").start()
    }

    companion object { const val EXTRA_SECONDS = "seconds" }
}
