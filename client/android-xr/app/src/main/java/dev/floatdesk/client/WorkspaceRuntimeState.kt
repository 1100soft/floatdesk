// State shared by the runtime's effects, frame loop, palm actions and pane composition.
package dev.floatdesk.client

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.desktop.DesktopPreview
import dev.floatdesk.client.desktop.settingsPanelScale
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.input.FocusGestures
import dev.floatdesk.client.input.FocusTarget
import dev.floatdesk.client.input.GazeCheck
import dev.floatdesk.client.input.GazeStabilizer
import dev.floatdesk.client.input.MouseGestures
import dev.floatdesk.client.input.PinchThresholds
import dev.floatdesk.client.input.PointerControl
import dev.floatdesk.client.input.ViewGestures
import dev.floatdesk.client.input.WindowDragRay
import dev.floatdesk.client.input.WindowGrabController
import dev.floatdesk.client.layout.withCopiedMagnifier
import dev.floatdesk.client.layout.withFirstMagnifier
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.manipulation.TwoHandManipulation
import dev.floatdesk.client.manipulation.WorkspaceOriginInteraction
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.palm.PalmAction
import dev.floatdesk.client.palm.PalmEditSession
import dev.floatdesk.client.palm.PalmInputEpoch
import dev.floatdesk.client.palm.WorkspacePalmInteraction
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.MagnifierContacts
import dev.floatdesk.client.pane.MagnifierSlots
import dev.floatdesk.client.pane.WorkspaceWindowSelection
import dev.floatdesk.client.pane.magnifiedWindow
import dev.floatdesk.client.pane.saveFixedMagnifier
import dev.floatdesk.client.pane.workspacePaneIncluded
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.toolbar.ToolbarStrip
import dev.floatdesk.client.toolbar.ToolbarTarget
import dev.floatdesk.client.toolbar.WorkspaceToolbarUi
import dev.floatdesk.client.toolbar.workspaceToolbarStrip
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.MaxMagnifiers
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore
import dev.floatdesk.client.workspace.canAddMagnifier
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.rebaseLayoutOrigin
import dev.floatdesk.client.workspace.rebaseSupportingPlacement
import dev.floatdesk.client.workspace.resetDesktopForViewer
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Everything [FloatdeskApp] remembers for the life of its composition, and the edits that several
 * parts of the runtime share.
 *
 * All members belong to the main thread. Properties backed by Compose state recompose their readers
 * and are always read live, so a long-running effect may keep a reference to this object. The other
 * members are plain objects, updated by the frame loop without recomposition.
 *
 * Poses are in desk space, in scene units, unless a name says otherwise.
 */
internal class WorkspaceRuntimeState(val store: WorkspaceStore, val connection: DeskConnection) {
    /** The attached scene root. Its version changes when a different root is attached. */
    val deskSpace = AtomicReference<Entity?>(null)
    var deskRootVersion by mutableIntStateOf(0)

    /** Changing the epoch rebuilds the scene. Only a detached root after wake requires that. */
    var sceneEpoch by mutableIntStateOf(0)
    var sceneActive by mutableStateOf(false)

    /** The authored workspace. Assign a changed copy, then save it through [store]. */
    var workspace by mutableStateOf(store.load())

    /** Why the origin must be seated at the next reliable head pose, or null when it is seated. */
    var pendingOriginSeat by mutableStateOf<String?>("launch")

    /** Incremented to make every pane read its authored placement again. */
    var layoutPlacementRevision by mutableIntStateOf(0)
    var savedLayoutPreviews by mutableStateOf(store.layoutPreviews())
    var gestureNote by mutableStateOf("Waiting for hand tracking…")

    var displayControlsOpen by mutableStateOf(false)
    var displayControlsPose by mutableStateOf(workspace.control.pose)

    /** The head pose of the latest frame, also while tracking is unreliable. */
    val displayHead = AtomicReference<Pose?>(null)

    /** The latest reliable viewer: the midpoint between the eyes with the head's rotation. */
    val magnifierViewer = AtomicReference<Pose?>(null)
    var magnifierViewerReady by mutableStateOf(false)

    /** Horizontal and vertical half angles of the view, in radians. */
    val viewHalfAngles =
        AtomicReference(
            floatArrayOf(Math.toRadians(35.0).toFloat(), Math.toRadians(30.0).toFloat())
        )

