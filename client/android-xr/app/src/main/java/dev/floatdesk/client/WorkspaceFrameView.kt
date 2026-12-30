// Panning and zooming the desktop, as seen by the frame loop: it carries out the view gestures.
package dev.floatdesk.client

import android.util.Log
import dev.floatdesk.client.desktop.ViewGrip
import dev.floatdesk.client.desktop.boundedZoom
import dev.floatdesk.client.desktop.flatCenter
import dev.floatdesk.client.desktop.growth
import dev.floatdesk.client.desktop.heldIn
import dev.floatdesk.client.desktop.panned
import dev.floatdesk.client.desktop.pannedAndZoomed
import dev.floatdesk.client.desktop.pointerWorldPoint
import dev.floatdesk.client.desktop.previewOf
import dev.floatdesk.client.desktop.pulledCloser
import dev.floatdesk.client.desktop.zoomFactor
import dev.floatdesk.client.desktop.zoomPreview
import dev.floatdesk.client.desktop.zoomed
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.wideDot
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.input.ViewGestureEvent
import dev.floatdesk.client.input.ViewGestureKind
import dev.floatdesk.client.tracking.WorkspaceHandFrame
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.monitorPlaced
import dev.floatdesk.client.workspace.withoutDesktopFocus
import kotlin.math.abs

/** Share by which the presented desktop may differ in size from its placement when it is held. */
private const val SizeTolerance = .01f

/**
 * Moves and resizes the first desktop with the held view gesture.
 *
 * The result is a temporary framing, like the one of Focus: the authored placement is kept aside
 * and nothing is saved. A pan slides the image in every frame. A zoom, with or without a pan, only
 * previews its result, and its release makes the one new mesh.
 *
 * Whoever edits the layout meanwhile increments [FollowRuntimeState.generation]. The gesture is
 * then dropped, so that it cannot undo that edit.
 */
