package dev.floatdesk.client.net

import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.util.Log
import dev.floatdesk.client.media.VideoCompositor
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * The capture of one window: a stream from the host, a decoder and a compositor, shared by all
 * [members] that show the window. ID 0 is a drawn placeholder without a stream.
 *
 * It lives from the first member to the last, or to the first error. Everything runs on main except
 * [onFrame], which the stream's thread calls, and the callbacks of the compositor.
 */
internal class WindowCaptureSource(
    val id: Long,
    /** The window as last reported by the host. */
    info: DesktopWindow?,
    private val main: Handler,
    private val capture:
        (Long, VideoCompositor, (String) -> Unit, (Long, JSONObject) -> Unit) -> WindowVideo?,
    private val active: () -> Boolean,
    /** Whether a popup sheet shows [id], a menu, and its submenus in the same frames. */
    menus: Boolean,
    /** Left, top, width and height of the desktop in host pixels. */
    private val desktopBounds: () -> IntArray?,
    /** Called on main when the layout of the drawn frames has changed. */
    private val laidOut: (WindowCaptureLayout) -> Unit,
    /** Called on main when this capture has ended and may be replaced. */
    private val ended: (WindowCaptureSource) -> Unit,
) {
    val members = ConcurrentHashMap<Any, WindowCaptureMember>()
    /** Layouts of the frames that are being decoded, by presentation time. */
    private val frames = ConcurrentSkipListMap<Long, WindowCaptureLayout>()
    private var drawnOwner: DesktopWindow? = null
    private var drawnRegions: List<DesktopWindow>? = null

    /** What a frame shows if its header does not say it. */
    private val window = info ?: DesktopWindow(id, 0, 0, 1280, 800)
    private val size =
        if (menus) WindowCaptureFormat.menuSize(window.width, window.height)
        else WindowCaptureFormat.size(window.width, window.height)
    /** Size of [video]. Written on main, compared on the stream's thread. */
    @Volatile private var compositorSize = size
    /** Used on main. While [replacing] this is the old compositor, which is being closed. */
    var video = VideoCompositor(size.first, size.second)
        private set

    /** Size in pixels of the frames that arrive. */
    @Volatile
    var encodedSize = size
        private set

    private var stream: WindowVideo? = null
    @Volatile
    var retired = false
        private set

    /** Set from the first frame of a new size until the compositor has that size. */
    private val rebuilding = AtomicBoolean()
    /** On main: a rebuild has taken over closing [video]. Stays set if there is no new one. */
    private var replacing = false

    init {
        if (id == 0L) drawPlaceholder() else openStream()
    }

    fun tryShapeUpdate(update: () -> Unit) = !replacing && video.tryShapeUpdate(update)

    fun setActive(value: Boolean) {
        stream?.setActive(value)
    }

    /**
     * End the capture. Returns when its outputs are detached, so that their owners may free them.
     * The rest is released in the background.
     */
    fun retire() {
        if (retired) return
        retired = true
        ended(this)
        stream?.stop()
        video.mirrors(emptyList())
        video.flushOutputs()
        if (!replacing) BackgroundRelease.close(AutoCloseable { close() })
    }

    private fun close() {
        stream?.close()
        video.close()
    }

    private fun fail(message: String) {
        main.post {
            if (!retired) {
                retire()
                members.values.forEach {
                    it.output?.clear?.invoke()
                    it.error(message)
                }
            }
        }
    }

    private fun drawPlaceholder() {
        val (w, h) = size
        val canvas = video.input.lockCanvas(null)
        canvas.drawColor(Color.rgb(30, 38, 48))
        val paint =
            Paint().also {
                it.color = Color.rgb(90, 110, 130)
                it.strokeWidth = 3f
            }
        canvas.drawLine(w * .4f, h * .5f, w * .6f, h * .5f, paint)
        canvas.drawLine(w * .5f, h * .4f, w * .5f, h * .6f, paint)
        video.input.unlockCanvasAndPost(canvas)
    }

    private fun openStream() {
        stream = capture(id, video, ::fail, ::onFrame)
        stream?.setActive(active())
    }

    private fun onFrame(pts: Long, meta: JSONObject) {
        frames[pts] = WindowCaptureLayout.parse(id, window, meta)
        while (frames.size > MaxWaiting) frames.pollFirstEntry()
        val next = meta.getInt("width") to meta.getInt("height")
        if (next != encodedSize) {
            encodedSize = next
            members.values.forEach { it.output?.size?.invoke(next.first, next.second) }
        }
        rebuildIfNeeded()
    }

    /** Give the compositor the outputs of the current members. */
    fun update() {
        if (retired || replacing) return
        val compositor = video
        compositor.mirrors(
            members.values.map { member ->
                member.mirror.copy(
                    before = { pts -> prepare(member, compositor, pts) },
                    ink = { member.ink },
                    crop = { member.crop },
                    tiles = member.sheet?.let { { member.tiles } },
                    presented = {
                        if (member.presented())
                            main.post { if (!retired && member in members.values) member.ready() }
                    },
                )
            }
        )
    }

    /** On the GL thread, before the frame with presentation time [pts] is drawn for [member]. */
    private fun prepare(member: WindowCaptureMember, compositor: VideoCompositor, pts: Long) {
        val layout = frames[pts]
        // Compose sizes child panes for the frame the compositor can crop.
        if (layout != null) publishDrawnLayout(layout)
        member.prepare(id, pts, layout) {
            "${frames.firstEntry()?.key}..${frames.lastEntry()?.key}"
        }
        if (layout == null) return
        compositor.sourceAspect = layout.aspect
        val output = member.output ?: return
        val desktop = desktopBounds() ?: return
        output.frame(pts, layout.onDesktop(desktop))
        output.mask(pts, layout.masks(desktop))
    }

    private fun publishDrawnLayout(layout: WindowCaptureLayout) {
        if (drawnOwner == layout.owner && drawnRegions == layout.regions) return
        drawnOwner = layout.owner
        drawnRegions = layout.regions
        main.post { if (!retired) laidOut(layout) }
    }

    private fun needsRebuild() =
        WindowCaptureFormat.compositorNeedsRebuild(
            compositorSize.first,
            compositorSize.second,
            encodedSize.first,
            encodedSize.second,
        )

    /** Called for each frame, and again after a rebuild in case the size changed meanwhile. */
    private fun rebuildIfNeeded() {
        if (needsRebuild() && rebuilding.compareAndSet(false, true)) main.post { rebuild() }
    }

    /**
     * Replace the compositor by one of the encoded size. An output accepts one producer at a time,
     * so the old stream and compositor must be gone before the new one attaches. That can take
     * seconds and happens on a thread of its own. Main only starts it and installs the result.
     * Until then panes keep their last picture and [update] does nothing.
     */
    private fun rebuild() {
        if (retired) return
        if (!needsRebuild()) {
            rebuilding.set(false)
            return
        }
        replacing = true
        val oldStream = stream
        val oldVideo = video
        stream = null
        oldStream?.stop()
        oldVideo.mirrors(emptyList())
        Thread({ replaceCompositor(oldStream, oldVideo) }, "floatdesk-window-rebuild").start()
    }

    private fun replaceCompositor(oldStream: WindowVideo?, oldVideo: VideoCompositor) {
        try {
            oldStream?.close()
            // Before closing, because a closed compositor no longer lets a lease wait for this.
            oldVideo.flushOutputs()
            oldVideo.close()
            if (retired) return
            val size = encodedSize
            val replacement = VideoCompositor(size.first, size.second)
            main.post { install(replacement, size) }
        } catch (error: Exception) {
            Log.w(
                "Floatdesk",
                "window compositor rebuild failed capture=$id",
                error,
            )
            fail(error.message ?: "Window magnification stopped")
        }
    }

    private fun install(replacement: VideoCompositor, size: Pair<Int, Int>) {
        if (retired) {
            BackgroundRelease.close(replacement)
            return
        }
        video = replacement
        compositorSize = size
        replacing = false
        frames.clear()
        openStream()
        update()
        Log.i(
            "Floatdesk",
            "window compositor rebuilt capture=$id size=${size.first}x${size.second}",
        )
        rebuilding.set(false)
        rebuildIfNeeded()
    }

    private companion object {
        /** Layouts kept for frames that are still being decoded. */
        const val MaxWaiting = 64
    }
}
