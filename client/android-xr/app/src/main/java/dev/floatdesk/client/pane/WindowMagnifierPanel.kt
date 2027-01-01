package dev.floatdesk.client.pane

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.surface.VideoSurfaceTransactions
import dev.floatdesk.client.workspace.Pose
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.round
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * A pane with its own native video surface: a magnifier, the desktop reference, a companion, a
 * panel, a popup or the drag preview. Switching windows reuses the surface wherever the canvas
 * still fits.
 *
 * The composable only holds the latest arguments and the effects. [runPane] does the native work,
 * and starts again when one of the effect's keys changes.
 *
 * @param root the native parent of the pane. Its pose is in desk space.
 * @param window the pane to show, or null to hide it and keep the surface
 * @param viewer the current head pose
 * @param units scene units in a metre
 * @param onHover side, image UV or null, and the contact point in desk space
 * @param onPlacement the pane as presented, and whether a manipulation has just committed it
 * @param captureId the captured window, if it is not the shown one
 * @param regionId a companion window inside that capture
 * @param allowManipulation one-hand moves and corner handles
 * @param freeManipulation two-hand grabs
 * @param topologyKey the pane's key from [PaneKeys]. Panes without one are not published.
 * @param projectFrame whether the pane is turned and fitted to the viewer, or kept exactly as given
 * @param desktopMirror show the desktop stream instead of a window capture
 * @param mirrorOverlay further ink for a mirror
 * @param transientSurface a companion or shell popup, which comes and goes with changing sizes: its
 *   capture size settles first, and it is shown as an opening in a canvas that stays
 * @param retainLastFrame keep the last image while the capture restarts
 * @param savedPaneSize the saved size in metres of a pane that the wearer can resize
 * @param placementViewer the seat that a saved layout is projected for, instead of the head
 * @param placementOrigin the seat that a moved pane keeps its distance from
 * @param placementRevision a new value drops the pending result of a manipulation
 * @param companionOwnerId the owner window of a companion
 * @param foregroundOwnerKey a pane that this one must be in front of
 * @param foregroundBelowKeys further panes that this one must be in front of
 * @param attachedAt for a pane that is brought forward, a point at the depth of the pane it belongs
 *   to
 * @param slot the place of a magnifier, which keeps its surface for the next one
 * @param sheet makes this a popup sheet, which shows all menus of the capture, and has its state
 */
