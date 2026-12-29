package dev.floatdesk.client.net

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Surface
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.media.*
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.media.VideoCompositor
import dev.floatdesk.client.media.VideoCrop
import dev.floatdesk.client.media.VideoMirror
import dev.floatdesk.client.media.sameInk
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/** Capture/encode/decode once per window; GPU fan-out serves panels and the desktop patch. */
internal class WindowCapturePool
@JvmOverloads
constructor(
    private val connection: DeskConnection,
    private val capture:
        (Long, VideoCompositor, (String) -> Unit, (Long, JSONObject) -> Unit) -> WindowVideo? =
        { id, video, error, frame ->
            connection.captureWindow(id, video, error, frame)
        },
) {
    private val main = Handler(Looper.getMainLooper())
    private val sources = mutableMapOf<Long, Source>()
    private var active = connection.isVideoActive()

    fun setActive(value: Boolean) {
        active = value
        sources.values.forEach { it.stream?.setActive(value) }
    }

    private val capturedBounds = ConcurrentHashMap<Long, DesktopWindow>()
    private val popupBounds = ConcurrentHashMap<Long, List<DesktopWindow>>()

    fun owner(id: Long): Long =
        popupBounds.entries.firstOrNull { (_, rows) -> rows.any { it.id == id } }?.key ?: id

    fun popups(owner: Long): List<DesktopWindow> {
        boundsRevision.intValue
        return popupBounds[owner].orEmpty()
    }

    fun popupGroups(): Map<Long, List<DesktopWindow>> = popupBounds.toMap()

    fun region(id: Long): DesktopWindow? {
        boundsRevision.intValue
        return popupBounds.values.firstNotNullOfOrNull { rows -> rows.firstOrNull { it.id == id } }
    }

    private val boundsRevision = androidx.compose.runtime.mutableIntStateOf(0)

    fun source(id: Long?): DesktopWindow? {
        boundsRevision.intValue
        if (id == null) return null
        val info = connection.workspaceInfo.value
        val live =
            info?.windows?.firstOrNull { it.id == id }
                ?: info?.systemWindows?.firstOrNull { it.id == id }
                ?: popupBounds.values.firstNotNullOfOrNull { rows ->
                    rows.firstOrNull { it.id == id }
                }
                ?: return null
        return capturedBounds[id] ?: live
    }

    private val EmptyWindowCrop = VideoCrop(0f, 0f, 0f, 0f, 1f)

    internal data class PresentedFrame(val pts: Long, val source: DesktopWindow)

    private class Member(
        var mirror: VideoMirror,
        val ready: () -> Unit,
        val error: (String) -> Unit,
        val output: WindowDestination? = null,
        val regionId: Long? = null,
        val previewBounds: DesktopWindow? = null,
        val expectedRegionSize: Pair<Int, Int>? = null,
    ) {
        var crop: VideoCrop? = null
        var candidateFrame: PresentedFrame? = null
        @Volatile var presentedFrame: PresentedFrame? = null
        @Volatile var ink = VideoAim()
        val shown = AtomicBoolean()
        var missLogged = false
        var layoutMissLogged = false
        var cropMatchedLogged = false
    }

    private data class CaptureLayout(
        val meta: JSONObject,
        val owner: DesktopWindow,
        val regions: List<DesktopWindow>,
    )

    private inner class Source(val id: Long) {
        val members = ConcurrentHashMap<Any, Member>()
        val frames = java.util.concurrent.ConcurrentSkipListMap<Long, CaptureLayout>()
        private var drawnOwner: DesktopWindow? = null
        private var drawnRegions: List<DesktopWindow>? = null

        private fun publishDrawnLayout(layout: CaptureLayout) {
            if (drawnOwner == layout.owner && drawnRegions == layout.regions) return
            drawnOwner = layout.owner
            drawnRegions = layout.regions
            main.post {
                if (!retired) {
                    capturedBounds[id] = layout.owner
                    popupBounds[id] = layout.regions
                    boundsRevision.intValue++
                }
            }
        }

        val info = source(id)
        val width = info?.width ?: 1280
        val height = info?.height ?: 800
        val size = WindowCaptureFormat.size(width, height)
        /** Size of [video]. Written on main, compared on the stream's thread. */
        @Volatile private var compositorSize = size
        /** Used on main. While [replacing] this is the old compositor, which is being closed. */
        var video = VideoCompositor(size.first, size.second)
        @Volatile private var encodedSize = size
        var stream: WindowVideo? = null
        @Volatile
        var retired = false
            private set

        /** Set from the first frame of a new size until the compositor has that size. */
        private val rebuilding = AtomicBoolean()
        /** On main: a rebuild has taken over closing [video]. Stays set if there is no new one. */
        private var replacing = false

        fun tryShapeUpdate(update: () -> Unit) = !replacing && video.tryShapeUpdate(update)

        fun retire() {
            if (retired) return
            retired = true
            if (sources[id] === this) {
                sources.remove(id)
                capturedBounds.remove(id)
                popupBounds.remove(id)
            }
            stream?.stop()
            video.mirrors(emptyList())
            video.flushOutputs()
            if (!replacing) BackgroundRelease.close(AutoCloseable { close() })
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

        private fun onFrame(pts: Long, meta: JSONObject) {
            val x = meta.optInt("sourceX", info?.x ?: 0)
            val y = meta.optInt("sourceY", info?.y ?: 0)
            val sw = meta.optInt("sourceWidth", width)
            val sh = meta.optInt("sourceHeight", height)
            val owner =
                DesktopWindow(
                    id,
                    meta.optInt("ownerX", x),
                    meta.optInt("ownerY", y),
                    meta.optInt("ownerWidth", sw),
                    meta.optInt("ownerHeight", sh),
                )
            val rows = meta.optJSONArray("popups")
            val regions =
                if (rows == null) emptyList()
                else
                    (0 until rows.length()).map { i ->
                        val p = rows.getJSONObject(i)
                        DesktopWindow(
                            p.getLong("id"),
                            p.getInt("x"),
                            p.getInt("y"),
                            p.getInt("width"),
                            p.getInt("height"),
                            transientFor = p.optLong("transient_for").takeIf { it > 0 },
                            detached = p.optBoolean("detached"),
                        )
                    }
            frames[pts] = CaptureLayout(meta, owner, regions)
            while (frames.size > 64) frames.pollFirstEntry()
            val next = meta.getInt("width") to meta.getInt("height")
            if (next != encodedSize) {
                encodedSize = next
                members.values.forEach { it.output?.size?.invoke(next.first, next.second) }
            }
            rebuildIfNeeded()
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

        private fun openStream() {
            stream = capture(id, video, ::fail, ::onFrame)
            stream?.setActive(active)
        }

        /**
         * Replace the compositor by one of the encoded size. An output accepts one producer at a
         * time, so the old stream and compositor must be gone before the new one attaches. That can
         * take seconds and happens on a thread of its own. Main only starts it and installs the
         * result. Until then panes keep their last picture and [update] does nothing.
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
                android.util.Log.w(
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
            android.util.Log.i(
                "Floatdesk",
                "window compositor rebuilt capture=$id size=${size.first}x${size.second}",
            )
            rebuilding.set(false)
            rebuildIfNeeded()
        }

        init {
            if (id == 0L) {
                val (w, h) = size
                val c = video.input.lockCanvas(null)
                c.drawColor(Color.rgb(30, 38, 48))
                val paint =
                    android.graphics.Paint().also {
                        it.color = Color.rgb(90, 110, 130)
                        it.strokeWidth = 3f
                    }
                c.drawLine(w * .4f, h * .5f, w * .6f, h * .5f, paint)
                c.drawLine(w * .5f, h * .4f, w * .5f, h * .6f, paint)
                video.input.unlockCanvasAndPost(c)
            } else openStream()
        }

        fun outputSize() = encodedSize

        fun update() {
            if (retired || replacing) return
            val compositor = video
            compositor.mirrors(
                members.values.map { member ->
                    member.mirror.copy(
                        before = { pts ->
                            val output = member.output
                            member.candidateFrame = null
                            val layout = frames[pts]
                            val meta = layout?.meta
                            if (output == null) member.crop = EmptyWindowCrop
                            if (
                                layout == null &&
                                    member.regionId != null &&
                                    !member.layoutMissLogged
                            ) {
                                member.layoutMissLogged = true
                                android.util.Log.w(
                                    "Floatdesk",
                                    "child crop has no frame metadata capture=$id region=${member.regionId} pts=$pts known=${frames.firstEntry()?.key}..${frames.lastEntry()?.key}",
                                )
                            }
                            if (layout != null && meta != null) {
                                // Compose sizes child panes for the frame the compositor can crop.
                                publishDrawnLayout(layout)
                                val x = meta.optInt("sourceX", info?.x ?: 0)
                                val y = meta.optInt("sourceY", info?.y ?: 0)
                                val sw = meta.optInt("sourceWidth", width)
                                val sh = meta.optInt("sourceHeight", height)
                                val region =
                                    if (member.regionId == null)
                                        layout.owner.takeIf {
                                            member.previewBounds == null ||
                                                member.previewBounds == it
                                        }
                                    else
                                        layout.regions.firstOrNull {
                                            it.id == member.regionId &&
                                                (member.expectedRegionSize == null ||
                                                    member.expectedRegionSize ==
                                                        (it.width to it.height))
                                        }
                                if (
                                    region == null && member.regionId != null && !member.missLogged
                                ) {
                                    member.missLogged = true
                                    android.util.Log.w(
                                        "Floatdesk",
                                        "child crop missing capture=$id region=${member.regionId} expected=${member.expectedRegionSize} available=${layout.regions.map{"${it.id}:${it.width}x${it.height}"}}",
                                    )
                                }
                                if (
                                    region != null &&
                                        member.regionId != null &&
                                        !member.cropMatchedLogged
                                ) {
                                    member.cropMatchedLogged = true
                                    android.util.Log.i(
                                        "Floatdesk",
                                        "child crop matched capture=$id region=${member.regionId} extent=${region.width}x${region.height} surface=${System.identityHashCode(member.mirror.surface)}",
                                    )
                                }
                                if (region != null)
                                    member.candidateFrame = PresentedFrame(pts, region)
                                member.crop =
                                    if (output != null) null
                                    else
                                        (region?.let {
                                            VideoCrop(
                                                (it.x - x).toFloat() / sw,
                                                (it.y - y).toFloat() / sh,
                                                (it.x + it.width - x).toFloat() / sw,
                                                (it.y + it.height - y).toFloat() / sh,
                                                it.width.toFloat() / it.height,
                                            )
                                        } ?: EmptyWindowCrop)
                            }
                            if (meta != null)
                                compositor.sourceAspect =
                                    meta.optInt("sourceWidth", width).toFloat() /
                                        meta.optInt("sourceHeight", height).coerceAtLeast(1)
                            if (output != null && meta != null) {
                                val b = connection.workspaceInfo.value?.bounds()
                                if (b != null) {
                                    val x = meta.optInt("sourceX", info?.x ?: 0)
                                    val y = meta.optInt("sourceY", info?.y ?: 0)
                                    val sw = meta.optInt("sourceWidth", width)
                                    val sh = meta.optInt("sourceHeight", height)
                                    output.frame(
                                        pts,
                                        FocusRect(
                                            (x - b[0]).toFloat() / b[2],
                                            (y - b[1]).toFloat() / b[3],
                                            (x + sw - b[0]).toFloat() / b[2],
                                            (y + sh - b[1]).toFloat() / b[3],
                                        ),
                                    )
                                    val masks = meta.optJSONArray("occluders")
                                    output.mask(
                                        pts,
                                        if (masks == null) floatArrayOf()
                                        else
                                            FloatArray(minOf(16, masks.length()) * 4) { i ->
                                                val r = masks.getJSONArray(i / 4)
                                                when (i % 4) {
                                                    0 -> (r.getInt(0) - b[0]).toFloat() / b[2]
                                                    1 -> (r.getInt(1) - b[1]).toFloat() / b[3]
                                                    2 ->
                                                        (r.getInt(0) + r.getInt(2) - b[0])
                                                            .toFloat() / b[2]
                                                    else ->
                                                        (r.getInt(1) + r.getInt(3) - b[1])
                                                            .toFloat() / b[3]
                                                }
                                            },
                                    )
                                }
                            }
                        },
                        ink = { member.ink },
                        crop = { member.crop },
                        presented = {
                            member.presentedFrame = member.candidateFrame
                            if (
                                (member.regionId == null ||
                                    member.crop?.let { it.right > it.left && it.bottom > it.top } ==
                                        true) && member.shown.compareAndSet(false, true)
                            )
                                main.post {
                                    if (!retired && member in members.values) member.ready()
                                }
                        },
                    )
                }
            )
        }

        fun close() {
            stream?.close()
            video.close()
        }
    }

    internal class Lease(
        private val shapeAction: ((() -> Unit) -> Boolean),
        private val updateAction: (Float, Float, Boolean, Float, Pair<Float, Float>?) -> Unit,
        private val closeAction: () -> Unit,
        private val overlayAction: (VideoAim) -> Unit,
        private val lastFrame: () -> PresentedFrame?,
    ) : AutoCloseable {
        private var closed = false

        fun tryShapeUpdate(update: () -> Unit) = !closed && shapeAction(update)

        fun presentedFrame() = lastFrame()

        fun overlay(value: VideoAim) {
            if (!closed) overlayAction(value)
        }

        fun update(
            padX: Float,
            padY: Float,
            pinned: Boolean,
            aspect: Float,
            aperture: Pair<Float, Float>? = null,
        ) {
            if (!closed) updateAction(padX, padY, pinned, aspect, aperture)
        }

        override fun close() {
            if (!closed) {
                closed = true
                closeAction()
            }
        }
    }

    @JvmOverloads
    fun attach(
        id: Long,
        surface: Surface,
        onReady: () -> Unit,
        onError: (String) -> Unit,
        output: WindowDestination? = null,
        regionId: Long? = null,
        previewBounds: DesktopWindow? = null,
        transparentFit: Boolean = false,
        aperture: Pair<Float, Float>? = null,
        expectedRegionSize: Pair<Int, Int>? = null,
    ): Lease {
        val source = sources.getOrPut(id) { Source(id) }
        val key = Any()
        source.outputSize().let { output?.size?.invoke(it.first, it.second) }
        val member =
            Member(
                VideoMirror(
                    surface,
                    aspect = if (aperture == null) 0f else 1f,
                    transparentFit = transparentFit,
                    aperture = aperture,
                ),
                onReady,
                onError,
                output,
                regionId,
                previewBounds,
                expectedRegionSize,
            )
        source.members[key] = member
        source.update()
        return Lease(
            source::tryShapeUpdate,
            { x, y, pin, aspect, aperture ->
                val prior = member.mirror
                if (
                    kotlin.math.abs(prior.padX - x) > .0001f ||
                        kotlin.math.abs(prior.padY - y) > .0001f ||
                        prior.pinned != pin ||
                        kotlin.math.abs(prior.aspect - aspect) > .0001f ||
                        prior.aperture != aperture
                ) {
                    member.mirror =
                        prior.copy(
                            padX = x,
                            padY = y,
                            pinned = pin,
                            aspect = aspect,
                            aperture = aperture,
                        )
                    source.update()
                }
            },
            {
                source.members.remove(key)
                output?.clear?.invoke()
                if (source.members.isEmpty()) source.retire()
                else if (!source.retired) {
                    source.update()
                    source.video.flushOutputs()
                }
            },
            { value ->
                if (!member.ink.sameInk(value)) {
                    member.ink = value
                    source.video.invalidateInk()
                }
            },
            { member.presentedFrame },
        )
    }
}
