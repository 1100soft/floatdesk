"""Stand-ins for the Android classes that `VideoCompositor` uses, for checks that run it on the JVM.

EGL and GL do not draw. They record every call in `GlTrace`, hand out names and count what is alive, so
that a check can follow the lifetime of the EGL objects or compare two sequences of calls. `Handler`
runs its messages on a real thread, and a display frame follows as soon as one is asked for.

    run_check("SomeCheck", IMPORTS + production(...) + checks, extra_sources=SOURCES)
"""

IMPORTS = """
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.GlTrace
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
"""

_OS = """
package android.os

import java.util.PriorityQueue

private class Message(val at: Long, val order: Long, val run: Runnable)

@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
class Looper {
    private val queue = PriorityQueue(compareBy<Message>({ it.at }, { it.order }))
    private var order = 0L
    private var quitting = false

    fun post(run: Runnable, delayMs: Long): Boolean = synchronized(queue) {
        if (quitting) return false
        queue += Message(System.nanoTime() + delayMs * 1_000_000, order++, run)
        (queue as Object).notifyAll()
        true
    }

    fun remove(run: Runnable) = synchronized(queue) { queue.removeIf { it.run === run } }

    /** Messages that are due still run. Later ones are dropped, as on Android. */
    fun quit() = synchronized(queue) {
        quitting = true
        queue.removeIf { it.at > System.nanoTime() }
        (queue as Object).notifyAll()
    }

    private fun next(): Runnable? = synchronized(queue) {
        while (true) {
            val wait = queue.peek()?.let { it.at - System.nanoTime() }
            if (wait != null && wait <= 0) return queue.remove().run
            if (wait == null && quitting) return null
            if (wait == null) (queue as Object).wait() else (queue as Object).wait(wait / 1_000_000 + 1)
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    fun loop() {
        current.set(this)
        while (true) (next() ?: return).run()
    }

    companion object {
        private val current = ThreadLocal<Looper>()
        @JvmStatic fun myLooper(): Looper? = current.get()
    }
}

class HandlerThread(name: String) : Thread(name) {
    val looper = Looper()
    init { isDaemon = true }
    override fun run() = looper.loop()
    fun quitSafely() = looper.quit()
}

class Handler(val looper: Looper) {
    fun post(run: Runnable) = looper.post(run, 0)
    fun postDelayed(run: Runnable, delayMs: Long) = looper.post(run, delayMs)
    fun removeCallbacks(run: Runnable) { looper.remove(run) }
}

object SystemClock {
    @JvmStatic fun elapsedRealtime() = System.nanoTime() / 1_000_000
    @JvmStatic fun uptimeMillis() = System.nanoTime() / 1_000_000
}
"""

_UTIL = """
package android.util

object Log {
    val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable?>()
    @JvmStatic fun i(tag: String, message: String) = 0
    @JvmStatic fun w(tag: String, message: String, error: Throwable? = null) = 0
    @JvmStatic fun e(tag: String, message: String, error: Throwable? = null): Int { errors += error; return 0 }
}
"""

_VIEW = """
package android.view

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper

/** An output has a size in pixels. A producer's surface belongs to a texture. */
class Surface(val width: Int, val height: Int) {
    constructor(texture: SurfaceTexture) : this(0, 0)
    @Volatile var isValid = true
        private set
    fun release() { isValid = false }
}

class Choreographer private constructor(private val looper: Looper) {
    fun interface FrameCallback { fun doFrame(timeNs: Long) }
    fun postFrameCallback(callback: FrameCallback) {
        Handler(looper).post { callback.doFrame(System.nanoTime()) }
    }
    companion object {
        @JvmStatic fun getInstance() = Choreographer(checkNotNull(Looper.myLooper()))
    }
}
"""

