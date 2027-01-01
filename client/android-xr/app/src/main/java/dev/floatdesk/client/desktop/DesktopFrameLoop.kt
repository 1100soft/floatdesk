package dev.floatdesk.client.desktop

import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.lifecycle.Lifecycle
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.resizeDimensions
import dev.floatdesk.client.manipulation.TwoHandManipulation
import dev.floatdesk.client.pane.PaneCornerResize
import dev.floatdesk.client.pane.facingMagnifierRotation
import dev.floatdesk.client.pane.oneHandLayerPosition
import dev.floatdesk.client.surface.liveOrNull
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.monitorPlaced
import dev.floatdesk.client.workspace.workspaceSeat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Time between two frames of the loop, normally and while the headset cools. */
private const val FRAME_INTERVAL_MS = 20L
private const val COOLING_INTERVAL_MS = 100L

/** Extra wait while nothing may be drawn. */
private const val IDLE_INTERVAL_MS = 100L

/** Wait after a failed frame, so that a lasting failure does not flood the log. */
private const val FAILURE_INTERVAL_MS = 1000L

/** An open or untracked hand this soon after the start of an edit does not end it. */
private const val EDIT_SETTLE_MS = 120L

/** How long a drag waits for the hand to be tracked. */
private const val PENDING_DRAG_TIMEOUT_MS = 180L

/** Time between two shape updates while both hands hold the desktop. */
private const val HELD_SHAPE_INTERVAL_MS = 100L

/** Shortest time between two curved shapes, normally and while optional rendering is limited. */
private const val SHAPE_INTERVAL_MS = 80L
private const val LIMITED_SHAPE_INTERVAL_MS = 180L

/** Time for the last frames to leave the surface before its size is changed. */
private const val OUTPUT_RELEASE_MS = 50L

/**
 * Keeps the native surface of one desktop in step with the workspace, the viewer and the hands.
 *
 * One pass of [frame] makes these steps, and their order matters: the shape on display is settled
 * first, then the edits of the hands are applied, then the surface goes to the decoder, and last
 * the geometry that is really presented is published for input and for the panes in front.
 *
 * [run] belongs to one composition of the desktop and runs on the main thread until it is
 * cancelled.
 */
