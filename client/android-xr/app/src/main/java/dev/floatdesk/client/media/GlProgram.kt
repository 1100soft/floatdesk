package dev.floatdesk.client.media

import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** A linked shader program. The locations of its variables are looked up once, at the first use. */
internal class GlProgram(vertex: String, fragment: String) {
    private val id = link(vertex, fragment)
    private val uniforms = mutableMapOf<String, Int>()
    private val attributes = mutableMapOf<String, Int>()

    fun use() = GLES20.glUseProgram(id)

    fun uniform(name: String) = uniforms.getOrPut(name) { GLES20.glGetUniformLocation(id, name) }

    fun attribute(name: String) = attributes.getOrPut(name) { GLES20.glGetAttribLocation(id, name) }

    private fun link(vertex: String, fragment: String): Int {
        val linked = GLES20.glCreateProgram()
        for ((kind, source) in
            listOf(GLES20.GL_VERTEX_SHADER to vertex, GLES20.GL_FRAGMENT_SHADER to fragment)) {
            val shader = GLES20.glCreateShader(kind)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { GLES20.glGetShaderInfoLog(shader) }
            GLES20.glAttachShader(linked, shader)
            GLES20.glDeleteShader(shader)
        }
        GLES20.glLinkProgram(linked)
        val status = IntArray(1)
        GLES20.glGetProgramiv(linked, GLES20.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { GLES20.glGetProgramInfoLog(linked) }
        return linked
    }
}

internal fun newTexture(): Int {
    val id = IntArray(1)
    GLES20.glGenTextures(1, id, 0)
    return id[0]
}

/** A texture that receives the pictures of a decoder. Leaves it bound. */
internal fun newVideoTexture(): Int =
    newTexture().also { id ->
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        interpolate(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        clampToEdge(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
    }

/** Interpolate between the pixels of the bound texture. */
internal fun interpolate(target: Int) {
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
}

/** Repeat the outermost pixels of the bound texture beyond its edge. */
internal fun clampToEdge(target: Int) {
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
}

/** Corners of the whole output in clip space, as a triangle strip of x and y. */
internal fun outputCorners(): FloatBuffer =
    ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        .also { it.position(0) }
