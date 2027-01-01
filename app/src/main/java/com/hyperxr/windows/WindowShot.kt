package com.hyperxr.windows

import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES30
import com.hyperxr.rendering.Gl
import com.hyperxr.rendering.RenderTarget
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A flat picture of what a window shows, whatever draws into it (Gecko, WebView, another app). */
object WindowShot {
    private const val MAX_WIDTH = 1024
    private const val VS = "#version 300 es\nin vec3 aPos;out vec2 vUv;uniform mat4 uTex;" +
        // row 0 of the framebuffer is read first, so the top of the window is drawn at the bottom
        "void main(){vUv=(uTex*vec4(aPos.xy*0.5+0.5,0.0,1.0)).xy;gl_Position=vec4(aPos.xy,0.0,1.0);}"
    private const val FS = "#version 300 es\n#extension GL_OES_EGL_image_external_essl3 : require\nprecision mediump float;" +
        "in vec2 vUv;out vec4 c;uniform samplerExternalOES uImg;void main(){c=vec4(texture(uImg,vUv).rgb,1.0);}"

    /** GL thread. Null while the window has not drawn anything. */
    fun take(s: VirtualScreen): Bitmap? {
        if (!s.hasFrame) return null
        val w = minOf(s.widthPx, MAX_WIDTH); val h = s.heightPx * w / s.widthPx
        val fbo = IntArray(1); val view = IntArray(4); val vao = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, fbo, 0)
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, view, 0)
        GLES30.glGetIntegerv(GLES30.GL_VERTEX_ARRAY_BINDING, vao, 0)
        val caps = intArrayOf(GLES30.GL_DEPTH_TEST, GLES30.GL_BLEND, GLES30.GL_CULL_FACE, GLES30.GL_SCISSOR_TEST)
        val on = caps.map { GLES30.glIsEnabled(it) }
        val own = IntArray(1); val vbo = IntArray(1)
        var program = 0; var target: RenderTarget? = null
        try {
            caps.forEach { GLES30.glDisable(it) }
            target = RenderTarget(w, h, depth = false).also { it.bind() }
            program = Gl.compile(VS, FS, "window-shot")
            GLES30.glUseProgram(program)
            GLES30.glGenVertexArrays(1, own, 0); GLES30.glBindVertexArray(own[0])
            GLES30.glGenBuffers(1, vbo, 0); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
            val quad = Gl.floatBuffer(12).apply { put(floatArrayOf(-1f, -1f, 0f, 1f, -1f, 0f, -1f, 1f, 0f, 1f, 1f, 0f)); position(0) }
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 48, quad, GLES30.GL_STATIC_DRAW)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, s.texture)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uImg"), 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uTex"), 1, false, s.texMatrix, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(buf) }
        } finally {
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            GLES30.glBindVertexArray(vao[0])
            GLES30.glDeleteBuffers(1, vbo, 0); GLES30.glDeleteVertexArrays(1, own, 0)
            GLES30.glUseProgram(0)
            if (program != 0) GLES30.glDeleteProgram(program)
            target?.release()
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
            GLES30.glViewport(view[0], view[1], view[2], view[3])
            caps.forEachIndexed { i, c -> if (on[i]) GLES30.glEnable(c) }
        }
    }

    /** One flat colour: a page that has loaded but is not painted yet (or really is empty). */
    fun blank(b: Bitmap): Boolean {
        val first = b.getPixel(0, 0)
        for (y in 0 until b.height step 8) for (x in 0 until b.width step 8) if (b.getPixel(x, y) != first) return false
        return true
    }

    fun jpeg(b: Bitmap): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 75, it); b.recycle() }.toByteArray()
}
