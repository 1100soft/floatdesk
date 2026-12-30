package dev.floatdesk.client.media

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.view.Surface

/**
 * One OpenGL ES 2 context, used only on the thread that called [open]. A one-pixel offscreen
 * surface keeps the context current while there is no output.
 */
internal class EglSession {
    private var display = EGL14.EGL_NO_DISPLAY
    private var context = EGL14.EGL_NO_CONTEXT
    private var pbuffer = EGL14.EGL_NO_SURFACE
    private var config: EGLConfig? = null

    /** If a step fails, [close] releases what the steps before it have created. */
    fun open() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
        val configs = arrayOfNulls<EGLConfig>(1)
        check(
            EGL14.eglChooseConfig(
                display,
                intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE,
                    EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE,
                    EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE,
                    8,
                    EGL14.EGL_GREEN_SIZE,
                    8,
                    EGL14.EGL_BLUE_SIZE,
                    8,
                    EGL14.EGL_ALPHA_SIZE,
                    8,
                    EGL14.EGL_NONE,
                ),
                0,
                configs,
                0,
                1,
                IntArray(1),
                0,
            )
        )
        config = checkNotNull(configs[0])
        context =
            EGL14.eglCreateContext(
                display,
                config,
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                0,
            )
        check(context != EGL14.EGL_NO_CONTEXT)
        pbuffer =
            EGL14.eglCreatePbufferSurface(
                display,
                config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
                0,
            )
        check(makeCurrent())
    }

    /** Longest side in pixels that an output may have. */
    fun outputLimit(): Int {
        val maxTexture = IntArray(1)
        val maxViewport = IntArray(2)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTexture, 0)
        GLES20.glGetIntegerv(GLES20.GL_MAX_VIEWPORT_DIMS, maxViewport, 0)
        return minOf(8192, maxTexture[0], maxViewport[0], maxViewport[1]).coerceAtLeast(2)
    }

    /** Draw into [output], or offscreen if it is null or no surface. */
    fun makeCurrent(output: EGLSurface? = null): Boolean {
        val surface = output?.takeIf { it != EGL14.EGL_NO_SURFACE } ?: pbuffer
        return EGL14.eglMakeCurrent(display, surface, surface, context)
    }

    fun isCurrent(output: EGLSurface) = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW) == output

    /** An output accepts one producer at a time. This one ends with [destroy]. */
    fun createOutput(surface: Surface): EGLSurface =
        EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)

    fun destroy(output: EGLSurface) {
        EGL14.eglDestroySurface(display, output)
    }

    /** Width and height in pixels. */
    fun size(output: EGLSurface): Pair<Int, Int> {
        val width = IntArray(1)
        val height = IntArray(1)
        EGL14.eglQuerySurface(display, output, EGL14.EGL_WIDTH, width, 0)
        EGL14.eglQuerySurface(display, output, EGL14.EGL_HEIGHT, height, 0)
        return width[0] to height[0]
    }

    fun setPresentationTime(output: EGLSurface, timeNs: Long) {
        android.opengl.EGLExt.eglPresentationTimeANDROID(display, output, timeNs)
    }

    fun swap(output: EGLSurface) = EGL14.eglSwapBuffers(display, output)

    /** Release everything that [open] created, and [output] before it. */
    fun close(output: EGLSurface) {
        if (display == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(
            display,
            EGL14.EGL_NO_SURFACE,
            EGL14.EGL_NO_SURFACE,
            EGL14.EGL_NO_CONTEXT,
        )
        if (output != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, output)
        if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
    }
}
