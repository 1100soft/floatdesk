package dev.floatdesk.client.net

import android.util.Log
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.media.VideoCrop
import dev.floatdesk.client.media.VideoMirror
import dev.floatdesk.client.media.VideoTile
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One place where a capture is shown: a pane with the window or with one of its popups, or the
 * desktop with the window as a sharper patch ([output]).
 *
 * [mirror] and the callbacks belong to main. The crop and the frame are chosen on the compositor's
 * GL thread for each frame, from the layout that arrived with it. A pane therefore never shows a
 * picture with the layout of another frame.
 */
internal class WindowCaptureMember(
    var mirror: VideoMirror,
    /** Called once on main, when the first picture is shown. */
    val ready: () -> Unit,
    /** Called on main when the capture has ended by itself. */
    val error: (String) -> Unit,
    val output: WindowDestination? = null,
    /** The popup or child window to show, or null for the window itself. */
    private val regionId: Long? = null,
    /** If set, only frames are shown in which the window has exactly these bounds. */
    private val previewBounds: DesktopWindow? = null,
    /** If set, only frames are shown in which the region has this width and height. */
    private val expectedRegionSize: Pair<Int, Int>? = null,
    /** If set, the menus of the capture are shown together on a popup sheet for this area. */
    @Volatile var sheet: PopupSheetArea? = null,
) {
    /** Part of the frame that is being drawn. Null shows all of it. */
    var crop: VideoCrop? = null
        private set

    /** The menus on a popup sheet in the frame that is being drawn. */
    var tiles: List<VideoTile> = emptyList()
        private set

    private var candidate: WindowCapturePool.PresentedFrame? = null

    /** The frame that the pane shows, or null before the first one. */
    @Volatile
    var presentedFrame: WindowCapturePool.PresentedFrame? = null
        private set

    @Volatile var ink = VideoAim()
    private val shown = AtomicBoolean()
    private var missLogged = false
    private var layoutMissLogged = false
    private var cropMatchedLogged = false

    /**
     * Choose what to show of the frame with presentation time [pts]. [layout] is null if its header
     * is not known, and [known] then describes which ones are.
     */
    fun prepare(capture: Long, pts: Long, layout: WindowCaptureLayout?, known: () -> String) {
        candidate = null
        if (output == null) crop = EmptyWindowCrop
        if (layout == null) {
            if (regionId != null && !layoutMissLogged) {
                layoutMissLogged = true
                Log.w(
                    "Floatdesk",
                    "child crop has no frame metadata capture=$capture region=$regionId pts=$pts known=${known()}",
                )
            }
            return
        }
        sheet?.let {
            prepareSheet(it, pts, layout)
            return
        }
        val region = region(layout)
        if (regionId != null) logRegion(capture, region, layout)
        if (region != null) candidate = WindowCapturePool.PresentedFrame(pts, region)
        crop = if (output != null) null else region?.let(layout::crop) ?: EmptyWindowCrop
    }

    /** Without a menu in the frame nothing is drawn, as for a region that is missing. */
    private fun prepareSheet(area: PopupSheetArea, pts: Long, layout: WindowCaptureLayout) {
        val popups = area.shown(layout)
        tiles = area.tiles(popups, layout)
        crop = EmptyWindowCrop.takeIf { popups.isEmpty() }
        candidate = WindowCapturePool.PresentedFrame(pts, layout.owner, popups, area)
    }

    private fun region(layout: WindowCaptureLayout): DesktopWindow? =
        if (regionId == null) layout.owner.takeIf { previewBounds?.sameBounds(it) != false }
        else
            layout.regions.firstOrNull {
                it.id == regionId &&
                    (expectedRegionSize == null || expectedRegionSize == (it.width to it.height))
            }

    private fun logRegion(capture: Long, region: DesktopWindow?, layout: WindowCaptureLayout) {
        if (region == null && !missLogged) {
            missLogged = true
            Log.w(
                "Floatdesk",
                "child crop missing capture=$capture region=$regionId expected=$expectedRegionSize available=${layout.regions.map{"${it.id}:${it.width}x${it.height}"}}",
            )
        }
        if (region != null && !cropMatchedLogged) {
            cropMatchedLogged = true
            Log.i(
                "Floatdesk",
                "child crop matched capture=$capture region=$regionId extent=${region.width}x${region.height} surface=${System.identityHashCode(mirror.surface)}",
            )
        }
    }

    /** The prepared frame is on the display. True for the first one that shows a picture. */
    fun presented(): Boolean {
        presentedFrame = candidate
        return (regionId == null || crop?.empty == false) && shown.compareAndSet(false, true)
    }
}