@android.annotation.SuppressLint("RestrictedApi")
@Composable
internal fun WindowMagnifierPanel(
    session: Session,
    root: Entity,
    window: MagnifiedWindow?,
    connection: DeskConnection,
    pinned: Boolean,
    viewer: AtomicReference<Pose?>,
    units: () -> Float,
    tracking: GrabTracking,
    submittedSurfaces: SubmittedSurfaces,
    onReady: () -> Unit,
    onError: (String) -> Unit,
    onHover: (String, Pair<Float, Float>?, FloatArray?) -> Unit,
    onPlacement: (MagnifiedWindow, Boolean) -> Unit,
    onMoving: (Boolean) -> Unit,
    onPointerHover: (hands: Boolean, gaze: Boolean) -> Unit = { _, _ -> },
    captureId: Long? = null,
    regionId: Long? = null,
    allowManipulation: Boolean = true,
    showFrame: Boolean = true,
    topologyKey: String? = null,
    receiveInput: Boolean = true,
    projectFrame: Boolean = true,
    freeManipulation: Boolean = false,
    desktopMirror: Boolean = false,
    mirrorOverlay: (() -> VideoAim)? = null,
    projectionMode: Boolean = window?.spherical == true,
    transientSurface: Boolean = false,
    retainLastFrame: Boolean = false,
    savedPaneSize: Pair<Float, Float>? = null,
    previewBounds: DesktopWindow? = null,
    placementViewer: Pose? = null,
    placementOrigin: Pose? = null,
    placementRevision: Int = 0,
    companionOwnerId: Long? = null,
    foregroundOwnerKey: String? = null,
    foregroundBelowKeys: Set<String> = emptySet(),
    attachedAt: FloatArray? = null,
    sheet: PopupSheetState? = null,
    slot: MagnifierSlot? = null,
) {
    val readyNow = rememberUpdatedState(onReady)
    val errorNow = rememberUpdatedState(onError)
    val hoverNow = rememberUpdatedState(onHover)
    val placementNow = rememberUpdatedState(onPlacement)
    val movingNow = rememberUpdatedState(onMoving)
    val pointerHoverNow = rememberUpdatedState(onPointerHover)
    val windowNow = rememberUpdatedState(window)
    val topologyNow = rememberUpdatedState(topologyKey)
    val placementViewerNow = rememberUpdatedState(placementViewer)
    val placementOriginNow = rememberUpdatedState(placementOrigin)
    val placementRevisionNow = rememberUpdatedState(placementRevision)
    val manipulationNow = rememberUpdatedState(allowManipulation)
    val freeManipulationNow = rememberUpdatedState(freeManipulation)
    val mirrorOverlayNow = rememberUpdatedState(mirrorOverlay)
    val pinnedNow = rememberUpdatedState(pinned)
    val foregroundBelowNow = rememberUpdatedState(foregroundBelowKeys)
    val attachedAtNow = rememberUpdatedState(attachedAt)
    val live = remember {
        PaneLive(
            readyNow,
            errorNow,
            hoverNow,
            placementNow,
            movingNow,
            pointerHoverNow,
            windowNow,
            topologyNow,
            placementViewerNow,
            placementOriginNow,
            placementRevisionNow,
            manipulationNow,
            freeManipulationNow,
            mirrorOverlayNow,
            pinnedNow,
            foregroundBelowNow,
            attachedAtNow,
        )
    }
    // Native mesh materials belong to their surface. Keep one surface per mode, so switching
    // projection never converts or disposes a live material.
    val owners =
        remember(session, root, connection) {
            mapOf(
                false to MagnifierResources(false, connection::queueVideoRetirement),
                true to MagnifierResources(true, connection::queueVideoRetirement),
            )
        }
    val resources = owners.getValue(projectionMode)
    DisposableEffect(owners) { onDispose { owners.values.forEach { it.close() } } }
    val captureEpoch by connection.windowCaptureEpoch
    val retry = remember(resources) { PaneRetry() }
    LaunchedEffect(retry.failureToken, window?.id) {
        if (retry.failureToken > 0 && window != null) {
            delay(retry.policy.nextDelayMs())
            retry.retryToken++
        }
    }
    DisposableEffect(resources) {
        onDispose {
            resources.entity
                ?.takeUnless { it.isDisposed }
                ?.let { resources.show(it, "video", false) }
            resources.hasFrame = false
            submittedSurfaces.withdraw(resources)
            live.hover("LEFT", null, null)
            live.hover("RIGHT", null, null)
            clearPointerHover(resources, live)
            live.moving(false)
        }
    }
    val authoredSize =
        (savedPaneSize ?: window?.layoutFootprint?.let { it.width to it.height })?.let { (w, h) ->
            round(w * 1000).toInt() to round(h * 1000).toInt()
        }
    val request =
        PaneRequest(
            session,
            root,
            connection,
            resources,
            viewer,
            units,
            tracking,
            submittedSurfaces,
            window,
            projectionMode,
            topologyKey,
            captureId,
            regionId,
            companionOwnerId,
            foregroundOwnerKey,
            savedPaneSize,
            authoredSize,
            previewBounds,
            captureEpoch,
            receiveInput,
            projectFrame,
            showFrame,
            desktopMirror,
            transientSurface,
            retainLastFrame,
            sheet,
            slot,
        )
    LaunchedEffect(
        resources,
        window?.id,
        window?.sourceWidth,
        window?.sourceHeight,
        previewBounds,
        authoredSize,
        captureId,
        regionId,
        captureEpoch,
        retry.retryToken,
        desktopMirror,
        topologyKey.takeIf { slot != null },
        // Only while nothing is to be shown, so that it never restarts a pane that is.
        request.prepares,
    ) {
        runPane(request, live, retry)
    }
}

/**
 * One run of the native effect: prepare the canvas, attach a producer and present frames. The
 * surface itself stays for the next run, unless this one fails.
 */
