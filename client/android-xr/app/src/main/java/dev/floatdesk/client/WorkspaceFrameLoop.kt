// The frame loop: it samples tracking, resolves pointers, dispatches gestures and updates guides.
package dev.floatdesk.client

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.SoundEffectConstants
import android.view.View
import androidx.compose.runtime.MutableState
import androidx.xr.arcore.Hand
import androidx.xr.runtime.Session
import dev.floatdesk.client.input.FistShape
import dev.floatdesk.client.input.HandMouseAim
import dev.floatdesk.client.input.PinchFrameBuffer
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.input.WorkspaceGestureDispatch
import dev.floatdesk.client.input.WorkspaceInputGate
import dev.floatdesk.client.input.captureWorkspacePinches
import dev.floatdesk.client.manipulation.GrabGuideRenderer
import dev.floatdesk.client.manipulation.acquireDesktopGrab
import dev.floatdesk.client.manipulation.advanceDesktopGrabs
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.palm.PalmAction
import dev.floatdesk.client.palm.PalmCustomLayout
import dev.floatdesk.client.palm.PalmPage
import dev.floatdesk.client.surface.RendererCheck
import dev.floatdesk.client.surface.RendererQueue
import dev.floatdesk.client.surface.sharedMemoryDescriptor
import dev.floatdesk.client.tracking.WorkspaceHandFrame
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val FrameIntervalMillis = 10L
/** The interval while the headset cools down and video is paused. */
private const val CoolingFrameIntervalMillis = 50L
private const val PausedIntervalMillis = 100L

/** Run the frame loop of `session` until cancelled, capturing pinches on another thread. */
internal suspend fun CoroutineScope.runWorkspaceFrames(
    session: Session,
    context: Context,
    clickView: View,
    state: WorkspaceRuntimeState,
    palmLayouts: Map<PalmPage, PalmCustomLayout>,
    guideRenderer: MutableState<GrabGuideRenderer?>,
    onPalmAction: (PalmAction) -> Unit,
    requestEyePermission: () -> Unit,
) {
    val sampledHands = AtomicReference<List<Pair<String, Hand>>>(emptyList())
    val pinchFrames = PinchFrameBuffer()
    captureWorkspacePinches(sampledHands, pinchFrames)
    WorkspaceFrameLoop(
            session,
            context,
            clickView,
            state,
            palmLayouts,
            guideRenderer,
            onPalmAction,
            requestEyePermission,
            sampledHands,
            pinchFrames,
        )
        .run()
}

/**
 * Turns tracking into input, about every 10 ms on the main thread.
 *
 * The order in [processFrame] is part of the behavior: each step reads what the previous ones have
 * just written, and Compose state written here is visible to later steps of the same frame. No step
 * suspends, so a frame is never interleaved with composition or with native callbacks.
 *
 * A step returns null when its coordinates could not be converted. [skipFrame] has then released
 * all held input, and the rest of the frame is dropped.
 */
