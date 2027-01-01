package dev.floatdesk.client.pane

import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WindowCaptureRetry
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.Pose
import java.util.concurrent.atomic.AtomicReference

/**
 * What one run of a pane's native effect was started with. It never changes during the run, and the
 * input listener keeps the request that created its surface. Values that must follow the
 * composition are in [PaneLive].
 *
 * @property window the pane to show at the start, or null to hide it
 * @property projectionMode whether the pane is curved. Each mode has its own [resources].
 * @property authoredSize the saved size in millimetres. Except for magnifiers on the curved
 *   desktop, a new size needs a new canvas.
 * @property savedPaneSize the saved size in metres of a pane that the wearer can resize
 */
internal class PaneRequest(
    val session: Session,
    val root: Entity,
    val connection: DeskConnection,
    val resources: MagnifierResources,
    val viewer: AtomicReference<Pose?>,
    val units: () -> Float,
    val tracking: GrabTracking,
    val submittedSurfaces: SubmittedSurfaces,
    val window: MagnifiedWindow?,
    val projectionMode: Boolean,
    val topologyKey: String?,
    val captureId: Long?,
    val regionId: Long?,
    val companionOwnerId: Long?,
    val foregroundOwnerKey: String?,
    val savedPaneSize: Pair<Float, Float>?,
    val authoredSize: Pair<Int, Int>?,
    val previewBounds: DesktopWindow?,
    val captureEpoch: Int,
    val receiveInput: Boolean,
    val projectFrame: Boolean,
    val showFrame: Boolean,
    val desktopMirror: Boolean,
    val transientSurface: Boolean,
    val retainLastFrame: Boolean,
    /** The state of a popup sheet, or null for a pane that shows one window. */
    val sheet: PopupSheetState? = null,
    /** The place of a magnifier, which keeps its surface when the magnifier is removed. */
    val slot: MagnifierSlot? = null,
) {
    /** Whether the wearer can change the size of the pane, so that its canvas needs room. */
    val resizable
        get() = savedPaneSize != null || slot != null

    /** Whether to create the surface now although there is nothing to show. */
    val prepares
        get() = window == null && projectionMode && sheet?.prepare == true

    /** Whether the last picture stays visible when its stream ends or is replaced. */
    @get:android.annotation.SuppressLint("RestrictedApi")
    val pictureStays
        get() = retainLastFrame && resources.hasFrame && resources.entity?.isDisposed == false

    /** The name of this pane in logs and grabs. [windowId] names panes without a key. */
    fun name(windowId: Long?) = topologyKey ?: PaneKeys.window(windowId)

    /** Put a pane into this request's projection mode. Its mesh is then built again. */
    fun inProjectionMode(value: MagnifiedWindow) =
        if (value.spherical == projectionMode) value
        else value.copy(spherical = projectionMode, mesh = null)
}

/** The callbacks and settings of the latest composition, for code that outlives it. */
internal class PaneLive(
    ready: State<() -> Unit>,
    error: State<(String) -> Unit>,
    hover: State<(String, Pair<Float, Float>?, FloatArray?) -> Unit>,
    placement: State<(MagnifiedWindow, Boolean) -> Unit>,
    moving: State<(Boolean) -> Unit>,
    pointerHover: State<(Boolean, Boolean) -> Unit>,
    window: State<MagnifiedWindow?>,
    topologyKey: State<String?>,
    placementViewer: State<Pose?>,
    placementOrigin: State<Pose?>,
    placementRevision: State<Int>,
    allowManipulation: State<Boolean>,
    freeManipulation: State<Boolean>,
    mirrorOverlay: State<(() -> VideoAim)?>,
    pinned: State<Boolean>,
    foregroundBelowKeys: State<Set<String>>,
    attachedAt: State<FloatArray?>,
) {
    val ready by ready
    val error by error

    /** Side, image UV or null, and the contact point in desk space. */
    val hover by hover

    /** The presented pane, and whether a manipulation has just committed it. */
    val placement by placement
    val moving by moving

    /** Whether hands and gaze point at the pane. */
    val pointerHover by pointerHover
    val window by window
    val topologyKey by topologyKey
    val placementViewer by placementViewer
    val placementOrigin by placementOrigin
    val placementRevision by placementRevision
    val allowManipulation by allowManipulation
    val freeManipulation by freeManipulation
    val mirrorOverlay by mirrorOverlay
    val pinned by pinned
    val foregroundBelowKeys by foregroundBelowKeys
    val attachedAt by attachedAt
}

/** Capture failures of one pane surface. Raising [retryToken] starts the native effect again. */
internal class PaneRetry {
    var failureToken by mutableIntStateOf(0)
    var retryToken by mutableIntStateOf(0)
    val policy = WindowCaptureRetry()

    /** The layout revision that was last logged as submitted. */
    var submittedLayoutRevision by mutableIntStateOf(-1)
}

/** Forget the hover state, because no exit event arrives once the pane is gone or replaced. */
internal fun clearPointerHover(resources: MagnifierResources, live: PaneLive) {
    resources.hovering.clear()
    live.pointerHover(false, false)
}

/** Commit the pane at the end of a move or resize that changed it. */
internal fun finishPlacement(resources: MagnifierResources, live: PaneLive) {
    if (resources.dragged || resources.resizing)
        (resources.pending ?: resources.rendered)?.let { live.placement(it, true) }
    resources.dragged = false
}
