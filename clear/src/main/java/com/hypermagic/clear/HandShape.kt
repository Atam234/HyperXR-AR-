package com.hypermagic.clear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff

/**
 * The hand as a shape, drawn from its 21 points: solid where the hand surely is, half where its edge and the
 * arm may be; there the colour decides (`HAND` in [Renderer]). Colour alone left holes in strong light and shadow.
 */
class HandShape {
    /** [box]: left, right, top, bottom in the picture as tangents. [r], [b]: the colour of this skin in this light. */
    class Drawn(val bitmap: Bitmap, val box: FloatArray, val r: Float, val b: Float)

    // one is on the screen, one on its way, one being drawn
    private val maps = Array(4) { Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888) }; private var n = 0
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    /** [p]: x, y of the points as tangents, y up; [metre]: how long a metre is there. */
    fun draw(p: FloatArray, metre: Float, r: Float, b: Float): Drawn {
        // the arm goes on from the wrist, away from the hand
        var ax = p[0] - p[18]; var ay = p[1] - p[19]; val l = kotlin.math.hypot(ax, ay).coerceAtLeast(1e-4f)
        ax = p[0] + ax / l * 0.2f * metre; ay = p[1] + ay / l * 0.2f * metre
        val m = 0.06f * metre
        val left = minOf(ax, (0..20).minOf { p[it * 2] }) - m; val right = maxOf(ax, (0..20).maxOf { p[it * 2] }) + m
        val low = minOf(ay, (0..20).minOf { p[it * 2 + 1] }) - m; val top = maxOf(ay, (0..20).maxOf { p[it * 2 + 1] }) + m
        val map = maps[n++ % maps.size]; val c = Canvas(map); c.drawColor(0, PorterDuff.Mode.CLEAR)
        val sx = SIZE / (right - left); val sy = SIZE / (top - low)
        // drawn in tangents, so lines are as wide in every direction
        c.scale(sx, -sy); c.translate(-left, -top)
        val palm = Path().apply { PALM.forEachIndexed { i, k -> if (i == 0) moveTo(p[k * 2], p[k * 2 + 1]) else lineTo(p[k * 2], p[k * 2 + 1]) }; close() }
        for ((alpha, wide) in listOf(128 to 1f, 255 to 0f)) {
            pen.color = alpha shl 24; pen.xfermode = SRC
            // where the arm goes is a guess: never solid
            if (wide > 0) { pen.strokeWidth = 0.11f * metre; c.drawLine(p[0], p[1], ax, ay, pen) }
            pen.style = Paint.Style.FILL_AND_STROKE; pen.strokeWidth = (if (wide > 0) 0.05f else 0.016f) * metre; c.drawPath(palm, pen); pen.style = Paint.Style.STROKE
            for (f in 0..4) for (k in 0..2) { val i = f * 4 + 1 + k
                pen.strokeWidth = (if (wide > 0) 0.034f else if (f == 0) 0.016f else 0.013f) * metre
                c.drawLine(p[i * 2], p[i * 2 + 1], p[i * 2 + 2], p[i * 2 + 3], pen) }
        }
        return Drawn(map, floatArrayOf(left, right, top, low), r, b)
    }

    companion object {
        const val SIZE = 96
        private val PALM = intArrayOf(0, 1, 5, 9, 13, 17)
        private val SRC = android.graphics.PorterDuffXfermode(PorterDuff.Mode.SRC)
    }
}
