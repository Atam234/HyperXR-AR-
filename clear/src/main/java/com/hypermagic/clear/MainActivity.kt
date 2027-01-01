package com.hypermagic.clear

import android.view.MotionEvent
import android.view.KeyEvent
import android.os.Looper
import android.os.SystemClock
import android.os.Handler
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.hyperxr.viewers.ViewerCatalog

/** The screen before the headset: Start, and the few things that depend on the headset. */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private var start: Intent? = null

    private var report: TextView? = null
    private var heard: TextView? = null
    private val headset by lazy { Headset(this, Handler(Looper.getMainLooper())) { tell() } }
    /** Shows at once whether the headset's button reaches the app, before the phone goes into the viewer. */
    private fun tell() {
        heard?.text = if (step >= 0) "${step + 1} of ${STEPS.size}: " + STEPS[step]
            else done.ifEmpty { if (headset.count > 0) "✓ Headset works (${headset.heard}, ${headset.count})" else "Press your Bluetooth headset's button now to test it" }
        teachButton?.text = if (step >= 0) "Nothing happens? Skip this one" else "Set up left and right earphone"
    }
    private var teachButton: Button? = null
    private var account: Button? = null
    private var handSwitch = {}
    private var apps: Button? = null; private var appsNote: TextView? = null
    private fun showApps() {
        apps?.text = when (Phone.step(this)) {
            Phone.Step.INSTALL -> "Connect my apps, 1 of 3: get Shizuku"
            Phone.Step.START -> "Connect my apps, 2 of 3: start Shizuku"
            Phone.Step.ALLOW -> "Connect my apps, 3 of 3: allow"
            Phone.Step.READY -> "✓ My apps are connected"
        }
        appsNote?.text = "On Home: " + Phone.home(prefs.apps).joinToString(", ") { it.name }.ifEmpty { "none" } + "\nEvery app of this phone opens with your own account, from All my apps in AR."
    }
    /** Which apps have a button on Home. */
    private fun chooseApps() {
        val l = Phone.all; if (l.isEmpty()) return Phone.load(this) { if (Phone.all.isNotEmpty() && !isDestroyed) chooseApps() }
        val on = Phone.home(prefs.apps).map { it.id }.filter { id -> l.any { it.id == id } }.toMutableList()
        val marks = BooleanArray(l.size) { l[it].id in on }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Apps on Home, up to ${Phone.MOST}")
            .setMultiChoiceItems(l.map { it.name }.toTypedArray(), marks) { d, i, yes ->
                if (!yes) on -= l[i].id
                else if (on.size < Phone.MOST) on += l[i].id
                else { marks[i] = false; (d as AlertDialog).listView.setItemChecked(i, false); android.widget.Toast.makeText(this, "${Phone.MOST} are chosen. Take one off first", android.widget.Toast.LENGTH_SHORT).show() }
            }.setPositiveButton("Save") { _, _ -> prefs.apps = on; showApps() }.setNegativeButton("Cancel", null).show()
    }
    private fun store(pkg: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))) }
        catch (_: android.content.ActivityNotFoundException) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))) } }
    }
    /** One button that always does the next step. */
    private fun connect() {
        val ask = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        when (Phone.step(this)) {
            Phone.Step.INSTALL -> ask.setTitle("Get Shizuku").setMessage("Android does not let an app show other apps in its windows. The free app Shizuku can allow it. Install it, then come back here.\n\nWhile it is allowed, HyperMagic Clear can open your apps and tap and type in them, only when you ask for it.")
                .setPositiveButton("Get it") { _, _ -> store(Phone.SHIZUKU) }.setNegativeButton("Cancel", null).show()
            Phone.Step.START -> ask.setTitle("Start Shizuku").setMessage("Connect to Wi-Fi first.\n\n1. Phone Settings, About phone: tap the Software version (Build number) 7 times.\n2. Open Shizuku. Under “Start via Wireless debugging” press Pairing.\n3. Press Developer options, turn on Wireless debugging, open it, and press “Pair device with pairing code”.\n4. Type the 6 numbers into Shizuku's notification.\n5. Go back to Shizuku and press Start.\n\nPairing is needed once. After the phone restarts, only turn on Wireless debugging and press Start again.")
                .setPositiveButton("Open Shizuku") { _, _ -> packageManager.getLaunchIntentForPackage(Phone.SHIZUKU)?.let { startActivity(it) } }.setNegativeButton("Cancel", null).show()
            Phone.Step.ALLOW -> Phone.allow { runOnUiThread { showApps() } }
            Phone.Step.READY -> ask.setTitle("Ready").setMessage("Press Start AR, then All my apps, and choose any app. Sign in to it on the phone first.\n\nGames and VR apps that draw for a headset themselves may not work in a window.").setPositiveButton("Close", null).show()
        }
    }
    private fun showAccount() { account?.text = if (AccountActivity.signedIn()) "✓ Google account connected" else "Sign in to Google and YouTube" }
    private var step = -1; private var done = ""
    private val shown = arrayOfNulls<String>(STEPS.size)
    /** The earphones do not say which side was tapped: the user taps each once, and the signals are remembered. */
    private fun teach() {
        if (step >= 0) { next(null); return }
        step = 0; done = ""; shown.fill(null); headset.teach = { next(it) }; tell()
    }
    private var stepAt = 0L
    private fun next(signal: String?) {
        // the end of the tap before
        if (signal != null && SystemClock.uptimeMillis() - stepAt < 700) return
        stepAt = SystemClock.uptimeMillis()
        shown[step++] = signal
        if (step == STEPS.size) {
            step = -1; headset.teach = null
            val m = TapReader.learn(shown[0], shown[1], shown[2], shown[3], shown[4])
            prefs.taps = TapReader.write(m); headset.learned = m
            done = summary(m)
        }
        tell()
    }
    private fun summary(m: Map<String, Tap>): String {
        fun line(what: String, sig: String?, t: Tap, other: String) = if (sig != null && m[sig] == t) "✓ $what\n" else if (sig == null) "✗ $what: your phone or earphones kept this tap. $other\n" else "✗ $what: same signal as another tap. $other\n"
        return line("Left once: scroll up", shown[0], Tap.UP, "Tap three times instead") + line("Left twice: scroll down", shown[1], Tap.DOWN, "Use the Down button") +
            line("Left hold: type mic", shown[2], Tap.MIC, "Use the Type mic button") + line("Right once: press", shown[3], Tap.PRESS, "Tap the VR headset with a finger") +
            line("Right hold: move the window", shown[4], Tap.MOVE, if (shown[2] != null) "Any hold moves the window you look at, and types by voice while the keyboard is open" else "Use the Move button")
    }
    override fun onResume() {
        super.onResume(); headset.start(); tell(); showAccount(); showApps(); handSwitch()
        // what happened in the AR view the last time
        report?.text = if (prefs.report.isEmpty()) "" else "Last time in AR\n" + prefs.report
    }
    override fun onPause() { headset.stop(); super.onPause() }
    override fun dispatchKeyEvent(e: KeyEvent) = headset.key(e) || headset.remote(e, false) || super.dispatchKeyEvent(e)
    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean { headset.motion(e); return super.dispatchGenericMotionEvent(e) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        build(); Phone.load(this) { showApps() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun build() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(28), dp(24), dp(28)) }
        fun text(t: String, size: Float, color: Int = Color.WHITE, top: Int = 0) = TextView(this).apply { text = t; textSize = size; setTextColor(color); setPadding(0, dp(top), 0, 0); col.addView(this) }
        fun button(t: String, strong: Boolean, top: Int = 12, act: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; textSize = if (strong) 20f else 16f; setTextColor(if (strong) Color.rgb(6, 24, 26) else Color.WHITE); gravity = Gravity.CENTER; stateListAnimator = null
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(if (strong) ACCENT else CARD) }
            setOnClickListener { act() }
            col.addView(this, LinearLayout.LayoutParams(-1, dp(if (strong) 64 else 52)).apply { topMargin = dp(top) })
        }
        text("HyperMagic Clear", 30f)
        text("Websites, videos and your apps in your room", 16f, DIM, 4)
        button("Start AR", true, 24) { launch(Intent(this, ArActivity::class.java)) }
        button("Play a video from this phone", false) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE), PICK)
        }
        account = button("", false) {
            if (!AccountActivity.signedIn()) startActivity(Intent(this, AccountActivity::class.java))
            else AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Sign out?").setMessage("This signs you out of Google and of every other website in this app.")
                .setPositiveButton("Sign out") { _, _ -> AccountActivity.signOut { runOnUiThread { showAccount() } } }.setNegativeButton("Cancel", null).show()
        }
        apps = button("", false) { connect() }
        button("Choose the apps on Home", false) { chooseApps() }
        appsNote = text("", 14f, DIM, 6)
        heard = text("", 17f, ACCENT, 18)
        teachButton = button("", false, 10) { teach() }
        report = text("", 13f, DIM, 14)
        text("Press Start AR and put the phone in the headset.\n\nLYING DOWN: press Center, or Move, look where you want the window, and press again.\n\nPRESS: look at a button, then press the button of your Bluetooth headset, or tap the side of the VR headset once with a finger.\n\nEARPHONES: tap twice to scroll down, three times to scroll up. Hold while the keyboard is open to speak and type. Set up left and right to give each side its own job.\n\nMOVE THE WINDOW: look at it and hold the button of your Bluetooth headset. The window goes where you look. Press once and it stays there. The Move button does the same, and so does your open palm in front of the camera while Hand control is on.\n\nBACKGROUND: press Camera on until it says Camera off, then choose a place: galaxy, forest, beach and more. Background changes it again.", 15f, DIM, 14)

        text("Hand control", 18f, top = 28)
        lateinit var sw: Button
        fun hands() = if (prefs.hands) "Hand control: on" else "Hand control: off"
        sw = button(hands(), false, 8) { prefs.hands = !prefs.hands; sw.text = hands() }
        handSwitch = { sw.text = hands() }
        text("POINT: stretch one finger, the others folded, 20 to 60 cm from the camera. Pointing alone presses nothing.\nPRESS: hold the finger on a button, a video or a link, then tap: bend it quickly and straighten it again. Or open the hand and pinch.\nSCROLL: swipe up or down over the page with that finger.\nMOVE A WINDOW: show the open palm, hold it still, then move it.\n\nOff saves work: the app then never looks for a hand.", 15f, DIM, 8)
        text("Headset", 18f, top = 28)
        val now = ViewerCatalog.byId(prefs.viewer) ?: ViewerCatalog.all.first()
        lateinit var pick: Button
        pick = button(english(now), false, 8) {
            val all = ViewerCatalog.all
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Headset").setItems(all.map { english(it) }.toTypedArray()) { _, i ->
                prefs.viewer = all[i].id; pick.text = english(all[i])
            }.show()
        }
        val eyes = text("", 15f, DIM, 14)
        fun label() { eyes.text = "Distance between your eyes: %.0f mm. Change it only if you see double.".format(prefs.eyes) }
        label()
        col.addView(SeekBar(this).apply {
            max = 16; progress = (prefs.eyes - 55).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) { prefs.eyes = 55f + p; label() } }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }, LinearLayout.LayoutParams(-1, dp(44)))
        button("Privacy", false, 16) { AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Privacy").setMessage(PRIVACY).setPositiveButton("Close", null).show() }
        text("Free software, GPL-3.0: github.com/Atam234/HyperXR-AR-\nHand shape: WebXR Input Profiles (MIT)\nBackgrounds: Poly Haven (CC0); Milky Way and Blue Marble: NASA/Goddard Space Flight Center Scientific Visualization Studio, Gaia DPAC: ESA/Gaia/DPAC", 13f, DIM, 16)

        val scroll = ScrollView(this).apply { addView(col); setBackgroundColor(Color.rgb(14, 20, 32)) }
        // Android 15 and newer draw apps under the status and navigation bars
        if (Build.VERSION.SDK_INT >= 30) scroll.setOnApplyWindowInsetsListener { v, i -> i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).let { v.setPadding(it.left, it.top, it.right, it.bottom) }; i }
        setContentView(scroll)
    }

    /** Some names in the shared catalogue are Portuguese. */
    private fun english(v: ViewerCatalog.Viewer) = if (v.id == "cardboard-generic") "Cardboard headset"
        else v.title.replace("com fone", "with headphones").replace("com controle Bluetooth", "with Bluetooth remote").replace("com controle", "with controller")

    private fun launch(i: Intent) {
        val need = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isEmpty() || prefs.asked && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { startActivity(i); return }
        start = i
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Camera and microphone")
            .setMessage("The camera shows your room and follows your head, and your open palm when you carry a window. The microphone is used only after you press Voice or a mic button, or hold your earphone. Camera pictures never leave the phone.")
            .setPositiveButton("Continue") { _, _ -> prefs.asked = true; requestPermissions(need.toTypedArray(), ASK) }.show()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        val i = start ?: return; start = null
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startActivity(i)
        else AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("No camera")
            .setMessage("Without the camera you see windows on a dark background instead of your room.")
            .setPositiveButton("Continue") { _, _ -> startActivity(i) }.setNegativeButton("Cancel", null).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val u: Uri = data?.data ?: return
        if (code != PICK || result != RESULT_OK) return
        // so the video is still in Home next time
        runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val name = runCatching { contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
        prefs.videos = listOf(u.toString() to (name?.substringBeforeLast('.') ?: "Video")) + prefs.videos.filter { it.first != u.toString() }
        launch(Intent(this, ArActivity::class.java).setData(u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private companion object {
        val STEPS = listOf("tap the LEFT earphone once", "tap the LEFT earphone twice", "hold the LEFT earphone for two seconds. If Android asks, choose HyperMagic Clear", "tap the RIGHT earphone once", "hold the RIGHT earphone for two seconds")
        const val PICK = 1; const val ASK = 2
        val ACCENT = Color.rgb(77, 208, 200); val CARD = Color.rgb(37, 48, 70); val DIM = Color.rgb(170, 182, 204)
        const val PRIVACY = "HyperMagic Clear has no account, no ads and no tracking, and its makers receive nothing.\n\n" +
            "Camera: shows your room and follows your head, and your hand while Hand control is on, on the phone itself. Pictures are used at once and never saved or sent.\n\n" +
            "Microphone: only after you press Voice, Type mic or Search mic, or hold your earphone for it. Your phone's speech service (usually Google) turns speech into text.\n\n" +
            "Google account: you sign in on Google's own page. The app does not read or keep your password; the sign-in stays in this app's cookies on this phone.\n\n" +
            "Websites: they open in Android's web view and follow their own privacy rules. Cookies stay on this phone; clear the app's data to delete them.\n\n" +
            "My apps: only after you allow it in Shizuku. This app then opens an app of your phone when you choose it, shows its picture, and passes on your taps and text. It does not record or send what they show. Take the permission back in Shizuku at any time.\n\n" +
            "Videos: only the ones you pick."
    }
}