internal class WorkspaceFrameView(
    private val state: WorkspaceRuntimeState,
    /** The wrist of a hand in desk space, or null while it is unknown. */
    private val wrist: (TrackedFrame, WorkspaceHandFrame, String) -> FloatArray?,
) {
    private val gestures = state.input.viewGestures
    private val tracking = state.handTracking

    /** The hold that has begun to move the desktop. */
    private class Drag(
        val grip: ViewGrip,
        val hand: FloatArray,
        val generation: Int,
        /** What the latest preview shows and the release makes, or null without a preview. */
        var result: MonitorPlacement? = null,
    )

    /** Where the pinch closed. Its aim counts, because the ray jumps while the fingers close. */
    private var contact: PointerTarget? = null
    private var drag: Drag? = null

    /** Forget what an earlier frame loop has left behind. */
    fun begin() {
        gestures.cancel()
        clear()
    }

    fun onGesture(event: ViewGestureEvent, pointers: PointerFrame) {
        when (event) {
            ViewGestureEvent.NONE -> {}
            ViewGestureEvent.STARTED ->
                contact = gestures.hold?.let { pointers.desktopHands[it.side] }
            ViewGestureEvent.ENDED -> finish()
            ViewGestureEvent.TAPPED_ZOOM -> {
                clear()
                restore()
            }
        }
    }

    /** Let the desktop follow the hand of this frame. */
    fun advance(frame: TrackedFrame, hands: WorkspaceHandFrame, pointers: PointerFrame) {
        val hold = gestures.hold?.takeIf { it.moving } ?: return
        if (drag?.let { it.generation != state.follow.generation } == true) {
            Log.i("Floatdesk", "view gesture dropped reason=layout-changed")
            gestures.cancel()
            clear()
            return
        }
        // The fingers part before the pinch counts as open, and pull the hand along.
        if (!gestures.closes(hold, hands.mouseSamples[hold.side])) return
        val hand = wrist(frame, hands, hold.side) ?: return
        val current = drag ?: take(hand, pointers)?.also { drag = it } ?: return
        when (hold.kind) {
            ViewGestureKind.PAN -> pan(current, hand)
            ViewGestureKind.ZOOM -> zoom(current, hand)
            ViewGestureKind.PAN_AND_ZOOM -> panAndZoom(current, hand)
        }
    }

    /**
     * The side of the hand that holds the view, and where the image point it holds is now in desk
     * space. The beam ends there. Its live contact jumps, because it is measured on the image where
     * that was and drawn where the image has moved to.
     */
    fun heldPoint(): Pair<String, FloatArray>? {
        val side = gestures.hold?.side ?: return null
        val hit = contact ?: return null
        val point =
            state.input.desktopPreview?.let { drag?.grip?.heldIn(it) }
                ?: state.panes.submittedSurfaces.desktop(hit.monitor)?.pointerWorldPoint(hit)
        return point?.let { side to it }
    }

    /** End the gesture and keep what it shows. */
    fun finish() {
        val ended = drag
        clear()
        if (ended == null || ended.generation != state.follow.generation) return
        ended.result?.let(::place)
        val view = state.workspace.monitorAt(0)
        Log.i(
            "Floatdesk",
            "view gesture ended zoom=${ended.result?.let(ended.grip::growth)} " +
                "middle=${view?.viewCenterU},${view?.viewCenterV} width=${view?.physicalWidthM}",
        )
        state.updateManipulation(false)
    }

    /**
     * The first desktop if it is presented as it is placed. For a moment after a gesture it is not:
     * the old mesh then stands in, until native code accepts the new one.
     */
    private fun settledDesktop(pointers: PointerFrame, placement: MonitorPlacement) =
        pointers.desktops[0]?.takeIf {
            it.mesh === state.input.pointerControl.meshes[0] &&
                abs(it.width / placement.physicalWidthM - 1f) < SizeTolerance &&
                it.mesh?.center?.contentEquals(placement.flatCenter()) != false
        }

    /**
     * Take hold of the presented desktop with the wrist at [hand], or return null to try again in
     * the next frame.
     */
    private fun take(hand: FloatArray, pointers: PointerFrame): Drag? {
        val hit = contact ?: return null
        val point = pointers.desktopContact(hit) ?: return null
        val eye = state.magnifierViewer.get()?.position ?: return null
        val workspace = state.workspace
        val placement = workspace.monitorAt(0) ?: return null
        val presented = settledDesktop(pointers, placement) ?: return null
        val authored = workspace.unfocusedDesktop ?: placement
        state.workspace =
            workspace.copy(
                layoutOrigin = workspace.layoutOrigin ?: authored.pose,
                desktopHome = workspace.desktopHome ?: authored.pose,
                unfocusedDesktop = authored,
            )
        state.updateManipulation(true)
        tracking.viewHeld = true
        val hold = gestures.hold
        Log.i(
            "Floatdesk",
            "view gesture started kind=${hold?.kind} finger=${hold?.finger} " +
                "uv=${hit.u},${hit.v}",
        )
        return Drag(
            ViewGrip(placement, authored, eye, point, presented.mesh),
            hand,
            state.follow.generation,
        )
    }

    private fun pan(drag: Drag, hand: FloatArray) {
        val settings = state.workspace.viewGestures
        val speed = if (settings.reversePan) -settings.panSpeed else settings.panSpeed
        val grip = drag.grip
        place(grip.panned(drag.hand, hand, speed, tracking.unitsPerMeter))
    }

    private fun zoom(drag: Drag, hand: FloatArray) {
        val settings = state.workspace.viewGestures
        val inward = normalize3(subtract(drag.grip.eye, drag.hand))
        val moved = wideDot(subtract(hand, drag.hand), inward) / tracking.unitsPerMeter
        val factor = zoomFactor(moved, settings.zoomSpeed, settings.pushToZoomIn)
        val bounded = drag.grip.boundedZoom(factor)
        drag.result = drag.grip.zoomed(bounded)
        state.input.desktopPreview = drag.grip.zoomPreview(bounded)
    }

    /**
     * Slide and scale the unchanged surface at once. When the present curve cannot slide farther,
     * the desktop is placed as it is now, and [take] goes on from there once its new curve is
     * shown.
     */
    private fun panAndZoom(drag: Drag, hand: FloatArray) {
        val settings = state.workspace.viewGestures
        val grip = drag.grip
        val units = tracking.unitsPerMeter
        val pulled = grip.pulledCloser(drag.hand, hand, units)
        val factor = grip.boundedZoom(zoomFactor(pulled, settings.zoomSpeed, settings.pushToZoomIn))
        val speed = if (settings.reversePan) -settings.panSpeed else settings.panSpeed
        val next = grip.pannedAndZoomed(drag.hand, hand, speed, units, factor)
        val preview = grip.previewOf(next)
        state.input.desktopPreview = preview
        if (preview == null) {
            Log.i("Floatdesk", "view gesture needs a new curve zoom=$factor")
            place(next)
            this.drag = null
        } else drag.result = next
    }

    private fun place(next: MonitorPlacement) {
        state.workspace = state.workspace.monitorPlaced(0, next, state.store, false)
    }

    /** Return from any temporary framing to the authored desktop. */
    private fun restore() {
        if (state.workspace.unfocusedDesktop == null) return
        Log.i("Floatdesk", "view restored by middle pinch")
        state.workspace = state.workspace.withoutDesktopFocus()
        state.focus.clear()
        state.input.pointerControl.clear()
        state.follow.generation += 1
    }

    private fun clear() {
        contact = null
        // An edit that ended the gesture may not know that it was a manipulation.
        if (tracking.viewHeld && !state.workspace.layoutModeActive) state.input.manipulating = false
        drag = null
        tracking.viewHeld = false
        state.input.desktopPreview = null
    }
}
