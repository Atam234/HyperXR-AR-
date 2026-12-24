package com.hypermagic.clear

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
import android.widget.Switch
import android.widget.TextView
import com.hyperxr.viewers.ViewerCatalog

/** The screen before the headset: Start, and the few things that depend on the headset. */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private var start: Intent? = null
    private lateinit var auto: Switch

    /** It can also be switched inside the AR view. */
    override fun onResume() { super.onResume(); auto.isChecked = prefs.lookToClick }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        build()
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
        text("Websites and videos in your room", 16f, DIM, 4)
        button("Start AR", true, 24) { launch(Intent(this, ArActivity::class.java)) }
        button("Play a video from this phone", false) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE), PICK)
        }
        text("Press Start AR, then put the phone in the headset with its back camera uncovered.\n\n👍 or 👌  press what you look at\n🖐  open palm: move the window, lower your hand to leave it there", 15f, DIM, 14)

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
        auto = Switch(this).apply {
            text = "Auto press: look at a button to press it"; textSize = 15f; setTextColor(Color.WHITE); isChecked = prefs.lookToClick
            setOnCheckedChangeListener { _, on -> prefs.lookToClick = on }
        }
        col.addView(auto, LinearLayout.LayoutParams(-1, dp(56)))
        button("Privacy", false, 16) { AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Privacy").setMessage(PRIVACY).setPositiveButton("Close", null).show() }
        text("Free software, GPL-3.0: github.com/Atam234/HyperXR-AR-", 13f, DIM, 16)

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
            .setMessage("The camera shows your room and follows your head and hand signs. The microphone is used only after you press Voice or a mic button. Camera pictures never leave the phone.")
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
        const val PICK = 1; const val ASK = 2
        val ACCENT = Color.rgb(77, 208, 200); val CARD = Color.rgb(37, 48, 70); val DIM = Color.rgb(170, 182, 204)
        const val PRIVACY = "HyperMagic Clear has no account, no ads and no tracking, and its makers receive nothing.\n\n" +
            "Camera: shows your room and follows your head and hand signs, on the phone itself. Pictures are used at once and never saved or sent.\n\n" +
            "Microphone: only after you press Voice, Type mic or Search mic. Your phone's speech service (usually Google) turns speech into text.\n\n" +
            "Websites: they open in Android's web view and follow their own privacy rules. Cookies stay on this phone; clear the app's data to delete them.\n\n" +
            "Videos: only the ones you pick."
    }
}