_GRAPHICS = """
package android.graphics

import android.opengl.GlTrace
import android.os.Handler

class SurfaceTexture(private val name: Int) {
    fun interface OnFrameAvailableListener { fun onFrameAvailable(texture: SurfaceTexture) }
    private var listener: Pair<OnFrameAvailableListener, Handler>? = null
    @Volatile var timestamp = 0L
        private set
    @Volatile private var next = 0L
    init { all[name] = this }

    fun setDefaultBufferSize(width: Int, height: Int) = GlTrace.add("setDefaultBufferSize", name, width, height)
    fun setOnFrameAvailableListener(value: OnFrameAvailableListener, handler: Handler) {
        listener = value to handler
    }
    fun updateTexImage() {
        timestamp = next
        GlTrace.add("updateTexImage", name)
    }
    fun getTransformMatrix(matrix: FloatArray) { for (i in 0 until 16) matrix[i] = if (i % 5 == 0) 1f else 0f }
    fun release() {
        all.remove(name)
        GlTrace.add("releaseTexture", name)
    }

    /** What the codec does when it has drawn a picture. */
    fun produce(timestampNs: Long) {
        next = timestampNs
        val (callback, handler) = checkNotNull(listener)
        handler.post { callback.onFrameAvailable(this) }
    }

    companion object {
        /** Textures that are not released, by their GL name. */
        val all = java.util.concurrent.ConcurrentHashMap<Int, SurfaceTexture>()
    }
}

class Typeface { companion object { @JvmField val DEFAULT = Typeface() } }

class Paint(flags: Int) {
    class FontMetrics { @JvmField val ascent = -24f; @JvmField val descent = 8f }
    var typeface: Typeface? = null
    var textSize = 0f
    var color = 0
    val fontMetrics = FontMetrics()
    fun measureText(text: String) = text.length * 16f
    companion object { const val ANTI_ALIAS_FLAG = 1 }
}

class Bitmap(val width: Int, val height: Int) {
    enum class Config { ARGB_8888 }
    var content = ""
    fun recycle() {}
    companion object {
        @JvmStatic fun createBitmap(width: Int, height: Int, config: Config) = Bitmap(width, height)
    }
}

class Canvas(private val bitmap: Bitmap) {
    fun drawText(text: String, x: Float, y: Float, paint: Paint) { bitmap.content += "$text@$x,$y" }
}
"""

_EGL_CONSTANTS = {
    "EGL_ALPHA_SIZE": 12321,
    "EGL_BLUE_SIZE": 12322,
    "EGL_CONTEXT_CLIENT_VERSION": 12440,
    "EGL_DEFAULT_DISPLAY": 0,
    "EGL_DRAW": 12377,
    "EGL_GREEN_SIZE": 12323,
    "EGL_HEIGHT": 12374,
    "EGL_NONE": 12344,
    "EGL_OPENGL_ES2_BIT": 4,
    "EGL_PBUFFER_BIT": 1,
    "EGL_RED_SIZE": 12324,
    "EGL_RENDERABLE_TYPE": 12352,
    "EGL_SURFACE_TYPE": 12339,
    "EGL_WIDTH": 12375,
    "EGL_WINDOW_BIT": 4,
}
_GL_CONSTANTS = {
    "GL_ARRAY_BUFFER": 34962,
    "GL_BLEND": 3042,
    "GL_CLAMP_TO_EDGE": 33071,
    "GL_COLOR_BUFFER_BIT": 16384,
    "GL_COMPILE_STATUS": 35713,
    "GL_FLOAT": 5126,
    "GL_FRAGMENT_SHADER": 35632,
    "GL_LINEAR": 9729,
    "GL_LINK_STATUS": 35714,
    "GL_MAX_TEXTURE_SIZE": 3379,
    "GL_MAX_VIEWPORT_DIMS": 3386,
    "GL_ONE": 1,
    "GL_ONE_MINUS_SRC_ALPHA": 771,
    "GL_RGBA": 6408,
    "GL_SCISSOR_TEST": 3089,
    "GL_SRC_ALPHA": 770,
    "GL_STREAM_DRAW": 35040,
    "GL_TEXTURE0": 33984,
    "GL_TEXTURE1": 33985,
    "GL_TEXTURE_2D": 3553,
    "GL_TEXTURE3": 33987,
    "GL_TEXTURE_MAG_FILTER": 10240,
    "GL_TEXTURE_MIN_FILTER": 10241,
    "GL_TEXTURE_WRAP_S": 10242,
    "GL_TEXTURE_WRAP_T": 10243,
    "GL_TRIANGLES": 4,
    "GL_TRIANGLE_STRIP": 5,
    "GL_UNSIGNED_BYTE": 5121,
    "GL_VERTEX_SHADER": 35633,
}
# GL calls that only have to be recorded, with their parameter types.
_RECORDED = {
    "glActiveTexture": "Int",
    "glAttachShader": "Int Int",
    "glBindBuffer": "Int Int",
    "glBindTexture": "Int Int",
    "glBlendFuncSeparate": "Int Int Int Int",
    "glBufferData": "Int Int Buffer Int",
    "glClear": "Int",
    "glClearColor": "Float Float Float Float",
    "glCompileShader": "Int",
    "glDeleteShader": "Int",
    "glDisable": "Int",
    "glDisableVertexAttribArray": "Int",
    "glDrawArrays": "Int Int Int",
    "glEnable": "Int",
    "glEnableVertexAttribArray": "Int",
    "glLinkProgram": "Int",
    "glShaderSource": "Int String",
    "glTexImage2D": "Int Int Int Int Int Int Int Int Buffer",
    "glTexParameteri": "Int Int Int",
    "glTexSubImage2D": "Int Int Int Int Int Int Int Int Buffer",
    "glUniform1f": "Int Float",
    "glUniform1i": "Int Int",
    "glUniform2f": "Int Float Float",
    "glUniform4f": "Int Float Float Float Float",
    "glUniform4fv": "Int Int FloatArray Int",
    "glUniformMatrix4fv": "Int Int Boolean FloatArray Int",
    "glUseProgram": "Int",
    "glViewport": "Int Int Int Int",
}


