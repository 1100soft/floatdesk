// The drawing steps of one frame: ink in the video, two-hand guides and aiming beams.
package dev.floatdesk.client

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.MutableState
import dev.floatdesk.client.cursor.CursorLocation
import dev.floatdesk.client.desktop.desktopVideoAim
import dev.floatdesk.client.desktop.referenceVideoAim
import dev.floatdesk.client.input.HandMouseAim
import dev.floatdesk.client.input.PointerMode
import dev.floatdesk.client.input.WorkspaceGestureDispatch
import dev.floatdesk.client.input.handPreviewMonitor
import dev.floatdesk.client.input.workspaceAimRays
import dev.floatdesk.client.manipulation.GrabGuide
import dev.floatdesk.client.manipulation.GrabGuideRenderer
import dev.floatdesk.client.manipulation.TwoHandTargetFrame
import dev.floatdesk.client.manipulation.desktopGrabPreviews
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.tracking.WorkspaceHandFrame
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.workspaceSeat
import kotlinx.coroutines.CancellationException

/** Publishes what the frame loop resolved to the video compositor and the guide renderer. */
internal class WorkspaceFrameOverlays(
    private val state: WorkspaceRuntimeState,
    private val guideRenderer: MutableState<GrabGuideRenderer?>,
    private val gestureDispatch: WorkspaceGestureDispatch,
    private val handMouseAim: HandMouseAim,
    /** The hand that pans or zooms, by side, and the point it holds in desk space. */
    private val heldViewPoint: () -> Pair<String, FloatArray>?,
) {
    private val connection = state.connection
    private val handTracking = state.handTracking
    private val input = state.input
    private val pointerControl = state.input.pointerControl
    private val magnifierHands = state.panes.magnifierHands
    private var lastCursorTrace: CursorLocation? = null
    private var lastCursorTraceAt = 0L

    /** Two-hand guides for hands that hover the desktop in Layout before they pinch. */
    fun grabPreviews(pointers: PointerFrame): Map<Int, GrabGuide> =
        desktopGrabPreviews(
            state.workspace.layoutModeActive &&
                !pointers.monitorGrab &&
                !pointers.nativeManipulation &&
                !state.displayControlsOpen,
            state.workspace,
            pointers.hoverHands,
            magnifierHands,
            pointers.desktops,
            handTracking,
        )

    /** Publish outlines, the cursor glow and typed key labels for the compositor to draw. */
    fun publishInk(
        pointers: PointerFrame,
        focus: FocusFrame,
        focusInfo: WorkspaceInfo?,
        gestureBlocked: Boolean,
    ) {
        val windowGrab = input.windowGrab
        state.panes.referenceInk.set(
            referenceVideoAim(
                focus.enabled &&
                    !gestureBlocked &&
                    (focus.heldDragContact == null || windowGrab.engaged),
                focus.contacts,
                focus.hover,
                focus.mapping,
                windowGrab.source,
                windowGrab.preview,
            )
        )
        val keyLabel = connection.typingLabel(handTracking.nowMs)
        val workspace = state.workspace
        for ((index, placement) in
            workspace.layouts[workspace.activeLayout].orEmpty().withIndex()) {
            val typingWindow =
                if (index == 0 && keyLabel != null)
                    focusInfo?.windows?.firstOrNull { it.id == connection.typingWindow }
                else null
            connection.aimOverlay(
                index,
                desktopVideoAim(
                    index,
                    placement.pixelWidth,
                    pointers.desktops[index],
                    keyLabel,
                    typingWindow,
                    connection.cursorWires["desktop"],
                    connection.cursorLocation,
                    state.magnifierViewer.get(),
                ),
            )
        }
    }

    /**
     * Update the two-hand guides and hand the display-rate effect a new beam drawing. A renderer
     * that fails is closed and not replaced during this session.
     */
    fun updateGuides(
        frame: TrackedFrame,
        hands: WorkspaceHandFrame,
        pointers: PointerFrame,
        focus: FocusFrame,
        previews: Map<Int, GrabGuide>,
    ) {
        val renderer = guideRenderer.value ?: return
        runCatching {
            renderer.update(
                frame.root,
                desktopGuides(previews) + handTracking.paneGuides.values,
                handTracking.desktopSphereRadius,
                connection::tryAuxiliarySurfaceUpdate,
                connection::tryAuxiliaryModelUpdate,
            )
            traceCursor(pointers.choice.mode)
            input.redrawAim.set(beamDrawing(renderer, frame, hands, pointers, focus))
        }
            .onFailure {
                if (it is CancellationException) throw it
                Log.e("Floatdesk", "Could not update grab guides", it)
                guideRenderer.value = null
                renderer.close()
            }
    }

    /** Remove every guide and beam from the scene while the frame loop is paused. */
    fun clearGuides() {
        state.deskSpace.get()?.let { parent ->
            val renderer = guideRenderer
            renderer.value?.update(
                parent,
                emptyList(),
                submitSurface = connection::tryAuxiliarySurfaceUpdate,
                submitModel = connection::tryAuxiliaryModelUpdate,
            )
            renderer.value?.updateRays(
                parent,
                emptyMap(),
                1f,
                true,
                connection::tryAuxiliarySurfaceUpdate,
            )
            renderer.value?.updateLayoutOrigin(
                parent,
                null,
                handTracking.unitsPerMeter,
                submitSurface = connection::tryAuxiliarySurfaceUpdate,
            ) {}
        }
    }

    private fun desktopGuides(previews: Map<Int, GrabGuide>): List<GrabGuide> =
        input.grabs.mapNotNull { (index, grab) ->
            state.workspace.monitorAt(index)?.let {
                grab.displayGuide(
                    TwoHandTargetFrame(
                        "desktop:$index",
                        it,
                        pointerControl.meshes[index],
                        state.workspace.workspaceSeat(handTracking.unitsPerMeter),
                    )
                )
            } ?: previews[index]
        }

    /** Log the host cursor at most once a second, or sooner when it changes its surface. */
    private fun traceCursor(mode: PointerMode) {
        val location = connection.cursorLocation
        if (location == null || location == lastCursorTrace) return
        val now = handTracking.nowMs
        val old = lastCursorTrace
        if (
            now - lastCursorTraceAt >= 1000L ||
                old?.key != location.key && now - lastCursorTraceAt >= 200L
        ) {
            lastCursorTrace = location
            lastCursorTraceAt = now
            val submission = state.panes.submittedSurfaces.pane(location.key)
            Log.i(
                "FloatdeskCursor",
                "key=${location.key} mode=$mode source=${location.sourceX},${location.sourceY} uv=${location.u},${location.v} pane=${submission?.geometry?.id} frame=${submission?.framePts}",
            )
        }
    }

    /**
     * Return a drawing of the aiming beams. It runs on every display frame until the next frame of
     * the loop, combining the geometry of this frame with the hand contacts of that moment.
     */
    private fun beamDrawing(
        renderer: GrabGuideRenderer,
        frame: TrackedFrame,
        hands: WorkspaceHandFrame,
        pointers: PointerFrame,
        focus: FocusFrame,
    ): () -> Unit {
        val heldBeamContact = gestureDispatch.beam.endpoint(pointers.aim.contact)
        val mouseReleasedThisTick = gestureDispatch.beam.releasedThisFrame
        val toolbarUi = state.toolbarUi
        val windowGrab = input.windowGrab
        val windowDragRay = input.windowDragRay
        return {
            val workspace = state.workspace
            val contactsNow =
                pointerControl
                    .hands(
                        handTracking.points.keys,
                        SystemClock.uptimeMillis(),
                        hands.aimPoses,
                    )
                    .filterValues { connection.desktopPoint(it.monitor, it.u, it.v) != null }
            val show =
                (!workspace.layoutModeActive ||
                    handPreviewMonitor(contactsNow) == null && handTracking.paneGuides.isEmpty()) &&
                    (state.palm.interaction.panel == null || workspace.layoutModeActive) &&
                    !pointers.monitorGrab &&
                    !pointers.nativeManipulation
            val inToolbar = toolbarUi.hovered || toolbarUi.gridHovered
            val heldView = heldViewPoint()
            val heldAimSide =
                heldView?.first
                    ?: handMouseAim.side.takeIf {
                        workspace.handMouseActive &&
                            (input.mouseGestures.engaged ||
                                mouseReleasedThisTick ||
                                pointers.aim.path == "release")
                    }
            val releasedReference =
                windowDragRay.releasePoint(focus.liveContacts, handTracking.nowMs)
            val dragHand = windowGrab.handSide ?: releasedReference?.first
            val rays =
                workspaceAimRays(
                    show,
                    inToolbar,
                    contactsNow,
                    handTracking.points,
                    magnifierHands,
                    pointers.panes,
                    pointers.desktops,
                    pointers.reference,
                    if (windowGrab.engaged)
                        windowDragRay.beamContact() ?: focus.heldDragContact?.second
                    else releasedReference?.second,
                    heldAimSide,
                    heldView?.second ?: heldBeamContact,
                    dragHand,
                    handTracking.unitsPerMeter,
                    handTracking.desktopSphereRadius,
                    pointerControl::departed,
                )
            renderer.updateRays(
                frame.root,
                rays,
                handTracking.unitsPerMeter,
                true,
                connection::tryAuxiliarySurfaceUpdate,
            )
        }
    }
}
