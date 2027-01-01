package dev.floatdesk.client.media

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import dev.floatdesk.client.geometry.ViewProjection
import dev.floatdesk.client.net.DetailDiagnostics
import dev.floatdesk.client.net.DiagnosticSnapshot
import dev.floatdesk.client.net.FrameCounters
import dev.floatdesk.client.net.WindowDestination
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Draws one decoded video of [width] by [height] pixels to a main output and any number of mirrors.
 *
 * One GPU pass keeps aiming decorations and live video in the same compositor layer. The decoder
 * writes into [input]. Every change and every new picture asks for a redraw, and all that come
 * before the next display frame share one.
 *
 * EGL and GL are used only on the compositor's own thread, with the current picture, the outputs
 * and the passes. Settings are volatile and may be set on any thread. [outputLock] is held while
 * outputs are drawn or changed, so that main can alter the shape of a native surface in between
 * ([tryShapeUpdate]). The constructor waits until the thread is ready, or throws.
 */
internal class VideoCompositor(private val width: Int, private val height: Int) : AutoCloseable {
    /** Aspect of the shown source in host pixels, which the video size only approximates. */
    @Volatile var sourceAspect = width.toFloat() / height
    private val thread = HandlerThread("floatdesk-video-gl").also { it.start() }
    private val handler = Handler(thread.looper)
    private val ready = CountDownLatch(1)
    private val outputLock = ReentrantLock()

    // Latch all available sources first, then submit once at the next display frame.
    private val afterDraw = linkedSetOf<() -> Unit>() // GL-thread owned.
    private val redraw =
        CoalescedFrame(
            schedule = { render ->
                handler.post {
                    if (!closed) Choreographer.getInstance().postFrameCallback { render() }
                }
            },
            render = {
                if (!closed)
                    guard {
                        outputLock.withLock { draw() }
                        val callbacks = afterDraw.toList()
                        afterDraw.clear()
                        callbacks.forEach { it() }
                    }
            },
        )

    private fun requestDraw() {
        if (!closed) redraw.request()
    }

    @Volatile private var closed = false
    @Volatile private var failure: Throwable? = null
    @Volatile private var aim = VideoAim()
    @Volatile private var presentation = ScreenPresentation()
    @Volatile private var viewProjection: ViewProjection? = null
    @Volatile private var sharpening = 0f

    private val egl = EglSession()
    /** The main output, and its EGL surface unless the output is invalid. */
    private var target: Surface? = null
    private var window = EGL14.EGL_NO_SURFACE
    private var textureId = 0
    private lateinit var texture: SurfaceTexture
    private val transform = FloatArray(16)
    private var hasFrame = false

    /** Where the decoder draws. */
    lateinit var input: Surface
        private set

    private val windowDetail =
        WindowDetailLayer(
            handler,
            egl,
            ::guard,
            { closed },
            ::requestDraw,
            { afterDraw.add(it) },
            { egl.makeCurrent(window) },
        )
    private lateinit var videoPass: VideoPass
    private lateinit var inkPass: InkPass
    private val keyLabelPass = KeyLabelPass()

    /** Longest side in pixels that an output may have. */
    @Volatile
    var outputLimit: Int = 4096
        private set

    @Volatile private var diagnostics = DetailDiagnostics()
    private val stats = PresentationStats()
    private val debugTick =
        object : Runnable {
            override fun run() {
                if (closed || (!diagnostics.showOverlay && !diagnostics.showResources)) return
                stats.sample(baseFrames, swaps)
                handler.postDelayed(this, 1000)
            }
        }

    private val frameCounterGeneration = nextFrameCounterGeneration.incrementAndGet()
    @Volatile private var baseFrames = 0L
    @Volatile private var swaps = 0L

    fun frameCounters() = FrameCounters(frameCounterGeneration, baseFrames, swaps)

    /**
     * Call [callback] on the GL thread after each new frame of the base video is on the outputs.
     * The app does not need this. `WindowVideoSmoke` and `ThinPanelSmoke` count frames with it.
     */
    fun onBasePresented(callback: () -> Unit) {
        if (!closed) handler.post { basePresented = callback }
    }