    val handTracking = GrabTracking()
    val toolbarUi = WorkspaceToolbarUi()
    val windowSelection = WorkspaceWindowSelection(connection)
    val panes = PaneRuntimeState()
    val input = InputRuntimeState(workspace.pinchThresholds) { workspace.pinchThresholds }
    val follow = FollowRuntimeState()
    val palm = PalmRuntimeState()
    val focus = FocusRequestState()

    private val appliedDistances = floatArrayOf(Float.NaN, Float.NaN)

    val monitors
        get() = connection.monitors.value

    /** Monitor names and pixel sizes in the form that the placement functions take. */
    fun monitorSizes(): List<Triple<String, Int, Int>> = monitors.map {
        Triple(it.name, it.width, it.height)
    }

    /** Apply changed viewing distances during composition, before any pane reads its depth. */
    fun applyViewingDistances() {
        if (
            appliedDistances[0] != workspace.nearestDistanceM ||
                appliedDistances[1] != workspace.farthestDistanceM
        ) {
            val first = appliedDistances[0].isNaN()
            ViewLayers.configure(workspace.nearestDistanceM, workspace.farthestDistanceM)
            appliedDistances[0] = workspace.nearestDistanceM
            appliedDistances[1] = workspace.farthestDistanceM
            if (!first) {
                // Saved records were rescaled with the workspace; re-read them and move live panes.
                panes.systemPlacements.clear()
            }
        }
    }

    fun cancelGrabs() {
        input.grabs.values.forEach { it.cancel() }
    }

    /** Ask the host to focus a target. The reply is applied by `ApplyFocusReplies`. */
    fun requestFocus(target: FocusTarget) {
        if (connection.requestFocus(target)) {
            focus.pendingMonitor = 0
            focus.pendingWindow = target.windowId
        }
    }

    /** Turn the origin frame about the viewer, keeping every object in place in the world. */
    fun rebaseOrigin(target: Pose, units: Float) {
        val prior = workspace.layoutOrigin ?: return
        panes.systemPlacements.replaceAll { _, record ->
            rebaseSupportingPlacement(record, prior, target, units)
        }
        workspace = workspace.rebaseLayoutOrigin(target, units)
    }

    /** Record a finished placement edit in the layout history, if it changed anything. */
    fun recordPlacement(reason: String) {
        if (!store.hasPlacementChange(workspace)) return
        val view = magnifierViewer.get() ?: displayHead.get()
        if (view != null) workspace = workspace.copy(cursorMapReference = view)
        store.recordLayout(workspace, reason)
    }

    /** Track the start and end of a manipulation, recording its result in Layout mode. */
    fun updateManipulation(active: Boolean, movingOrigin: Boolean = false) {
        if (!active && input.manipulating && workspace.layoutModeActive) {
            if (movingOrigin) store.recordLayout(workspace, "origin gesture")
            else recordPlacement("desktop gesture")
        }
        input.manipulating = active
        follow.holdingFist = false
        follow.suppressFist = true
        follow.generation += 1
    }

    /** Track a layout gesture on a pane, recording its placement when the pane is let go. */
    fun updatePaneEditing(key: String, moving: Boolean, reason: String) {
        if (moving) panes.editing.add(key)
        else if (panes.editing.remove(key)) recordPlacement(reason)
        panes.magnifierMoving = panes.editing.isNotEmpty()
    }

    /** Add a magnifier below the magnifier [copyOf], or below the newest one if that is null. */
    fun addFixedMagnifier(copyOf: String? = null) {
        if (!workspace.canAddMagnifier()) return
        val shown =
            panes.fixedRuntime.mapValues { (_, pane) ->
                pane.width / pane.units to pane.height / pane.units
            }
        val copied = workspace.withCopiedMagnifier(UUID.randomUUID().toString(), copyOf, shown)
        if (copied != null) {
            store.recordLayout(workspace, "before adding magnifier")
            workspace = copied.copy(magnifyWindow = true)
            recordPlacement("add magnifier")
            return
        }
        addFirstMagnifier()
    }

