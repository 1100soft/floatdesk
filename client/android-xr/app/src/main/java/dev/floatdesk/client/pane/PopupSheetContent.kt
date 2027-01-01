// The native side of a popup sheet: preparing its surface, and publishing and aiming at its menus.
package dev.floatdesk.client.pane

import android.util.Log
import androidx.compose.runtime.withFrameNanos
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.PopupSheetArea
import dev.floatdesk.client.net.WindowCapturePool
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.SubmittedPane
import dev.floatdesk.client.workspace.ViewLayers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Follows the frames of one sheet. Every menu is published as a pane of its own, so that aiming,
 * the mouse map and the openings in the desktop work as for separate surfaces. The touch layer
 * covers only the menus.
 */
internal class PopupSheetContent(
    private val request: PaneRequest,
    private val state: PopupSheetState,
) {
    private val resources = request.resources

    /** What the published panes and the touch layer were made from. */
    private var published: List<Any?>? = null
    private var aimed: List<Any?>? = null

    /** Publish the menus of [frame], or nothing while the sheet is hidden. */
    fun publish(frame: WindowCapturePool.PresentedFrame?, visible: Boolean) {
        val sheet = resources.rendered
        val area = frame?.sheet
        if (!visible || sheet == null || area == null) {
            published = null
            withdrawPane(request)
            return
        }
        val attached = resources.attached
        val made = listOf(sheet.identity(), attached?.identity(), area, frame.popups)
        if (made != published) {
            published = made
            state.presentedArea = area
            state.presented =
                frame.popups.mapNotNull { popup(sheet, attached, area, it, sheet.id, frame.pts) }
        }
        request.submittedSurfaces.update(resources, state.presented)
    }

    private fun popup(
        sheet: MagnifiedWindow,
        attached: MagnifiedWindow?,
        area: PopupSheetArea,
        window: DesktopWindow,
        captureId: Long,
        pts: Long,
    ): SubmittedPane? {
        val owner = state.withOwner && window.id == captureId
        return SubmittedPane(
            state.popupKey(captureId, window.id),
            captureId,
            window.id.takeUnless { owner },
            resources.surfaceGeneration,
            popupOnSheet(sheet, area, window) ?: return null,
            FocusRect(
                window.x.toFloat(),
                window.y.toFloat(),
                window.x.toFloat() + window.width,
                window.y.toFloat() + window.height,
            ),
            pts,
            attached = attached?.let { popupOnSheet(it, area, window) },
            continues = state.continuedKey(captureId, window.id),
        )
    }

    /** Lay the touch layer over the menus of [frame]. */
    fun updateInput(frame: WindowCapturePool.PresentedFrame?) {
        val area = frame?.sheet ?: return
        val aperture = resources.retainedFrame?.canvasAperture ?: return
        val mesh = aperture.mesh ?: return
        val input = resources.curvedInput ?: return
        if (frame.popups.isEmpty()) return
        // The mesh is new in every frame, but on a sheet it always shows the same crop.
        val made = listOf(aperture.width, aperture.height, area, frame.popups)
        if (made == aimed) return
        aimed = made
        NativeJournal.record(
            resources.tag(),
            "collider-geometry",
            "target=collider popups=${frame.popups.map { it.id }}",
        )
        input.updateAreas(mesh, frame.popups.map { popupInputArea(aperture, area, it) })
    }

    /** A pane compares its arrays by identity. So does this, without comparing everything else. */
    private fun MagnifiedWindow.identity() = System.identityHashCode(this)
}

/** Take back what a hidden pane has published, which for a popup sheet is every menu on it. */
internal fun withdrawPane(request: PaneRequest) {
    request.submittedSurfaces.withdraw(request.resources)
    request.sheet?.presented = emptyList()
    request.sheet?.presentedArea = null
}

/**
 * Create the surface and the touch layer of a sheet while no menu is open.
 *
 * The renderer has rejected new touch layers only while the workspace was in use, and never in the
 * first seconds (`docs/xr-crash-routes.md`). A menu that opens later finds everything there.
 */
internal suspend fun preparePopupSheet(request: PaneRequest, live: PaneLive) {
    val resources = request.resources
    val connection = request.connection
    if (resources.entity != null) return
    while (connection.thermalPaused.value) delay(100)
    var viewer = request.viewer.get()
    while (viewer == null) {
        withFrameNanos {}
        viewer = request.viewer.get()
    }
    val fit = PaneFit(request, live, viewer)
    val lease = PanePresentationLease(resources, connection)
    try {
        lease.acquire()
        val requested =
            fit.requestPlacement(
                popupSheetPlaceholder(viewer, request.units(), ViewLayers.ShellDistanceM)
            )
        val canvas = paneCanvas(request, fit, requested, childAperture = true, keepGeometry = false)
        createPaneSurface(request, live, canvas)
        val entity = checkNotNull(resources.entity)
        val frame = initialPaneFrame(request, fit, requested, canvas)
        placePaneSurface(request, live, canvas, frame, entity, reused = false)
        attachPaneInput(request, canvas, frame, entity)
        Log.i("Floatdesk", "popup sheet ready key=${request.topologyKey}")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The first menu then creates the surface itself.
        resources.close()
        live.error(e.message ?: "Popup sheet unavailable")
    } finally {
        lease.settle("prepared")
    }
}