internal class DesktopFrameLoop(
    private val scope: DesktopScope,
    private val state: DesktopMonitorState,
    private val hands: TwoHandManipulation,
    private val warp: MonitorWarp,
    private val handles: PaneCornerResize,
    private val session: Session,
) {
    private val index = state.index
    private val connection = scope.connection
    private val tracking = scope.handTracking
    private val ticket = DesktopSurfaceTicket(index, connection)
    private val cutouts = DesktopCutouts()

    private var shapeAt = 0L

    private val output = VideoOutputRequest { Log.i("Floatdesk", it) }

    /** The surface whose first frame is in the journal. */
    private var journaledOutput: Surface? = null

    /** Run until the coroutine is cancelled. A failed frame ends the edits and is tried again. */
    suspend fun run() {
        try {
            while (currentCoroutineContext().isActive) {
                delay(
                    if (connection.thermalPaused.value) COOLING_INTERVAL_MS else FRAME_INTERVAL_MS
                )
                ticket.check()
                if (scope.controlsOpen.value) {
                    hideForControls()
                    delay(IDLE_INTERVAL_MS)
                    continue
                }
                if (!mayRender()) {
                    delay(IDLE_INTERVAL_MS)
                    continue
                }
                warp.setVisible(true)
                if (state.surface.get() == null) continue
                val root = warp.coordinateParent.liveOrNull() ?: continue
                val file = scope.workspace.value
                val placement = file.monitorAt(index) ?: continue
                try {
                    frame(root, file, placement)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    ticket.settle("failed")
                    Log.e("Floatdesk", "Could not update spherical monitor", failure)
                    state.moving = false
                    state.resizing = false
                    scope.pointerControl.nativeManipulation(index, false)
                    scope.onManipulate(false)
                    delay(FAILURE_INTERVAL_MS)
                }
            }
        } finally {
            scope.submittedSurfaces.withdrawDesktop(index, warp)
            ticket.settle("cancelled")
        }
    }

    private suspend fun frame(root: Entity, file: WorkspaceFile, placement: MonitorPlacement) {
        endReleasedResize()
        // Freeze before the platform DOWN arrives: replacing a native canvas while the user starts
        // pinching can cancel its input acquisition.
        connection.presentation().let { warp.presentation(it.rects, it.spacing) }
        val now = SystemClock.uptimeMillis()
        updateResolution(placement, now)
        updateShape(root, file, placement, now)
        state.frozen?.update(placement, warp.mesh)
        // The placement may have changed again. Only a shape of the latest size ends the wait.
        scope.workspace.value.monitorAt(index)?.let {
            if (warp.matchesSize(it)) state.geometryPending = false
        }
        startPendingDrag(file, placement)
        followDrag(file)
        updateHandles(file, placement)
        scope.pointerControl.nativeManipulation(index, state.moving || state.resizing)
        scope.pointerControl.meshes[index] = warp.mesh
        connection.projection(index, null)
        bindOutput()
        publishPresented()
        warp.syncCurvedInput(session)
    }

    /** Hide the desktop behind the Settings panel and end everything the hands do with it. */
    private fun hideForControls() {
        journaledOutput = null
        scope.submittedSurfaces.withdrawDesktop(index, warp)
        warp.setVisible(false)
        handles.cancel()
        hands.cancel()
        scope.pointerControl.clearMonitor(index)
        if (state.moving || state.resizing) scope.onManipulate(false)
        state.moving = false
        state.resizing = false
        state.clearDrag()
        state.frozen?.suspendVisibility()
    }

    private fun mayRender() =
        connection.isRenderingActive() &&
            !connection.thermalPaused.value &&
            session.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    /** End a resize whose hand has opened without a final event from the handle. */
    private fun endReleasedResize() {
        val released =
            !scope.handInputAllowed.value ||
                tracking.pinched.isEmpty() &&
                    SystemClock.uptimeMillis() - state.gestureAt >= EDIT_SETTLE_MS
        if (!released || !state.resizing) return
        handles.cancel()
        state.resizing = false
        state.geometryPending = true
        scope.onManipulate(false)
    }

    /**
     * Give the video as many pixels as the detail of its windows needs.
     *
     * The size is requested while nothing is drawn into the surface, because Android XR loses many
     * requests otherwise. The last picture stays on display meanwhile. No other surface may be
     * created from the release to the request, so the desktop holds its [ticket] for that long.
     */
    private suspend fun updateResolution(placement: MonitorPlacement, now: Long) {
        if (!connection.videoSurfaceTransactions.isIdle(now)) return
        val sourceSize = connection.workspaceInfo.value?.bounds()
        val wanted =
            if (connection.hasWindowDetail() && sourceSize != null)
                qualityOutputSize(sourceSize[2], sourceSize[3], connection.qualityOutputLimit())
            else null
        val size = output.size(wanted, now)
        if (warp.qualitySize == size && !output.repeat(connection.outputPixels(index), now)) return
        if (!ticket.beginResize()) return
        try {
            connection.releaseOutput(index)
            delay(OUTPUT_RELEASE_MS)
        } finally {
            // Also when the loop ends here, or the desktop would stay without a producer.
            warp.requestPixels(size, placement)
            output.requested(warp.pixelSize, SystemClock.uptimeMillis())
            connection.refreshOutput(index)
            ticket.settle("resized")
        }
    }

    private fun updateShape(
        root: Entity,
        file: WorkspaceFile,
        placement: MonitorPlacement,
        now: Long,
    ) {
        val eye = tracking.points["VIEWER"] ?: tracking.points["HEAD"]
        val covering = scope.submittedSurfaces.cutoutGeometry()
        val presented = scope.submittedSurfaces.desktop(index)
        val holes =
            if (index == 0 && file.sphericalWarp) cutouts.update(presented, eye, covering, now)
            else cutouts.clear()
        if (hands.engaged && now - shapeAt < HELD_SHAPE_INTERVAL_MS) return
        // While something is being taken hold of, the shape stays as it is. A locked pair of hands
        // carries it along again.
        val held =
            (hands.busy && !hands.engaged) || state.moving || state.resizing || tracking.pointerHeld
        warp.update(
            session,
            root,
            eye,
            placement,
            file.sphericalWarp,
            held,
            forceUpdate =
                (hands.engaged || !hands.busy) &&
                    (state.geometryPending || !warp.matchesSize(placement)),
            viewDirection = tracking.points["VIEW_DIRECTION"],
            freezeProjection = held || tracking.viewHeld,
            submitShape = { bytes, update ->
                ticket.submit(file.sphericalWarp && warp.needsCurvedSurface, bytes, update)
            },
            minGeometryIntervalMs =
                if (connection.limitOptionalRendering) LIMITED_SHAPE_INTERVAL_MS
                else SHAPE_INTERVAL_MS,
            minimumGeometryRadius = ViewLayers.DesktopDistanceM * tracking.unitsPerMeter,
            cutouts = holes,
            previewing = index == 0 && scope.preview.value != null,
            panning = index == 0 && tracking.viewHeld,
        )
        shapeAt = now
    }

    /** Start the drag of a pinch that arrived before its hand was tracked, or give it up. */
    private fun startPendingDrag(file: WorkspaceFile, placement: MonitorPlacement) {
        val local = state.dragPending ?: return
        if (state.dragHand != null) return
        val side = tracking.pinched.singleOrNull()
        val hand = side?.let { tracking.points[it] }
        val head = scope.viewer.get()
        if (
            !file.layoutModeActive ||
                hands.engaged ||
                SystemClock.uptimeMillis() - state.gestureAt > PENDING_DRAG_TIMEOUT_MS
        ) {
            state.dragPending = null
            state.moving = false
            if (!hands.busy) scope.onManipulate(false)
        } else if (hand != null && head != null) {
            state.beginDrag(placement, local, side, hand, head, tracking.unitsPerMeter)
            state.dragPending = null
        }
    }

    /** Move the desktop with the hand that drags it, or end the drag. */
    private fun followDrag(file: WorkspaceFile) {
        val side = state.dragHand ?: return
        val head = scope.viewer.get()
        val hand = tracking.points[side]
        if (hands.engaged) {
            state.clearDrag()
            state.moving = false
        } else if (
            !file.layoutModeActive ||
                !scope.handInputAllowed.value ||
                (side !in tracking.pinched &&
                    SystemClock.uptimeMillis() - state.gestureAt >= EDIT_SETTLE_MS) ||
                hand == null
        ) {
            state.clearDrag()
            state.moving = false
            scope.store.save(scope.workspace.value)
            scope.onManipulate(false)
        } else if (head != null) {
            state.drag.moveHand(head, hand)?.let { dragTo(it, file, head) }
        }
    }

    /**
     * Place the desktop in the direction of [position], at its present distance from the origin of
     * the layout and facing that origin.
     */
    private fun dragTo(position: FloatArray, file: WorkspaceFile, head: Pose) {
        val existing = scope.workspace.value.monitorAt(index) ?: return
        val units = tracking.unitsPerMeter
        val origin = file.workspaceSeat(units) ?: head
        val depth = distance(existing.pose.position, origin.position) / units.coerceAtLeast(.0001f)
        val atLayer = oneHandLayerPosition(position, origin, depth, units)
        val rotation =
            facingMagnifierRotation(
                atLayer,
                origin,
                file.layoutOrigin?.rotation ?: origin.rotation,
            )
        val next =
            existing.copy(pose = Pose(atLayer, rotation), viewCenterU = .5f, viewCenterV = .5f)
        place(next, save = false)
    }

    private fun place(next: MonitorPlacement, save: Boolean) =
        scope.onWorkspace(scope.workspace.value.monitorPlaced(index, next, scope.store, save))

    /** Show the corner handles in layout mode and apply what they do. */
    private fun updateHandles(file: WorkspaceFile, placement: MonitorPlacement) {
        val entity = warp.displayEntity
        if (
            entity == null ||
                !file.layoutModeActive ||
                hands.engaged ||
                !scope.handInputAllowed.value
        ) {
            handles.cancel()
            if (state.resizing) {
                state.resizing = false
                scope.onManipulate(false)
            }
            return
        }
        handles.update(
            session,
            entity,
            placement.physicalWidthM,
            placement.physicalHeightM,
            tracking.unitsPerMeter,
            ViewLayers.DesktopDistanceM,
            tracking,
            scope.pointerControl.aimedAt(index),
            warp.mesh,
            connection::tryCornerMeshUpdate,
            connection::tryAuxiliarySurfaceUpdate,
            independentParent = true,
            onResize = ::resize,
        )
    }

    /**
     * Scale the desktop by [factor] since the start of the resize. The last call is not [active].
     */
    private fun resize(active: Boolean, factor: Float) {
        if (!scope.handInputAllowed.value || hands.engaged) {
            state.resizing = false
            return
        }
        val existing = scope.workspace.value.monitorAt(index) ?: return
        if (active && !state.resizing) {
            if (hands.busy) hands.cancel()
            state.resizeStartWidth = existing.physicalWidthM
            state.resizeStartHeight = existing.physicalHeightM
            state.gestureAt = SystemClock.uptimeMillis()
            state.resizing = true
            scope.onManipulate(true)
        }
        if (!state.resizing) return
        state.geometryPending = true
        val size = resizeDimensions(state.resizeStartWidth, state.resizeStartHeight, factor)
        if (!active) {
            state.resizing = false
            scope.onManipulate(false)
        }
        if (size == null && active) return
        val next =
            size?.let { (width, height) ->
                existing.copy(physicalWidthM = width, physicalHeightM = height)
            } ?: existing
        place(next, save = !active)
    }

    /** Let the decoder draw on the surface that is visible now. */
    private fun bindOutput() {
        val display = warp.outputSurface ?: return
        if (state.surface.get() === display) return
        warp.coordinateParent?.let(scope.onDeskRoot)
        state.surface.set(display)
        ticket.bound(display)
        connection.attachSurface(index, display)
        warp.noteOutputBound(display)
    }

    /** Publish the geometry of the frame that is visible, or nothing before the first one. */
    private fun publishPresented() {
        val output = state.surface.get()
        val mapping = output?.let { connection.desktopPresentation(index, it) }
        if (mapping != null && journaledOutput !== output) {
            warp.notePresented(output)
            journaledOutput = output
        }
        val submitted = mapping?.let { warp.submittedGeometry()?.copy(sourceMapping = it) }
        if (submitted == null) scope.submittedSurfaces.withdrawDesktop(index, warp)
        else scope.submittedSurfaces.publishDesktop(index, warp, submitted)
    }
}
