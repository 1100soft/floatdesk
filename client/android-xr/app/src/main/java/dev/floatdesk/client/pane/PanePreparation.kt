// Creating the surface of a pane before there is anything to show on it.
package dev.floatdesk.client.pane

import android.util.Log
import androidx.compose.runtime.withFrameNanos
import dev.floatdesk.client.workspace.ViewLayers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Create the surface and the touch layer of a popup sheet without a menu, or of a place for a
 * magnifier that is empty.
 *
 * The renderer has rejected new touch layers only while the workspace was in use, and never in the
 * first seconds (`docs/xr-crash-routes.md`). What opens later finds everything there.
 */
internal suspend fun preparePaneSurface(request: PaneRequest, live: PaneLive) {
    val resources = request.resources
    val connection = request.connection
    if (resources.entity != null) {
        request.slot?.prepared = true
        return
    }
    while (connection.thermalPaused.value) delay(100)
    var viewer = request.viewer.get()
    while (viewer == null) {
        withFrameNanos {}
        viewer = request.viewer.get()
    }
    val fit = PaneFit(request, live, viewer)
    val lease = PanePresentationLease(resources, connection)
    try {
        lease.acquire(ahead = true)
        val distance = if (request.slot != null) MagnifierDistanceM else ViewLayers.ShellDistanceM
        val requested = fit.requestPlacement(canvasPlaceholder(viewer, request.units(), distance))
        val canvas =
            paneCanvas(
                request,
                fit,
                requested,
                childAperture = request.sheet != null,
                keepGeometry = false,
            )
        createPaneSurface(request, live, canvas)
        val entity = checkNotNull(resources.entity)
        val frame = initialPaneFrame(request, fit, requested, canvas)
        placePaneSurface(request, live, canvas, frame, entity, reused = false)
        attachPaneInput(request, canvas, frame, entity)
        request.slot?.prepared = true
        Log.i("Floatdesk", "surface prepared key=${request.topologyKey}")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The first pane that is shown then creates the surface itself.
        resources.close()
        live.error(e.message ?: "Surface unavailable")
    } finally {
        lease.settle("prepared")
    }
}
