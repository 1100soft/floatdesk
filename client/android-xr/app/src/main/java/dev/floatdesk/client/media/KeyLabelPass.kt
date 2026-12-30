package dev.floatdesk.client.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import kotlin.math.ceil

/**
 * Draws the last typed key or shortcut in the top right corner of the window that received it. Used
 * on the GL thread. Program and texture are created with the first label.
 */
internal class KeyLabelPass {
    private var program: GlProgram? = null
    private var texture = 0
    private val corners = outputCorners()
    /** The text in [texture], and the width of its image divided by the height. */
    private var shownText = ""
    private var textAspect = 1f
    private val paint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textSize = 32f
            color = 0xFF55E6FF.toInt()
        }
    }

    /** [width] and [height] are the size of the current output in pixels. */
    fun draw(label: VideoKeyLabel, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val text = label.text.take(36)
        if (text.isBlank()) return
        val program = program ?: GlProgram(VERTEX, FRAGMENT).also { program = it }
        if (texture == 0) texture = newTexture()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        if (shownText != text) upload(text)
        val rect = label.bounds
        val contentWidth = rect.right - rect.left
        val contentHeight = rect.bottom - rect.top
        val aspect = textAspect * height / width
        val h = minOf(contentHeight * .045f, contentWidth * .45f / aspect)
        if (h <= 0f) return
        val right = rect.right - contentWidth * .025f
        val top = rect.top + contentHeight * .025f
        val left = right - aspect * h
        program.use()
        GLES20.glUniform1i(program.uniform("glyph"), 0)
        GLES20.glUniform4f(
            program.uniform("bounds"),
            2f * left - 1f,
            1f - 2f * (top + h),
            2f * right - 1f,
            1f - 2f * top,
        )
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFuncSeparate(
            GLES20.GL_ONE,
            GLES20.GL_ONE_MINUS_SRC_ALPHA,
            GLES20.GL_ONE,
            GLES20.GL_ONE_MINUS_SRC_ALPHA,
        )
        val position = program.attribute("position")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, corners)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(position)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun upload(text: String) {
        val metrics = paint.fontMetrics
        val w = ceil(paint.measureText(text)).toInt() + 4
        val h = ceil(metrics.descent - metrics.ascent).toInt() + 4
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).drawText(text, 2f, 2f - metrics.ascent, paint)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        } finally {
            bitmap.recycle()
        }
        interpolate(GLES20.GL_TEXTURE_2D)
        clampToEdge(GLES20.GL_TEXTURE_2D)
        shownText = text
        textAspect = w.toFloat() / h
    }

    private companion object {
        const val VERTEX =
            """
            attribute vec2 position;
            uniform vec4 bounds;
            varying vec2 uv;
            void main() {
                vec2 p=position*0.5+0.5;
                gl_Position=vec4(mix(bounds.xy,bounds.zw,p),0.0,1.0);
                uv=vec2(p.x,1.0-p.y);
            }
        """
        const val FRAGMENT =
            """
            precision mediump float;
            uniform sampler2D glyph;
            varying vec2 uv;
            void main(){gl_FragColor=texture2D(glyph,uv)*0.8;}
        """
    }
}