private class WorkspaceFrameLoop(
    session: Session,
    private val context: Context,
    private val clickView: View,
    private val state: WorkspaceRuntimeState,
    private val palmLayouts: Map<PalmPage, PalmCustomLayout>,
    private val guideRenderer: MutableState<GrabGuideRenderer?>,
    private val onPalmAction: (PalmAction) -> Unit,
    private val requestEyePermission: () -> Unit,
    private val sampledHands: AtomicReference<List<Pair<String, Hand>>>,
    private val pinchFrames: PinchFrameBuffer,
) {
    private val store = state.store
    private val connection = state.connection
    private val handTracking = state.handTracking
    private val input = state.input
    private val palm = state.palm
    private val palmInteraction = state.palm.interaction
    private val panes = state.panes
    private val toolbarUi = state.toolbarUi
    private val follow = WorkspaceFrameFollow(state)
    private val tracking =
        WorkspaceFrameTracking(session, context, state, follow, sampledHands, ::skipFrame)
    private val handMouseAim = HandMouseAim()
    private val gestureDispatch =
        WorkspaceGestureDispatch(
            connection,
            input.windowGrab,
            input.windowDragRay,
            input.focusGestures,
            input.mouseGestures,
            handMouseAim,
            input.viewGestures,
        )
    private val pointers = WorkspaceFramePointers(session, state, handMouseAim, ::skipFrame)
    private val view = WorkspaceFrameView(state, pointers::wrist)
    private val overlays =
        WorkspaceFrameOverlays(
            state,
            guideRenderer,
            gestureDispatch,
            handMouseAim,
            view::heldPoint,
        )

    @SuppressLint("RestrictedApi")
    private val rendererQueue =
        RendererQueue(
            { session.runtimes },
            connection.videoSurfaceTransactions::isIdle,
            { message, failure -> Log.w("Floatdesk", message, failure) },
        )

    /** Frames since the loop started or resumed. Slow maintenance runs on multiples of it. */
    private var tick = 0
    private var wasResumed = true

    @SuppressLint("RestrictedApi")
    private val rendererCheck =
        RendererCheck(
            { session.runtimes },
            { sharedMemoryDescriptor(RendererCheck.MemoryBytes) },
            { message, failure -> Log.w("Floatdesk", message, failure) },
        )

    suspend fun run() {
        connection.rendererRejected = rendererCheck::rejected
        palmInteraction.beginSession()
        state.windowSelection.beginSession()
        view.begin()
        while (currentCoroutineContext().isActive) {
            delay(
                if (connection.thermalPaused.value) CoolingFrameIntervalMillis
                else FrameIntervalMillis
            )
            tick += 1
            if (!tracking.updateEyes()) {
                pause()
                delay(PausedIntervalMillis)
                continue
            }
            resumeIfPaused()
            processFrame()
            rendererQueue.pump(SystemClock.uptimeMillis())
            rendererCheck.watch(SystemClock.uptimeMillis())
        }
    }

    private fun processFrame() {
        follow.syncGeneration()
        val frame = tracking.sampleHead(tick) ?: return
        val hands = tracking.sampleHands(frame, tick) ?: return
        if (tick % 100 == 0) reportHands(frame, hands)
        pointers.updateHandGazeCheck(
            frame,
            hands.palmCandidates.mapValues { it.value.pose.position },
            hands.fingerTips.filterKeys { hands.shapes[it] == FistShape.FIRM },
        )
        follow.updateFist(hands, pointers::gazeAllowsFist)
        updatePalmVisibility(frame, hands)
        val hoverHands = updateManipulations(frame, hands)
        updatePalmGaze(frame, hands)
        val aimed = pointers.resolve(frame, hoverHands)
        val focusInfo = connection.workspaceInfo.value
        val capturedChildren = connection.windowCaptures.popupGroups()
        dispatchGestures(frame, hands, aimed, focusInfo, capturedChildren)
        view.advance(frame, hands, aimed)
        follow.advance(frame.head)
    }

    /** Release everything once when rendering stops. */
    private fun pause() {
        state.windowSelection.dismiss(SystemClock.uptimeMillis())
        state.windowSelection.inPlaceWindow = null
        sampledHands.set(emptyList())
        if (wasResumed) {
            if (state.pendingOriginSeat == null) state.pendingOriginSeat = "wake"
            input.originInteraction.clear()
            input.originInteraction.pendingDownAt = null
            input.manipulating = false
            input.windowGrab.cancel()
            input.windowDragRay.clear()
            panes.dragProxy = null
            toolbarUi.selection.clear()
            toolbarUi.target = null
            pinchFrames.drain(SystemClock.uptimeMillis())
            palm.inputEpoch = palm.inputEpoch.update(false)
            gestureDispatch.releaseHeldInput(SystemClock.uptimeMillis(), handTracking)
            view.finish()
            state.cancelGrabs()
            input.pointerControl.clear(resetAiming = true)
            palmInteraction.panel = null
            state.follow.holdingFist = false
            follow.release()
            overlays.clearGuides()
            toolbarUi.highlight.value = null
        }
        wasResumed = false
    }

    private fun resumeIfPaused() {
        if (!wasResumed) {
            tracking.reacquire()
            tick = 1
            Log.i("Floatdesk", "tracking resources reacquired after wake")
        }
        wasResumed = true
    }

    /** Drop the current frame with its buffered pinches, and release all held input. */
    private fun skipFrame() {
        sampledHands.set(emptyList())
        val now = SystemClock.uptimeMillis()
        pinchFrames.drain(now)
        palm.inputEpoch = palm.inputEpoch.update(false)
        input.windowGrab.cancel()
        input.windowDragRay.clear()
        panes.dragProxy = null
        gestureDispatch.releaseHeldInput(now, handTracking)
        view.finish()
        handTracking.points.clear()
        handTracking.pinched.clear()
    }

    /** Explain missing hand or head tracking to the wearer, and log the state of both. */
    private fun reportHands(frame: TrackedFrame, hands: WorkspaceHandFrame) {
        val note =
            when {
                tracking.hands.isEmpty() -> "This app is not receiving hand joints from the system."
                hands.rawTracking == 0 ->
                    "Hand joints are paused, even though the system hands are visible."
                frame.head == null -> "Head pose is not updating, so follow cannot move the desk."
                else -> ""
            }
        val shown = state.gestureNote
        if (note.isNotEmpty()) state.gestureNote = note
        else if (listOf("Hand", "This", "Waiting", "Head").any(shown::startsWith))
            state.gestureNote = ""
        Log.i(
            "Floatdesk",
            "hands=${tracking.hands.size} raw=${hands.rawTracking} read=${hands.shapes.size} fist=${FistShape.FIRM in hands.shapes.values} palm=${hands.palmShown} head=${frame.head?.translation}",
        )
    }

    private fun updatePalmVisibility(frame: TrackedFrame, hands: WorkspaceHandFrame) {
        palmInteraction.updateVisibility(
            tracking.hands,
            hands.palmCandidates,
            hands.quality.overlapping,
            frame.head,
            frame.unitsPerMeter,
            state.workspace.layoutModeActive,
            palm.palmEditing(),
            palmLayouts,
            hands.fingerTips,
            mayOpen = pointers::gazeAllowsPalm,
            onAction = onPalmAction,
        )
        if (
            palmInteraction.panel != null &&
                !palm.eyePermissionAsked &&
                !context.eyeTrackingAllowed()
        ) {
            palm.eyePermissionAsked = true
            requestEyePermission()
        }
    }

    /** Advance origin and desktop grabs, then start new ones. Returns the hands on the desktop. */
    private fun updateManipulations(
        frame: TrackedFrame,
        hands: WorkspaceHandFrame,
    ): Map<String, PointerTarget> {
        val pointerControl = input.pointerControl
        val originInteraction = input.originInteraction
        originInteraction.update(
            frame.root,
            guideRenderer.value,
            handTracking,
            frame.reliable,
            frame.desktopGuideRange,
            submitSurface = connection::tryAuxiliarySurfaceUpdate,
            workspace = { state.workspace },
            viewer = state.magnifierViewer::get,
            displaysOpen = { state.displayControlsOpen },
            manipulating = { input.manipulating },
            inputAllowed = { palm.inputEpoch.allowed },
            onMoved = state::rebaseOrigin,
            onStarted = {
                state.cancelGrabs()
                pointerControl.clear()
                state.updateManipulation(true)
            },
            onFinished = {
                state.updateManipulation(false, movingOrigin = true)
                store.save(state.workspace)
            },
        )
        advanceDesktopGrabs(
            state.workspace.layoutModeActive && !originInteraction.active,
            input.grabs,
            handTracking,
            store,
            workspace = { state.workspace },
            onWorkspace = { state.workspace = it },
            onManipulate = { state.updateManipulation(it) },
        )
        val hoverHands =
            pointerControl
                .hands(handTracking.points.keys, handTracking.nowMs, hands.aimPoses)
                .filterValues { connection.desktopPoint(it.monitor, it.u, it.v) != null }
        acquireDesktopGrab(
            state.workspace.layoutModeActive &&
                !originInteraction.active &&
                !(toolbarUi.target != null &&
                    (toolbarUi.hovered || toolbarUi.gridHovered || toolbarUi.gridDragging)),
            state.workspace,
            input.grabs,
            handTracking,
            pointerControl.meshes,
            hoverHands,
            panes.magnifierHands,
            contactTimes =
                mapOf(
                    "LEFT" to pointerControl.contactTime("LEFT"),
                    "RIGHT" to pointerControl.contactTime("RIGHT"),
                ),
            onManipulate = { state.updateManipulation(it) },
        )
        return hoverHands
    }

    private fun updatePalmGaze(frame: TrackedFrame, hands: WorkspaceHandFrame) {
        palmInteraction.updateGaze(
            handTracking.nowMs,
            state.workspace,
            state.follow.latched,
            palm.palmEditing(),
            frame.contentEyeRays,
            hands.mouseSamples,
            onAction = onPalmAction,
            onDiagnostics = { hits -> if (tick % 50 == 0) tracking.logPalmGaze(frame, hits) },
        )
    }

    /**
     * Decide who owns the contacts, send the recognized gestures to the host, and draw the result.
     * Selection and the toolbar are updated first, because they can claim a contact.
     */
    private fun dispatchGestures(
        frame: TrackedFrame,
        hands: WorkspaceHandFrame,
        aimed: PointerFrame,
        focusInfo: WorkspaceInfo?,
        capturedChildren: Map<Long, List<DesktopWindow>>,
    ) {
        pointers.measureMouse(frame, aimed)
        val toolbarEngaged = pointers.updateSelection(frame, aimed, focusInfo, capturedChildren)
        val focus = pointers.resolveFocus(frame, aimed, focusInfo, capturedChildren)
        pointers.updateToolbarHover(frame, aimed, focusInfo, capturedChildren, toolbarEngaged)
        val inputGate = inputGate(hands, aimed, toolbarEngaged)
        gestureDispatch.dispatch(
            pinchFrames,
            handTracking,
            { state.workspace },
            state.magnifierViewer::get,
            inputGate,
            hands.mouseSamples,
            aimed.aim,
            aimed.aimWasHeld,
            focusInfo,
            focus.hover,
            focus.contacts,
            focus.referenceHands,
            focus.dragPoses,
            aimed.reference,
            focus.heldDragContact,
            focus.dragPoint,
            onDragProxy = { panes.dragProxy = it },
            onFocus = { selected ->
                if (selected.resetDesktop) state.resetDesk() else state.requestFocus(selected)
            },
            onScrollContact = { clickView.playSoundEffect(SoundEffectConstants.CLICK) },
            mouseMayStart = { pointers.gazeAllows(MouseContact) },
            viewMayStart = { side ->
                aimed.desktopHands[side]?.monitor == 0 && pointers.gazeAllows(side)
            },
            onView = { view.onGesture(it, aimed) },
        )
        val previews = overlays.grabPreviews(aimed)
        overlays.publishInk(aimed, focus, focusInfo, inputGate.gestureBlocked)
        overlays.updateGuides(frame, hands, aimed, focus, previews)
    }

    private fun inputGate(
        hands: WorkspaceHandFrame,
        aimed: PointerFrame,
        toolbarEngaged: Boolean,
    ): WorkspaceInputGate {
        val paneHands = panes.magnifierHands
        val bothHandsOnOnePane =
            paneHands.owner("LEFT")?.let { it == paneHands.owner("RIGHT") } == true
        return WorkspaceInputGate(
            thermalPaused = connection.thermalPaused.value,
            layoutMode = state.workspace.layoutModeActive,
            movingMagnifier = panes.magnifierMoving,
            workspacePanel = state.displayControlsOpen,
            palmPanel = palmInteraction.panel != null,
            editingPalm = palm.palmEditing(),
            paneGrabPreview = state.workspace.layoutModeActive && bothHandsOnOnePane,
            toolbarEngaged = toolbarEngaged,
            toolbarHovered = toolbarUi.hovered,
            snapGridDragging = toolbarUi.gridDragging,
            desktopReserved = aimed.choice.mode.reservesDesktop,
            nativeManipulation = aimed.nativeManipulation,
            ambiguousHands = hands.quality.overlapping && hands.quality.continuousOwner == null,
        )
    }
}
