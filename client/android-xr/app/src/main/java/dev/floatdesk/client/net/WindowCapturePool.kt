package dev.floatdesk.client.net

import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.compose.runtime.mutableIntStateOf
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.media.VideoCompositor
import dev.floatdesk.client.media.VideoMirror
import dev.floatdesk.client.media.sameInk
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import org.json.JSONObject

/**
 * Captures, encodes and decodes each window once, however many panes show it; the GPU copies it to
 * all of them and to the desktop patch. Used on main.
 *
 * A capture also contains the window's popups, and its frames say where they are. The pool passes
 * that on: [source], [region] and [popups] describe the frame that is drawn, not the newest report
 * of the host, so that a pane has the size of the picture in it. Reading them in a composition
 * subscribes to changes.
 */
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
    /** The running captures by window ID. */
    private val sources = mutableMapOf<Long, WindowCaptureSource>()
    private var active = connection.isVideoActive()

    /** Bounds of each captured window, and of its popups, in the frame that is drawn. */
    private val capturedBounds = ConcurrentHashMap<Long, DesktopWindow>()
    private val popupBounds = ConcurrentHashMap<Long, List<DesktopWindow>>()
    /** Tells compositions that one of the maps has changed. */
    private val boundsRevision = mutableIntStateOf(0)

    /** Pause or resume all streams. */
    fun setActive(value: Boolean) {
        active = value
        sources.values.forEach { it.setActive(value) }
    }

    /** The window whose capture contains [id], or [id] itself. */
    fun owner(id: Long): Long =
        popupBounds.entries.firstOrNull { (_, rows) -> rows.any { it.id == id } }?.key ?: id

    fun popups(owner: Long): List<DesktopWindow> {
        boundsRevision.intValue
        return popupBounds[owner].orEmpty()
    }

    /** All popups by the ID of the window that owns them. */
    fun popupGroups(): Map<Long, List<DesktopWindow>> = popupBounds.toMap()

    /** The popup [id] of any captured window. */
    fun region(id: Long): DesktopWindow? {
        boundsRevision.intValue
        return popupBounds.values.firstNotNullOfOrNull { rows -> rows.firstOrNull { it.id == id } }
    }

    /**
     * A window, panel or popup that the host still reports, with the bounds in its drawn frame if
     * it is captured.
     */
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

    /** The frame that a pane shows: its presentation time and the bounds of what is in it. */
    internal data class PresentedFrame(
        val pts: Long,
        val source: DesktopWindow,
        /** What a popup sheet showed of the frame, the lowest first, and the area it stood for. */
        val popups: List<DesktopWindow> = emptyList(),
        val sheet: PopupSheetArea? = null,
    )

    /** The right of one pane to show a capture. After [close] all calls do nothing. */
    internal class Lease(
        private val shapeAction: ((() -> Unit) -> Boolean),
        private val updateAction: (Float, Float, Boolean, Float, Pair<Float, Float>?) -> Unit,
        private val closeAction: () -> Unit,
        private val overlayAction: (VideoAim) -> Unit,
        private val lastFrame: () -> PresentedFrame?,
        private val sheetAction: (PopupSheetArea) -> Unit = {},
    ) : AutoCloseable {
        private var closed = false

        /** Run [update] while the compositor is not drawing. False if it is, or is replaced. */
        fun tryShapeUpdate(update: () -> Unit) = !closed && shapeAction(update)

        fun presentedFrame() = lastFrame()

        /** Lines drawn over this pane only. */
        fun overlay(value: VideoAim) {
            if (!closed) overlayAction(value)
        }

        /** The part of the desktop that a popup sheet stands for, from its next frame on. */
        fun sheet(area: PopupSheetArea) {
            if (!closed) sheetAction(area)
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

    /**
     * Show window [id] on [surface]. The other arguments are explained in [WindowCaptureMember] and
     * [VideoMirror]. The surface may be freed when the lease has been closed.
     */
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
        sheet: PopupSheetArea? = null,
    ): Lease {
        val source = sources.getOrPut(id) { open(id, menus = sheet?.withOwner == true) }
        val key = Any()
        source.encodedSize.let { output?.size?.invoke(it.first, it.second) }
        val member =
            WindowCaptureMember(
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
                sheet,
            )
        source.members[key] = member
        source.update()
        return Lease(
            source::tryShapeUpdate,
            { x, y, pin, aspect, aperture ->
                val prior = member.mirror
                if (
                    abs(prior.padX - x) > .0001f ||
                        abs(prior.padY - y) > .0001f ||
                        prior.pinned != pin ||
                        abs(prior.aspect - aspect) > .0001f ||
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
            { area ->
                if (member.sheet != area) {
                    member.sheet = area
                    source.update()
                }
            },
        )
    }

    private fun open(id: Long, menus: Boolean) =
        WindowCaptureSource(
            id,
            source(id),
            main,
            capture,
            { active },
            menus,
            { connection.workspaceInfo.value?.bounds() },
            laidOut = { layout ->
                capturedBounds[id] = layout.owner
                popupBounds[id] = layout.regions
                boundsRevision.intValue++
            },
            ended = { source ->
                if (sources[id] === source) {
                    sources.remove(id)
                    capturedBounds.remove(id)
                    popupBounds.remove(id)
                }
            },
        )
}
