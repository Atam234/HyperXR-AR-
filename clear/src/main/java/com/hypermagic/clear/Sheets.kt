package com.hypermagic.clear

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.text.TextPaint
import android.text.TextUtils

class Button(val id: String, val label: String, val box: RectF)

/** A flat drawing with buttons (home, the bar under the window, the keyboard), sent to the GPU only when it changes. */
class Sheet(val w: Int, val h: Int) {
    @Volatile var buttons: List<Button> = emptyList(); private set
    private var bitmap: Bitmap? = null
    @Volatile private var next: Bitmap? = null
    private var tex = 0

    fun draw(list: List<Button>, title: String = "", note: String = "", big: Boolean = false, strong: Set<String> = emptySet(), pictures: Map<String, Bitmap> = emptyMap()) {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        fill.color = Color.argb(235, 14, 20, 32)
        c.drawRoundRect(1f, 1f, w - 1f, h - 1f, 34f, 34f, fill)
        text.textAlign = Paint.Align.LEFT
        if (title.isNotEmpty()) { text.color = Color.WHITE; text.textSize = 44f; c.drawText(cut(title, w - 80f), 40f, 66f, text) }
        if (note.isNotEmpty()) { text.color = Color.rgb(150, 220, 215); text.textSize = 30f; c.drawText(cut(note, w - 80f), 40f, if (title.isEmpty()) 42f else 108f, text) }
        text.textAlign = Paint.Align.CENTER
        for (x in list) {
            fill.color = if (x.id in strong) Color.rgb(20, 104, 100) else Color.rgb(37, 48, 70)
            c.drawRoundRect(x.box, 20f, 20f, fill)
            val p = pictures[x.id]
            if (p != null) {
                if (p.width == p.height) {
                    // the picture of an app: whole, above its name
                    val s = x.box.height() - 62f; val l = x.box.centerX() - s / 2; val t = x.box.top + 12f
                    c.drawBitmap(p, null, RectF(l, t, l + s, t + s), shade.apply { shader = null })
                    text.color = Color.WHITE; text.textSize = 27f; c.drawText(cut(x.label, x.box.width() - 12f), x.box.centerX(), x.box.bottom - 16f, text)
                    continue
                }
                // the picture fills the button, the name stands on a dark strip below
                val r = RectF(x.box).apply { inset(5f, 5f) }; val k = maxOf(r.width() / p.width, r.height() / p.height)
                shade.shader = BitmapShader(p, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setScale(k, k); postTranslate(r.centerX() - p.width * k / 2, r.centerY() - p.height * k / 2) }) }
                c.drawRoundRect(r, 16f, 16f, shade)
                fill.color = Color.argb(170, 8, 12, 20); c.drawRect(r.left, r.bottom - 38f, r.right, r.bottom - 6f, fill)
                text.color = Color.WHITE; text.textSize = 27f; c.drawText(cut(x.label, r.width() - 12f), r.centerX(), r.bottom - 13f, text)
                continue
            }
            text.color = Color.WHITE; text.textSize = if (big) 38f else 34f
            text.measureText(x.label).let { if (it > x.box.width() - 16f) text.textSize = maxOf(26f, text.textSize * (x.box.width() - 16f) / it) }
            c.drawText(cut(x.label, x.box.width() - 16f), x.box.centerX(), x.box.centerY() - (text.ascent() + text.descent()) / 2, text)
        }
        buttons = list; next = b
    }
    private fun cut(s: String, width: Float) = TextUtils.ellipsize(s, text, width, TextUtils.TruncateAt.END).toString()

    fun hit(u: Float, v: Float) = buttons.firstOrNull { it.box.contains(u * w, v * h) }

    /** The button there, or the nearest one within [reach]: a finger is no mouse. */
    fun near(u: Float, v: Float, reach: Float): Button? {
        val x = u * w; val y = v * h
        fun d(b: Button) = maxOf(b.box.left - x, x - b.box.right, b.box.top - y, y - b.box.bottom)
        return buttons.minByOrNull { d(it) }?.takeIf { d(it) <= reach * w }
    }

    /** GL thread. */
    fun texture(): Int {
        val b = next ?: return tex
        next = null; bitmap = b
        if (tex == 0) { val id = IntArray(1); glGenTextures(1, id, 0); tex = id[0] }
        glBindTexture(GL_TEXTURE_2D, tex)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0); glGenerateMipmap(GL_TEXTURE_2D)
        return tex
    }
    /** The GPU forgot everything (the app was in the background). */
    fun lost() { tex = 0; if (next == null) next = bitmap }

    companion object {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shade = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }

        /** [cells] in rows of [cols], filling the box. */
        fun grid(cells: List<Pair<String, String>>, cols: Int, left: Float, top: Float, right: Float, bottom: Float, rows: Int = (cells.size + cols - 1) / cols, gap: Float = 14f): List<Button> {
            val bw = (right - left - gap * (cols - 1)) / cols; val bh = (bottom - top - gap * (rows - 1)) / rows
            return cells.mapIndexed { i, (id, label) ->
                val x = left + (i % cols) * (bw + gap); val y = top + (i / cols) * (bh + gap)
                Button(id, label, RectF(x, y, x + bw, y + bh))
            }
        }
    }
}
