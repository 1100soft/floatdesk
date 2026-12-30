package dev.floatdesk.client.manipulation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.workspaceSeat

/** Own the origin handle's pending contact and active manipulation. */
internal class WorkspaceOriginInteraction {
    private val grab = LayoutOriginGrab()
    var pendingDownAt by mutableStateOf<Long?>(null)
    val active
        get() = grab.active

    /** End the grab without telling the workspace. */
    fun clear() {
        grab.clear()
    }

    /**
     * Draw the marker and move the origin with the hand that holds it. Called once per frame.
     *
     * While it is held, the marker stays on the sightline from where the grab began. A DOWN that
     * arrives before the hand is tracked waits for it for a short time. [onStarted] and
     * [onFinished] frame a grab, and [onMoved] gets the new origin with the scene units per meter.
     */
    fun update(
        root: Entity,
        renderer: GrabGuideRenderer?,
        tracking: GrabTracking,
        reliable: Boolean,
        desktopRange: Float?,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
        workspace: () -> WorkspaceFile,
        viewer: () -> Pose?,
        displaysOpen: () -> Boolean,
        manipulating: () -> Boolean,
        inputAllowed: () -> Boolean,
        onMoved: (Pose, Float) -> Unit,
        onStarted: () -> Unit,
        onFinished: () -> Unit,
    ) {
        val units = tracking.unitsPerMeter
        val originViewer = grab.viewer ?: viewer()
        val file = workspace()
        val guide =
            if (!displaysOpen() && file.layoutModeActive)
                file.layoutOrigin?.let { origin ->
                    originViewer?.let { view ->
                        layoutOriginGuide(
                            origin,
                            view,
                            file.nearestDistanceM * units,
                            file.farthestDistanceM * units,
                            file.sphericalWarp,
                        )
                    }
                }
            else null
        fun begin(side: String, origin: Pose, view: Pose, hand: FloatArray, unit: Float) {
            pendingDownAt = null
            val seat = workspace().workspaceSeat(unit) ?: view
            grab.begin(side, tracking.nowMs, origin, view, seat, hand, unit)
            if (grab.active) onStarted()
        }
        val pending = pendingDownAt
        if (pending != null) {
            if (!reliable || guide == null || manipulating() || tracking.nowMs - pending > 180L)
                pendingDownAt = null
            else {
                val side = tracking.pinched.singleOrNull()
                val hand = side?.let { tracking.points[it] }
                val origin = file.layoutOrigin
                if (side != null && hand != null && origin != null && originViewer != null)
                    begin(side, origin, originViewer, hand, units)
            }
        }
        if (grab.active) {
            if (guide == null || originViewer == null) grab.clear()
            else if (reliable)
                grab.advance(tracking.points, tracking.pinched, tracking.nowMs)?.let { origin ->
                    val prior = workspace().layoutOrigin
                    if (prior != null && distance(prior.position, origin.position) > .001f * units)
                        onMoved(origin, units)
                }
            if (!grab.active) onFinished()
        }
        renderer?.updateLayoutOrigin(root, guide, units, desktopRange, submitSurface) { event ->
            val side = event.pointerType.toString()
            when (event.action) {
                InputEvent.Action.DOWN -> {
                    if (
                        !workspace().layoutModeActive ||
                            displaysOpen() ||
                            manipulating() ||
                            !inputAllowed()
                    )
                        return@updateLayoutOrigin
                    val origin = workspace().layoutOrigin ?: return@updateLayoutOrigin
                    val view = viewer() ?: return@updateLayoutOrigin
                    val handSide =
                        side.takeIf { it == "LEFT" || it == "RIGHT" }
                            ?: tracking.pinched.singleOrNull()
                    val hand = handSide?.let { tracking.points[it] }
                    if (handSide == null || hand == null) {
                        pendingDownAt = tracking.nowMs
                        return@updateLayoutOrigin
                    }
                    begin(handSide, origin, view, hand, tracking.unitsPerMeter)
                }
                InputEvent.Action.UP,
                InputEvent.Action.CANCEL -> {
                    pendingDownAt = null
                    if (grab.active) {
                        if (side == "LEFT" || side == "RIGHT") grab.end(side) else grab.clear()
                        if (!grab.active) onFinished()
                    }
                }
                else -> Unit
            }
        }
    }
}
