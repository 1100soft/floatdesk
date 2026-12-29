package dev.floatdesk.client.desktop

import android.os.SystemClock
import android.util.Log
import androidx.xr.compose.subspace.layout.InteractionPolicy
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import androidx.xr.scenecore.InputEvent
import dev.floatdesk.client.geometry.eventMeters
import dev.floatdesk.client.manipulation.TwoHandManipulation
import dev.floatdesk.client.manipulation.TwoHandTargetFrame
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.monitorPlaced
import dev.floatdesk.client.workspace.workspaceSeat

/**
 * Turns native input events on a desktop into moves in layout mode. One hand drags the desktop and
 * two hands also turn and scale it. Outside layout mode the events are ignored here, because the
 * mouse follows the tracked hands instead.
 */
internal class DesktopInputPolicy(
    private val scope: DesktopScope,
    private val state: DesktopMonitorState,
    private val hands: TwoHandManipulation,
    private val warp: MonitorWarp,
) : InteractionPolicy {
    private val index = state.index
    private val tracking = scope.handTracking

    override val isEnabled: Boolean = true

    override fun onInputEvent(event: SpatialInputEvent) {
        // While a corner handle is held it owns the sequence.
        if (!scope.handInputAllowed.value || scope.connection.thermalPaused.value || state.resizing)
            return
        // Hiding the video behind its still image cancels the native sequence, not the grab.
        if (event.action == InputEvent.Action.CANCEL && state.frozen != null && hands.engaged)
            return
        val file = scope.workspace.value
        val existing = file.monitorAt(index) ?: return
        if (!file.layoutModeActive) return
        val wasActive = hands.busy || state.moving
        val ends = event.action == InputEvent.Action.UP || event.action == InputEvent.Action.CANCEL
        if (ends || event.action == InputEvent.Action.DOWN)
            Log.i(
                "Floatdesk",
                "monitor input index=$index side=${event.pointerType} action=${event.action} hit=${event.hitPosition} busy=${hands.busy} oneHand=${state.moving}",
            )
        // Every event reaches the two-hand state so a second hand can take over a one-hand drag.
        // The native listener supplies a surface-validated local contact from the raw
        // perception-space hit; do not localize it again through ActivitySpace.
        val next =
            hands
                .onEvent(
                    TwoHandTargetFrame(
                        "desktop:$index",
                        existing,
                        warp.mesh,
                        file.workspaceSeat(tracking.unitsPerMeter),
                    ),
                    event,
                    scope.pixelDensity,
                    tracking,
                )
                .placement
        if (hands.blocksNative) state.resizing = false
        if (hands.engaged) {
            state.clearDrag()
            state.moving = false
            if (next != null) place(file, next, save = ends)
        } else if (event.action == InputEvent.Action.DOWN && !state.moving) {
            startDrag(event, existing)
        } else if (next != null && !state.moving) place(file, next, save = ends)
        val active = hands.busy || state.moving
        if (wasActive != active) scope.onManipulate(active)
    }

    /** Take hold with one hand. If the hand is not tracked yet, the frame loop starts the drag. */
    private fun startDrag(event: SpatialInputEvent, existing: MonitorPlacement) {
        val local = event.hitPosition?.let { eventMeters(it, scope.pixelDensity) } ?: return
        val side =
            event.pointerType.toString().takeIf { it == "LEFT" || it == "RIGHT" }
                ?: tracking.pinched.singleOrNull()
        val hand = side?.let { tracking.points[it] }
        val head = scope.viewer.get()
        if (hand == null) state.dragPending = local
        else if (head != null)
            state.beginDrag(existing, local, side, hand, head, tracking.unitsPerMeter)
        else return
        state.moving = true
        state.gestureAt = SystemClock.uptimeMillis()
    }

    private fun place(file: WorkspaceFile, next: MonitorPlacement, save: Boolean) =
        scope.onWorkspace(file.monitorPlaced(index, next, scope.store, save))
}