    private fun addFirstMagnifier() {
        val desktop = workspace.monitorAt(0) ?: return
        val viewer = magnifierViewer.get() ?: displayHead.get() ?: return
        val id = UUID.randomUUID().toString()
        val source =
            connection.workspaceInfo.value?.windows?.firstOrNull {
                it.id == (windowSelection.inPlaceWindow ?: windowSelection.lastFixedWindow)
            } ?: connection.workspaceInfo.value?.windows?.firstOrNull()
        if (windowSelection.lastFixedWindow == null) windowSelection.lastFixedWindow = source?.id
        val window =
            magnifiedWindow(
                source?.id ?: 0,
                source?.width ?: 1280,
                source?.height ?: 800,
                viewer,
                viewHalfAngles.get()[0],
                viewHalfAngles.get()[1],
                handTracking.unitsPerMeter,
                workspace.sphericalWarp && RenderPolicy.CustomMeshes,
            )
        val record =
            saveFixedMagnifier(
                id,
                window,
                desktop.copy(pose = workspace.layoutOrigin ?: desktop.pose),
                handTracking.unitsPerMeter,
            )
        store.recordLayout(workspace, "before adding magnifier")
        workspace =
            workspace
                .withFirstMagnifier(
                    record,
                    window.sourceWidth.toFloat() / window.sourceHeight.coerceAtLeast(1),
                    handTracking.unitsPerMeter,
                )
                .copy(magnifyWindow = true)
        recordPlacement("add magnifier")
    }

    /** Reset desktop: seat the arrangement at the wearer and clear every transient interaction. */
    fun resetDesk() {
        input.originInteraction.clear()
        windowSelection.dismiss(SystemClock.uptimeMillis())
        windowSelection.inPlaceWindow = null
        focus.clear()
        cancelGrabs()
        input.pointerControl.clear()
        input.manipulating = false
        follow.holdingFist = false
        follow.suppressFist = true
        val head = magnifierViewer.get() ?: store.viewerReference ?: return
        val viewer = viewerAt(head)
        val units = handTracking.unitsPerMeter
        store.recordLayout(workspace, "before reset")
        workspace =
            workspace.resetDesktopForViewer(monitorSizes(), viewer, viewHalfAngles.get(), units)
        layoutPlacementRevision++
        store.recordLayout(workspace, "reset")
        store.save(workspace)
        panes.systemPlacements.clear()
        pendingOriginSeat = null
        follow.generation += 1
    }

    /** Show a layout that Undo, Redo or a saved slot has already written to [store]. */
    fun applyRestoredLayout(restored: WorkspaceFile) {
        focus.clear()
        cancelGrabs()
        input.originInteraction.clear()
        input.originInteraction.pendingDownAt = null
        panes.systemPlacements.clear()
        input.pointerControl.clear()
        workspace = restored
        layoutPlacementRevision++
        follow.generation++
    }

    /** The eye midpoint of the current frame when it is known, with the rotation of `head`. */
    fun viewerAt(head: Pose): Pose =
        Pose(
            handTracking.points["VIEWER"]?.copyOf() ?: head.position.copyOf(),
            head.rotation.copyOf(),
        )

    /** Open the Workspace page in front of the wearer, or close it. */
    fun toggleDisplays() {
        displayControlsOpen = !displayControlsOpen
        if (displayControlsOpen) {
            displayHead.get()?.let { head ->
                val scale = settingsPanelScale(handTracking.unitsPerMeter)
                displayControlsPose =
                    Pose(
                        transformPoint(head, floatArrayOf(0f, -.15f * scale, -.9f * scale)),
                        head.rotation.copyOf(),
                    )
            }
        }
    }

    fun includeSubmittedPane(key: String, file: WorkspaceFile): Boolean =
        workspacePaneIncluded(key, file, sceneActive, displayControlsOpen)

    /** Presented panes with their keys, excluding those that the current mode hides. */
    fun visiblePanes(): List<Pair<String, MagnifiedWindow>> =
        panes.submittedSurfaces
            .visiblePanes()
            .filter { includeSubmittedPane(it.key, workspace) }
            .map { it.key to it.geometry }

    fun toolbarOccluders(): List<MagnifiedWindow> = visiblePanes().map { it.second }

    fun toolbarStripFor(target: ToolbarTarget?): ToolbarStrip? =
        workspaceToolbarStrip(
            target,
            handTracking.unitsPerMeter,
            magnifierViewer.get(),
            handTracking.desktopSphereRadius,
            panes.submittedSurfaces,
            connection.workspaceInfo.value?.windows.orEmpty(),
            ::toolbarOccluders,
        )
}

/** Live magnifiers, panels, the desktop reference and what is presented of them. */
internal class PaneRuntimeState {
    /** Incremented when presented pane geometry changes, so companion windows follow it. */
    var submittedPaneRevision by mutableIntStateOf(0)
    val submittedSurfaces = SubmittedSurfaces { submittedPaneRevision++ }

