package dev.floatdesk.client.media

import android.opengl.GLES20
import dev.floatdesk.client.cursor.VideoCursorGlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Draws aiming lines, hand contacts and the glow around the cursor over the video. Create and use
 * it on the GL thread. Lines have a width in output pixels, so that they look the same on every
 * output.
 */
internal class InkPass {
    private val program = GlProgram(VERTEX, FRAGMENT)
    private val vertexBuffer = IntArray(1).also { GLES20.glGenBuffers(1, it, 0) }[0]

    // Bounded decoration geometry is rebuilt into reusable primitive storage, without boxing.
    private val values =
        FloatArray(
            (MaxLines + MaxContacts * CircleSides + GlowRings * CircleSides) *
                VerticesPerQuad *
                FloatsPerVertex
        )
    private val buffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var count = 0
    private var width = 0
    private var height = 0

    /** [width] and [height] are the size of the current output in pixels. */
    fun draw(width: Int, height: Int, overlay: VideoAim) {
        if (width <= 0 || height <= 0) return
        if (overlay.segments.isEmpty() && overlay.contacts.isEmpty() && overlay.cursorGlow == null)
            return
        this.width = width
        this.height = height
        count = 0
        addLines(overlay)
        addContacts(overlay)
        overlay.cursorGlow?.let { addGlow(it) }
        if (count > 0) submit()
    }

    private fun addLines(overlay: VideoAim) {
        for (i in 0 until minOf(MaxLines, overlay.segments.size / 4)) {
            val n = i * 4
            val red = if (overlay.colors.size >= i * 3 + 3) overlay.colors[i * 3] else Red
            val green = if (overlay.colors.size >= i * 3 + 3) overlay.colors[i * 3 + 1] else Green
            val blue = if (overlay.colors.size >= i * 3 + 3) overlay.colors[i * 3 + 2] else Blue
            line(
                overlay.segments[n] * width,
                overlay.segments[n + 1] * height,
                overlay.segments[n + 2] * width,
                overlay.segments[n + 3] * height,
                overlay.thickness,
                overlay.opacity,
                red,
                green,
                blue,
            )
        }
    }

    private fun addContacts(overlay: VideoAim) {
        for (i in 0 until minOf(MaxContacts, overlay.contacts.size / 2)) {
            val x = overlay.contacts[i * 2] * width
            val y = overlay.contacts[i * 2 + 1] * height
            for (j in 0 until CircleSides) {
                val a = j * 2.0 * PI / CircleSides
                val b = (j + 1) * 2.0 * PI / CircleSides
                line(
                    x + cos(a).toFloat() * ContactRadius,
                    y + sin(a).toFloat() * ContactRadius,
                    x + cos(b).toFloat() * ContactRadius,
                    y + sin(b).toFloat() * ContactRadius,
                    2f,
                    .4f,
                    Red,
                    Green,
                    Blue,
                )
            }
        }
    }

    /** Three rings that fade outward. The radii are normalized like the center. */
    private fun addGlow(glow: VideoCursorGlow) {
        val radii = floatArrayOf(0f, .35f, .7f, 1f)
        val alpha = floatArrayOf(.30f, .22f, .08f, 0f)
        fun glowVertex(ring: Int, angle: Double) {
            val x = (glow.u + cos(angle).toFloat() * glow.radiusU * radii[ring]) * width
            val y = (glow.v + sin(angle).toFloat() * glow.radiusV * radii[ring]) * height
            vertex(x, y, alpha[ring], .24f, .94f, 1f)
        }
        for (ring in 0 until GlowRings) for (slice in 0 until CircleSides) {
            val a = slice * 2.0 * PI / CircleSides
            val b = (slice + 1) * 2.0 * PI / CircleSides
            glowVertex(ring, a)
            glowVertex(ring + 1, a)
            glowVertex(ring + 1, b)
            glowVertex(ring, a)
            glowVertex(ring + 1, b)
            glowVertex(ring, b)
        }
    }

    /** Add a vertex at a position in output pixels from the top left. */
    private fun vertex(x: Float, y: Float, alpha: Float, red: Float, green: Float, blue: Float) {
        values[count++] = x / width * 2f - 1f
        values[count++] = 1f - y / height * 2f
        values[count++] = alpha
        values[count++] = red
        values[count++] = green
        values[count++] = blue
    }

    private fun line(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        thickness: Float,
        alpha: Float,
        red: Float,
        green: Float,
        blue: Float,
    ) {
        val dx = bx - ax
        val dy = by - ay
        val length = hypot(dx, dy)
        if (!length.isFinite() || length < .001f || !thickness.isFinite()) return
        val ox = -dy / length * thickness * .5f
        val oy = dx / length * thickness * .5f
        vertex(ax + ox, ay + oy, alpha, red, green, blue)
        vertex(ax - ox, ay - oy, alpha, red, green, blue)
        vertex(bx + ox, by + oy, alpha, red, green, blue)
        vertex(bx + ox, by + oy, alpha, red, green, blue)
        vertex(ax - ox, ay - oy, alpha, red, green, blue)
        vertex(bx - ox, by - oy, alpha, red, green, blue)
    }

    private fun submit() {
        buffer.clear()
        buffer.put(values, 0, count)
        buffer.flip()
        program.use()
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFuncSeparate(
            GLES20.GL_SRC_ALPHA,
            GLES20.GL_ONE_MINUS_SRC_ALPHA,
            GLES20.GL_ONE,
            GLES20.GL_ONE_MINUS_SRC_ALPHA,
        )
        val p = program.attribute("position")
        val a = program.attribute("alpha")
        val c = program.attribute("color")
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glEnableVertexAttribArray(c)
        // Upload vertices once. Client-memory attribute pointers can outlive
        // writes to the shared staging buffer on the XR graphics driver.
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vertexBuffer)
        try {
            GLES20.glBufferData(
                GLES20.GL_ARRAY_BUFFER,
                count * 4,
                buffer,
                GLES20.GL_STREAM_DRAW,
            )
            GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 24, 0)
            GLES20.glVertexAttribPointer(a, 1, GLES20.GL_FLOAT, false, 24, 8)
            GLES20.glVertexAttribPointer(c, 3, GLES20.GL_FLOAT, false, 24, 12)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count / FloatsPerVertex)
        } finally {
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glDisableVertexAttribArray(p)
            GLES20.glDisableVertexAttribArray(a)
            GLES20.glDisableVertexAttribArray(c)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    private companion object {
        const val MaxLines = 256
        const val MaxContacts = 2
        const val GlowRings = 3
        const val CircleSides = 24
        const val VerticesPerQuad = 6
        /** x, y, alpha, red, green, blue. */
        const val FloatsPerVertex = 6
        const val ContactRadius = 5f
        /** The color of contacts, and of lines without a color. */
        const val Red = .4236f
        const val Green = .9777f
        const val Blue = 1f
        const val VERTEX =
            """
            attribute vec2 position;
            attribute float alpha;
            attribute vec3 color;
            varying float opacity;
            varying vec3 ink;
            void main() { gl_Position=vec4(position,0.0,1.0); opacity=alpha; ink=color; }
        """
        const val FRAGMENT =
            """
            precision mediump float;
            varying float opacity;
            varying vec3 ink;
            void main() { gl_FragColor=vec4(ink,opacity); }
        """
    }
}
