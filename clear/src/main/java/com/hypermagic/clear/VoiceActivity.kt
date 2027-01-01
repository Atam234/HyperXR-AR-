package com.hypermagic.clear

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock

/** Holding a tap on many earphones asks the phone for its voice helper. Chosen for that, this passes it on and closes at once. */
class VoiceActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // the app itself was open a moment ago: it goes on by itself when this closes
        if (SystemClock.uptimeMillis() - Headset.openAt < 5000) Headset.voiceAsked = true
        else startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