    /** Which hand touches which pane. */
    val magnifierHands = MagnifierContacts()
    var magnifierMoving by mutableStateOf(false)

    /** Where each magnifier has its surfaces. */
    val magnifierSlots = MagnifierSlots(MaxMagnifiers)

    /** Live geometry by magnifier key, and the window that each pinned magnifier keeps. */
    val fixedRuntime = mutableStateMapOf<String, MagnifiedWindow>()
    val fixedPins = mutableStateMapOf<String, Long>()

    /** Live geometry by panel window ID, and placements by panel record ID. */
    val systemRuntime = mutableStateMapOf<Long, MagnifiedWindow>()
    val systemPlacements = mutableMapOf<String, FixedMagnifierPlacement>()

    var referencePane by mutableStateOf<MagnifiedWindow?>(null)
    val referenceInk = AtomicReference(VideoAim())
    var dragProxy by mutableStateOf<MagnifiedWindow?>(null)

    /** Hand and gaze hover reported by each pane's native input. */
    val pointerHover = mutableStateMapOf<String, Pair<Boolean, Boolean>>()

    /** Keys of the panes held by a layout gesture. */
    val editing = mutableSetOf<String>()
}

/**
 * Gesture recognizers and pointer state. Window dragging reads the pinch settings through
 * `liveThresholds`. Mouse and focus pinches use the settings of the latest composition, which
 * [composeThresholds] provides.
 */
internal class InputRuntimeState(
    initialThresholds: PinchThresholds,
    liveThresholds: () -> PinchThresholds,
) {
    private val composedThresholds = mutableStateOf(initialThresholds)

    val pointerControl = PointerControl()
    val gazeStabilizer = GazeStabilizer()
    val windowDragRay = WindowDragRay()
    val windowGrab = WindowGrabController(liveThresholds)
    val mouseGestures =
        MouseGestures(thresholds = { composedThresholds.value }) { Log.i("Floatdesk", it) }
    val focusGestures = FocusGestures { composedThresholds.value }
    val viewGestures = ViewGestures { composedThresholds.value }
    val gazeCheck = GazeCheck()

    /** How the desktop appears during a zoom, or null outside one. Never saved. */
    var desktopPreview by mutableStateOf<DesktopPreview?>(null)

    /** Two-hand manipulation by desktop index. `DeskContent` adds and removes the entries. */
    val grabs = mutableMapOf<Int, TwoHandManipulation>()
    val originInteraction = WorkspaceOriginInteraction()
    var manipulating by mutableStateOf(false)
    var dimPointer by mutableStateOf(false)
    var typingLocked by mutableStateOf(false)

    /** Redraws the aiming beams with the latest contacts, once per display frame. */
    val redrawAim = AtomicReference<() -> Unit>({})

    fun composeThresholds(thresholds: PinchThresholds) {
        composedThresholds.value = thresholds
    }
}

/** Requests to Follow, by the palm button or by a held fist. */
internal class FollowRuntimeState {
    var latched by mutableStateOf(false)
    var holdingFist by mutableStateOf(false)

    /** A fist that is closed now cannot start Follow until it has opened. New fists can. */
    var suppressFist by mutableStateOf(false)

    /** Incremented to drop the frame loop's follow lock and capture a new one. */
    var generation by mutableIntStateOf(0)
}

/** The palm menu, its editor and the feedback for a pressed button. */
internal class PalmRuntimeState {
    val interaction = WorkspacePalmInteraction()

    /** Invalidates touch callbacks composed before hand input was lost. */
    var inputEpoch by mutableStateOf(PalmInputEpoch())
    var pressed by mutableStateOf<PalmAction?>(null)
    var feedbackAt by mutableStateOf(0L)
    var palmEdit by mutableStateOf<PalmEditSession?>(null)

    /** Opening the menu asks for eye tracking once, also when the session is replaced. */
    var eyePermissionAsked = false

    /** The frame loop survives recomposition, so it must ask here at each use. */
    fun palmEditing() = palmEdit != null
}

/** A focus request that awaits the host's reply, and the window shown sharper as a result. */
internal class FocusRequestState {
    var pendingMonitor by mutableStateOf<Int?>(null)
    var pendingWindow by mutableStateOf<Long?>(null)
    var detailWindow by mutableStateOf<Long?>(null)

    fun clear() {
        pendingMonitor = null
        pendingWindow = null
        detailWindow = null
    }
}