    private data class Mirror(
        val value: VideoMirror,
        val egl: EGLSurface,
        var lastDraw: Long = 0L,
        var placeholderLogged: Boolean = false,
    )

    private var mirrors = emptyList<Mirror>()

    private data class DesktopPresentation(val surface: Surface, val mapping: ScreenPresentation)

    @Volatile private var presentedDesktop: DesktopPresentation? = null

    /** When the main output was last drawn, in elapsed milliseconds. */
    @Volatile
    var lastPresentedAt = 0L
        private set

    /** The size that the desktop was last drawn at, or zero since its output was bound. */
    @Volatile
    var outputPixels = 0 to 0
        private set

    private var primaryPixels = 0 to 0
    private var primaryChanges = 0
    private var loggedPixels = 0 to 0
    private var pixelsLoggedAt = 0L

    private var basePresented: (() -> Unit)? = null

    // All state is declared above, because a failed start releases it from here.
    init {
        handler.post {
            try {
                startOnGlThread()
            } catch (error: Throwable) {
                failure = error
            } finally {
                ready.countDown()
            }
        }
        val finished =
            try {
                ready.await(StartupTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (error: InterruptedException) {
                release()
                throw error
            }
        if (!finished) {
            release()
            throw IllegalStateException("video compositor initialization timed out")
        }
        failure?.let {
            close()
            throw IllegalStateException("video compositor initialization failed", it)
        }
    }

    private fun startOnGlThread() {
        egl.open()
        outputLimit = egl.outputLimit()
        textureId = newVideoTexture()
        texture = SurfaceTexture(textureId).also { it.setDefaultBufferSize(width, height) }
        input = Surface(texture)
        texture.setOnFrameAvailableListener(
            {
                if (!closed)
                    guard {
                        texture.updateTexImage()
                        texture.getTransformMatrix(transform)
                        hasFrame = true
                        baseFrames++
                        basePresented?.let { afterDraw.add(it) }
                        requestDraw()
                    }
            },
            handler,
        )
        videoPass = VideoPass(width, height, windowDetail)
        inkPass = InkPass()
        if (diagnostics.showOverlay || diagnostics.showResources)
            handler.postDelayed(debugTick, 1000)
        Log.i("Floatdesk", "live video compositor ready ${width}x$height")
    }

    /** Whether a sharper capture of the focused window is shown or on its way. */
    fun hasWindowDetail() = windowDetail.requested

    fun windowDestination(onReady: () -> Unit): WindowDestination =
        windowDetail.destination(onReady)

    /**
     * Replace all mirrors. One whose surface stays keeps its EGL surface. The others are detached,
     * which has happened when [flushOutputs] returns.
     */
    fun mirrors(values: List<VideoMirror>) {
        if (closed) return
        handler.post {
            outputLock.withLock {
                if (closed) return@withLock
                guard {
                    check(egl.makeCurrent())
                    val previous = mirrors
                    if (values.any { !it.surface.isValid }) {
                        Log.w(
                            "Floatdesk",
                            "video mirror skipped: surface invalid (${values.count { !it.surface.isValid }} of ${values.size})",
                        )
                    }
                    mirrors =
                        values
                            .filter { it.surface.isValid }
                            .map { value ->
                                previous
                                    .firstOrNull {
                                        it.value.surface === value.surface &&
                                            it.egl != EGL14.EGL_NO_SURFACE
                                    }
                                    ?.copy(value = value, lastDraw = 0L)
                                    ?: Mirror(value, createMirrorOutput(value.surface))
                            }
                    previous
                        .filter { old -> mirrors.none { it.egl === old.egl } }
                        .forEach { egl.destroy(it.egl) }
                    requestDraw()
                }
            }
        }
    }

    /** No surface if another producer still holds [surface]. The next [mirrors] tries again. */
    private fun createMirrorOutput(surface: Surface): EGLSurface =
        egl.createOutput(surface).also {
            if (it == EGL14.EGL_NO_SURFACE)
                Log.w("Floatdesk", "video mirror could not attach: its surface is still in use")
        }

    /** Finish queued output detach operations before the XR owner frees a native canvas. */
    fun flushOutputs() {
        if (closed || Looper.myLooper() == handler.looper) return
        val done = CountDownLatch(1)
        if (handler.post { done.countDown() }) done.await(250, TimeUnit.MILLISECONDS)
    }

    /** The mapping of the frame that [surface] shows as main output, or null if it shows none. */
    fun presentedMapping(surface: Surface): ScreenPresentation? =
        presentedDesktop?.takeIf { it.surface === surface }?.mapping

    /**
     * Set the main output. [force] attaches the same surface again. Null detaches it before this
     * returns, so that the caller may free the surface.
     */
    @JvmOverloads
    fun output(surface: Surface?, force: Boolean = false) {
        if (closed) return
        handler.post {
            outputLock.withLock {
                if (
                    closed ||
                        target === surface &&
                            !force &&
                            (surface == null || window != EGL14.EGL_NO_SURFACE)
                )
                    return@withLock
                guard {
                    check(egl.makeCurrent())
                    if (window != EGL14.EGL_NO_SURFACE) egl.destroy(window)
                    window = EGL14.EGL_NO_SURFACE
                    target = surface
                    presentedDesktop = null
                    outputPixels = 0 to 0
                    if (surface != null && surface.isValid) {
                        window = egl.createOutput(surface)
                        check(window != EGL14.EGL_NO_SURFACE) { "could not bind video output" }
                        check(egl.makeCurrent(window))
                        requestDraw()
                    }
                }
            }
        }
        if (surface == null) flushOutputs()
    }

    fun detailDebug(value: DetailDiagnostics) {
        val before = diagnostics
        diagnostics = value
        if (
            !(before.showOverlay || before.showResources) &&
                (value.showOverlay || value.showResources) &&
                !closed
        )
            handler.postDelayed(debugTick, 1000)
        if (!(value.showOverlay || value.showResources)) handler.removeCallbacks(debugTick)
    }

    fun diagnosticSnapshot(): DiagnosticSnapshot =
        DiagnosticSnapshot(
            diagnostics,
            stats.text,
            "Output ${outputPixels.first}x${outputPixels.second} · base ${width}x$height",
        )

    /** Strength from 0 (off) to 1.5. */
    fun sharpen(value: Float) {
        val next = value.takeIf { it.isFinite() }?.coerceIn(0f, 1.5f) ?: 0f
        if (sharpening == next) return
        sharpening = next
        if (!closed) handler.post { if (!closed) guard { requestDraw() } }
    }

    /** Lines and labels over the main output. */
    fun overlay(value: VideoAim) {
        if (aim.sameInk(value)) return
        aim = value
        requestDraw()
    }

    /** Draw again because a mirror's ink has changed. */
    fun invalidateInk() {
        requestDraw()
    }

    /** How the screens of the desktop are laid out in the picture. */
    fun presentation(value: ScreenPresentation) {
        val before = presentation
        if (
            before.spacing == value.spacing &&
                before.sourceBounds == value.sourceBounds &&
                before.rects.contentEquals(value.rects)
        )
            return
        presentation = value
        requestDraw()
    }

    /** The correction for a curved surface seen from the wearer's place, or null for none. */
    fun projection(value: ViewProjection?) {
        if (viewProjection === value) return
        viewProjection = value
        requestDraw()
    }

    private fun guard(block: () -> Unit) {
        try {
            block()
        } catch (error: Exception) {
            Log.e("Floatdesk", "live video compositor failed", error)
        }
    }

    /** Retry on the next frame when EGL is drawing or changing output surfaces. */
    fun tryShapeUpdate(update: () -> Unit): Boolean {
        if (!outputLock.tryLock()) return false
        try {
            if (closed) return false
            update()
            return true
        } finally {
            outputLock.unlock()
        }
    }

    /** The main output, if it can be drawn to. Its owner may invalidate it at any time. */
    private fun mainOutput(): Surface? = target?.takeIf {
        window != EGL14.EGL_NO_SURFACE && it.isValid
    }

    private fun draw() {
        if (mirrors.isEmpty()) {
            mainOutput()?.let {
                if (!egl.isCurrent(window)) check(egl.makeCurrent(window))
                drawOutput(window, it, null)
            }
            return
        }
        try {
            mainOutput()?.let {
                check(egl.makeCurrent(window))
                drawOutput(window, it, null)
            }
            if (hasFrame) mirrors.forEach { drawMirror(it) }
        } finally {
            egl.makeCurrent(if (mainOutput() != null) window else null)
        }
    }

    private fun drawMirror(mirror: Mirror) {
        val value = mirror.value
        if (!value.surface.isValid || mirror.egl == EGL14.EGL_NO_SURFACE) return
        val now = System.nanoTime()
        if (
            mirror.lastDraw != 0L &&
                now - mirror.lastDraw < (value.minFrameIntervalNs?.invoke() ?: 0L)
        )
            return
        val pts = texture.timestamp / 1000
        value.before?.invoke(pts)
        if (value.crop?.invoke()?.empty == true) return
        check(egl.makeCurrent(mirror.egl))
        egl.setPresentationTime(mirror.egl, pts * 1000)
        if (drawOutput(mirror.egl, value.surface, mirror)) {
            mirror.lastDraw = now
            value.presented?.invoke()
        }
    }

    /** Draw into the current [output] of [surface]. False if nothing was shown. */
    private fun drawOutput(output: EGLSurface, surface: Surface, mirror: Mirror?): Boolean {
        if (!surface.isValid) return false
        val started = System.nanoTime()
        val size = egl.size(output)
        val (w, h) = size
        if (mirror == null) logPrimarySize(size)
        // A surface briefly reporting a placeholder size would stretch one pixel over the screen.
        if (w <= 2 || h <= 2) {
            if (mirror != null && !mirror.placeholderLogged) {
                mirror.placeholderLogged = true
                Log.w(
                    "Floatdesk",
                    "video mirror has placeholder output ${w}x$h surface=${System.identityHashCode(surface)}",
                )
            }
            return false
        }
        if (mirror == null) outputPixels = size
        if (!hasFrame) return false
        val mapping = presentation
        videoPass.draw(
            w,
            h,
            textureId,
            transform,
            mirror?.value,
            sourceAspect,
            sharpening,
            viewProjection,
            mapping,
        )
        val ink = mirror?.value?.ink?.invoke() ?: aim
        inkPass.draw(w, h, ink)
        ink.keyLabel?.let { keyLabelPass.draw(it, w, h) }
        check(egl.swap(output)) { "video swap failed" }
        if (mirror == null) {
            lastPresentedAt = SystemClock.elapsedRealtime()
            val previous = presentedDesktop
            if (previous?.surface !== surface || previous.mapping !== mapping)
                presentedDesktop = DesktopPresentation(surface, mapping)
        } else mirror.value.desktopMappingPresented?.invoke(mapping)
        stats.submitted(System.nanoTime() - started)
        swaps++
        return true
    }

    /**
     * Log the size that the desktop is really drawn at, which can differ from the requested one. At
     * most once in [OutputLogMs], but a size that stays is always logged.
     */
    private fun logPrimarySize(size: Pair<Int, Int>) {
        if (primaryPixels != size) {
            primaryPixels = size
            primaryChanges++
        }
        val now = SystemClock.elapsedRealtime()
        if (loggedPixels == size || now - pixelsLoggedAt < OutputLogMs) return
        loggedPixels = size
        pixelsLoggedAt = now
        Log.i(
            "Floatdesk",
            "desktop output ${size.first}x${size.second} base ${width}x$height changes=$primaryChanges",
        )
    }

    /** Release everything and wait up to a second, so that the outputs are free afterwards. */
    override fun close() {
        release()
        if (Thread.currentThread() !== thread) thread.join(1000)
    }

    /**
     * Release everything on the GL thread, without waiting. Startup may still be running there. The
     * release comes after it and also covers what it creates late.
     */
    private fun release() {
        closed = true
        handler.post {
            outputLock.withLock {
                mirrors.forEach { egl.destroy(it.egl) }
                mirrors = emptyList()
                windowDetail.release()
                if (::input.isInitialized) input.release()
                if (::texture.isInitialized) texture.release()
                egl.close(window)
            }
            thread.quitSafely()
        }
    }

    companion object {
        private const val StartupTimeoutMs = 5_000L
        private const val OutputLogMs = 1_000L
        private val nextFrameCounterGeneration = AtomicLong()
    }
}