private suspend fun runPane(request: PaneRequest, live: PaneLive, retry: PaneRetry) {
    val resources = request.resources
    val connection = request.connection
    resources.journalKey = request.name(request.window?.id)
    resources.journalOwner = request.captureId ?: request.window?.id ?: 0L
    resources.journalChild = request.regionId ?: 0L
    resources.corners.journalKey = "${resources.journalKey}/corners"
    resources.applyPlacementRevision(live.placementRevision)
    resources.visible = false
    resources.closeStream()
    val handedOver = request.slot != null && resources.occupy(request.topologyKey)
    if (!request.retainLastFrame || request.window == null || handedOver) {
        resources.entity?.let { resources.show(it, "video", false) }
        resources.curvedInput?.entity?.let { resources.show(it, "collider", false) }
        resources.hasFrame = false
        withdrawPane(request)
    }
    live.hover("LEFT", null, null)
    live.hover("RIGHT", null, null)
    clearPointerHover(resources, live)
    val initial =
        request.window
            ?.takeIf {
                (request.desktopMirror || it.id > 0L) && it.sourceWidth > 0 && it.sourceHeight > 0
            }
            ?.let(request::inProjectionMode)
    if (initial == null) {
        if (request.prepares) preparePaneSurface(request, live)
        return
    }
    val captureSettle =
        transientPaneDelayMs(
            request.transientSurface,
            request.regionId,
            resources.rendered,
            initial,
        )
    if (captureSettle > 0) delay(captureSettle)
    while (connection.thermalPaused.value) delay(100)
    var initialViewer = request.viewer.get()
    while (initialViewer == null) {
        withFrameNanos {}
        initialViewer = request.viewer.get()
    }
    val fit = PaneFit(request, live, live.placementViewer ?: initialViewer)
    val queuedPlacement = fit.requestPlacement(initial)
    val lease = PanePresentationLease(resources, connection)
    try {
        val queuedReplacement = !fit.canKeepGeometry(queuedPlacement) || resources.listener == null
        if (
            VideoSurfaceTransactions.needsPresentationTicket(
                queuedReplacement,
                resources.hasFrame,
            )
        )
            lease.acquire()
        // A child can wait behind its other magnifier copy. Build its aperture from the owner's
        // latest submitted placement once the ticket is ours.
        val requested =
            if (request.companionOwnerId != null && lease.held)
                fit.requestPlacement(live.window?.let(request::inProjectionMode) ?: return)
            else queuedPlacement
        val childAperture = fit.usesChildAperture(requested)
        val keepGeometry = fit.canKeepGeometry(requested)
        val replaceCanvas = !keepGeometry || resources.listener == null
        if (replaceCanvas) {
            if (request.regionId != null && resources.entity != null)
                Log.i(
                    "Floatdesk",
                    "child canvas replace owner=${request.captureId} child=${request.regionId} previous=${fit.old?.id} generation=${resources.generation} requested=${requested.width}x${requested.height}",
                )
            resources.detachSurface()
            withdrawPane(request)
        }
        val canvas = paneCanvas(request, fit, requested, childAperture, keepGeometry)
        val reused = resources.entity != null
        if (!reused) createPaneSurface(request, live, canvas)
        val entity = resources.entity!!
        val initialFrame = initialPaneFrame(request, fit, requested, canvas)
        val submittedScale = placePaneSurface(request, live, canvas, initialFrame, entity, reused)
        resources.attached = fit.attached(initialFrame.submitted, fit.projectionEye)
        attachPaneInput(request, canvas, initialFrame, entity)
        val generation = ++resources.generation
        lease.awaitPresentation()
        val presentation =
            PanePresentation(request, live, retry, fit, canvas, initialFrame, entity, generation)
        presentation.attachCapture()
        presentation.run(lease, submittedScale)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        resources.close()
        live.error(e.message ?: "Window magnifier unavailable")
        retry.failureToken++
    } finally {
        try {
            if (!request.pictureStays) withdrawPane(request)
            request.topologyKey?.let { request.tracking.paneGuides.remove(it) }
            resources.detachMirror()
            resources.clearInteraction()
            live.moving(false)
            resources.visible = false
            resources.generation++
            resources.closeStream()
            if (!request.pictureStays) resources.entity?.let { resources.show(it, "video", false) }
            live.hover("LEFT", null, null)
            live.hover("RIGHT", null, null)
            clearPointerHover(resources, live)
        } finally {
            lease.settle("cancelled")
        }
    }
}