def _constants(values: dict[str, int]) -> str:
    return "\n".join(
        f"    const val {name} = {value}" for name, value in values.items()
    )


def _recorded() -> str:
    lines = []
    for name, types in _RECORDED.items():
        parameters = [f"p{i}: {kind}" for i, kind in enumerate(types.split())]
        values = ", ".join(f"p{i}" for i in range(len(parameters)))
        lines.append(
            f'    @JvmStatic fun {name}({", ".join(parameters)}) = GlTrace.add("{name}", {values})'
        )
    return "\n".join(lines)


_OPENGL = (
    """
package android.opengl

import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import android.graphics.Bitmap
import android.view.Surface

object GlTrace {
    val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** EGL surfaces and contexts that are not destroyed. */
    val alive: MutableSet<Any> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Runs before each EGL call and each link, which may wait or throw here. */
    @Volatile var before: (String) -> Unit = {}

    fun add(call: String, vararg values: Any?) {
        calls += "$call(" + values.joinToString { text(it) } + ")"
    }

    private fun text(value: Any?): String = when (value) {
        is FloatArray -> value.contentToString()
        is IntArray -> value.contentToString()
        is ByteBuffer -> value.duplicate().let { b -> "bytes:" + List(b.remaining()) { b.get() }.hashCode() + "/" + value.remaining() }
        is FloatBuffer -> value.duplicate().let { b -> "floats:" + List(b.remaining()) { b.get() }.hashCode() + "/" + value.remaining() }
        is String -> if (value.length > 60) "text:${value.hashCode()}" else value
        else -> value.toString()
    }
}

class EGLConfig { override fun toString() = "config" }
class EGLDisplay(private val name: String) { override fun toString() = name }
class EGLContext(private val name: String) { override fun toString() = name }
class EGLSurface(private val name: String, val width: Int, val height: Int) { override fun toString() = name }

object EGL14 {
"""
    + _constants(_EGL_CONSTANTS)
    + """
    @JvmField val EGL_NO_DISPLAY = EGLDisplay("no-display")
    @JvmField val EGL_NO_CONTEXT = EGLContext("no-context")
    @JvmField val EGL_NO_SURFACE = EGLSurface("no-surface", 0, 0)
    private val names = java.util.concurrent.atomic.AtomicInteger()
    private val current = ThreadLocal<EGLSurface>()

    private fun call(name: String, vararg values: Any?) {
        GlTrace.before(name)
        GlTrace.add(name, *values)
    }
    fun reset() = names.set(0)
    @JvmStatic fun eglGetDisplay(id: Int): EGLDisplay { call("eglGetDisplay", id); return EGLDisplay("display") }
    @JvmStatic fun eglInitialize(display: EGLDisplay, major: IntArray, a: Int, minor: IntArray, b: Int): Boolean {
        call("eglInitialize", display)
        return true
    }
    @JvmStatic fun eglChooseConfig(display: EGLDisplay, wanted: IntArray, a: Int, configs: Array<EGLConfig?>, b: Int, size: Int, count: IntArray, c: Int): Boolean {
        call("eglChooseConfig", wanted)
        configs[0] = EGLConfig()
        return true
    }
    @JvmStatic fun eglCreateContext(display: EGLDisplay, config: EGLConfig?, share: EGLContext, wanted: IntArray, a: Int): EGLContext {
        call("eglCreateContext", wanted)
        return EGLContext("context").also { GlTrace.alive += it }
    }
    private fun surface(kind: String, width: Int, height: Int) =
        EGLSurface("$kind${names.incrementAndGet()}", width, height).also { GlTrace.alive += it }
    @JvmStatic fun eglCreatePbufferSurface(display: EGLDisplay, config: EGLConfig?, wanted: IntArray, a: Int): EGLSurface {
        call("eglCreatePbufferSurface", wanted)
        return surface("pbuffer", 1, 1)
    }
    @JvmStatic fun eglCreateWindowSurface(display: EGLDisplay, config: EGLConfig?, output: Any, wanted: IntArray, a: Int): EGLSurface {
        call("eglCreateWindowSurface", wanted)
        return surface("window", (output as Surface).width, output.height)
    }
    @JvmStatic fun eglMakeCurrent(display: EGLDisplay, draw: EGLSurface, read: EGLSurface, context: EGLContext): Boolean {
        call("eglMakeCurrent", draw, read, context)
        current.set(draw)
        return true
    }
    @JvmStatic fun eglGetCurrentSurface(which: Int): EGLSurface = current.get() ?: EGL_NO_SURFACE
    @JvmStatic fun eglQuerySurface(display: EGLDisplay, surface: EGLSurface, what: Int, value: IntArray, a: Int): Boolean {
        value[a] = if (what == EGL_WIDTH) surface.width else surface.height
        return true
    }
    @JvmStatic fun eglSwapBuffers(display: EGLDisplay, surface: EGLSurface): Boolean { call("eglSwapBuffers", surface); return true }
    @JvmStatic fun eglDestroySurface(display: EGLDisplay, surface: EGLSurface): Boolean {
        call("eglDestroySurface", surface)
        check(GlTrace.alive.remove(surface)) { "$surface was destroyed twice" }
        return true
    }
    @JvmStatic fun eglDestroyContext(display: EGLDisplay, context: EGLContext): Boolean {
        call("eglDestroyContext", context)
        check(GlTrace.alive.remove(context))
        return true
    }
    @JvmStatic fun eglTerminate(display: EGLDisplay): Boolean { call("eglTerminate", display); return true }
}

object EGLExt {
    @JvmStatic fun eglPresentationTimeANDROID(display: EGLDisplay, surface: EGLSurface, time: Long): Boolean {
        GlTrace.add("eglPresentationTimeANDROID", surface, time)
        return true
    }
}

object GLES11Ext { const val GL_TEXTURE_EXTERNAL_OES = 36197 }

object GLUtils {
    @JvmStatic fun texImage2D(target: Int, level: Int, bitmap: Bitmap, border: Int) =
        GlTrace.add("texImage2D", target, level, bitmap.width, bitmap.height, bitmap.content, border)
}

object GLES20 {
"""
    + _constants(_GL_CONSTANTS)
    + "\n"
    + _recorded()
    + """
    private val names = java.util.concurrent.atomic.AtomicInteger()
    private val variables = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun reset() { names.set(0); variables.clear() }
    private fun generate(kind: String, count: Int, ids: IntArray, offset: Int) {
        for (i in 0 until count) ids[offset + i] = names.incrementAndGet()
        GlTrace.add(kind, ids)
    }
    @JvmStatic fun glGenTextures(count: Int, ids: IntArray, offset: Int) = generate("glGenTextures", count, ids, offset)
    @JvmStatic fun glDeleteTextures(count: Int, ids: IntArray, offset: Int) =
        GlTrace.add("glDeleteTextures", ids.slice(offset until offset + count))
    @JvmStatic fun glGenBuffers(count: Int, ids: IntArray, offset: Int) = generate("glGenBuffers", count, ids, offset)
    @JvmStatic fun glCreateProgram(): Int = names.incrementAndGet().also { GlTrace.add("glCreateProgram", it) }
    @JvmStatic fun glCreateShader(kind: Int): Int = names.incrementAndGet().also { GlTrace.add("glCreateShader", kind, it) }
    /** Locations are recorded where they are used, as program and name. */
    private fun location(program: Int, name: String): Int = variables.getOrPut("$program:$name") {
        GlTrace.add("location", program, name)
        1000 + variables.size
    }
    @JvmStatic fun glGetUniformLocation(program: Int, name: String) = location(program, name)
    @JvmStatic fun glGetAttribLocation(program: Int, name: String) = location(program, name)
    @JvmStatic fun glGetIntegerv(what: Int, values: IntArray, offset: Int) { for (i in offset until values.size) values[i] = 8192 }
    @JvmStatic fun glGetShaderiv(shader: Int, what: Int, values: IntArray, offset: Int) { values[offset] = 1 }
    @JvmStatic fun glGetProgramiv(program: Int, what: Int, values: IntArray, offset: Int) {
        GlTrace.before("glGetProgramiv")
        values[offset] = 1
    }
    @JvmStatic fun glGetShaderInfoLog(shader: Int) = ""
    @JvmStatic fun glGetProgramInfoLog(program: Int) = ""
    @JvmStatic fun glVertexAttribPointer(index: Int, size: Int, type: Int, normalized: Boolean, stride: Int, data: Buffer) =
        GlTrace.add("glVertexAttribPointer", index, size, type, normalized, stride, data)
    @JvmStatic fun glVertexAttribPointer(index: Int, size: Int, type: Int, normalized: Boolean, stride: Int, offset: Int) =
        GlTrace.add("glVertexAttribPointer", index, size, type, normalized, stride, offset)
}
"""
)

SOURCES = {
    "FakeOs.kt": _OS,
    "FakeUtil.kt": _UTIL,
    "FakeView.kt": _VIEW,
    "FakeGraphics.kt": _GRAPHICS,
    "FakeOpenGl.kt": _OPENGL,
}
