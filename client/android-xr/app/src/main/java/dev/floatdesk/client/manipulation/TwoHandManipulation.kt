package dev.floatdesk.client.manipulation

import android.util.Log
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose

/**
 * The geometry adapter supplies the same local contact and placed frame for every grabbable
 * surface.
 */
internal data class TwoHandTargetFrame(
    val key: String,
    val placement: MonitorPlacement,
    val mesh: MonitorMesh?,
    val origin: Pose? = null,
)

/**
 * The sphere around the layout origin on which a held surface stays. [fallbackDirection] is used
 * when the surface comes to lie in its center.
 */
private data class TwoHandDepthLock(
    val origin: Pose,
    val radius: Float,
    val fallbackDirection: FloatArray,
)

/** A contact of one hand on the surface [targetKey], in the space of that surface. */
internal data class TwoHandContact(val targetKey: String, val side: String, val local: FloatArray)

/** The state before and after one step, and the new placement if there is one. */
internal data class TwoHandUpdate(
    val wasBusy: Boolean,
    val busy: Boolean,
    val wasEngaged: Boolean,
    val engaged: Boolean,
    val placement: MonitorPlacement?,
)

/** The panel renderer and desktop store consume the same canonical pose and physical extent. */
internal fun committedTwoHandPlacement(placement: MonitorPlacement) =
    placement.copy(freePose = true)

/** [source] with the pose and size that both hands have given it. */
internal fun applyTwoHandPlacement(
    source: MagnifiedWindow,
    placement: MonitorPlacement,
): MagnifiedWindow {
    val committed = committedTwoHandPlacement(placement)
    return source.copy(
        pose = committed.pose,
        width = committed.physicalWidthM,
        height = committed.physicalHeightM,
        freePose = committed.freePose,
        mesh = null,
    )
}

/**
 * Shared acquisition, tracking and rigid placement controller; renderers only adapt the returned
 * pose.
 */
internal class TwoHandManipulation {
    private val state = TwoHandState()
    private var targetKey: String? = null
    private var depthLock: TwoHandDepthLock? = null

    val engaged
        get() = state.engaged

    val busy
        get() = state.busy

    val blocksNative
        get() = state.blocksNative

    val guide
        get() = state.guide

    val frozenMesh
        get() = state.frozenMesh

    /** See [TwoHandState.traceAcquisition]. */
    fun traceAcquisition(monitor: Int, now: Long, state: String, details: String) =
        this.state.traceAcquisition(monitor, now, state, details)

    /** End the grab without a placement. */
    fun cancel(reason: String = "external") {
        state.cancel(reason)
        targetKey = null
        depthLock = null
    }

    /**
     * Both targets pass a pair of local contacts through this one eligibility and acquisition path.
     */
    fun acquire(
        frame: TwoHandTargetFrame,
        contacts: Collection<TwoHandContact>,
        tracking: GrabTracking,
    ): TwoHandUpdate? {
        val sides =
            contacts
                .filter { it.targetKey == frame.key && it.side in setOf("LEFT", "RIGHT") }
                .associateBy { it.side }
        val left = sides["LEFT"] ?: return null
        val right = sides["RIGHT"] ?: return null
        if (listOf("LEFT", "RIGHT").any { it !in tracking.pinched || it !in tracking.points })
            return null
        if (targetKey != null && targetKey != frame.key && state.busy) {
            state.cancel("target-changed")
            targetKey = null
            depthLock = null
            return null
        }
        val wasBusy = state.busy
        val wasEngaged = state.engaged
        if (!wasBusy) lockDepth(frame, tracking)
        targetKey = frame.key
        state.acquire("LEFT", left.local, frame.placement, tracking, frame.mesh)
        state.acquire("RIGHT", right.local, frame.placement, tracking, frame.mesh)
        clearOwnerIfIdle()
        return TwoHandUpdate(wasBusy, state.busy, wasEngaged, state.engaged, null)
    }

    /** Handle one native input event on [frame]. See [TwoHandState.onEvent]. */
    fun onEvent(
        frame: TwoHandTargetFrame,
        event: SpatialInputEvent,
        density: PixelDensity,
        tracking: GrabTracking,
        planarInput: Boolean = false,
        selectedHit: FloatArray? = null,
    ): TwoHandUpdate {
        if (targetKey != null && targetKey != frame.key && state.busy) {
            state.cancel("target-changed")
            targetKey = null
            depthLock = null
            return TwoHandUpdate(true, false, false, false, null)
        }
        val wasBusy = state.busy
        val wasEngaged = state.engaged
        if (!wasBusy && event.action == InputEvent.Action.DOWN) lockDepth(frame, tracking)
        val lockedDepth = depthLock
        val placement =
            state.onEvent(
                event,
                frame.placement,
                density,
                tracking,
                frame.mesh,
                planarInput,
                selectedHit,
            )
        if (state.busy) targetKey = frame.key else targetKey = null
        val result = placement?.let { constrainDepth(it, lockedDepth) }
        if (wasEngaged && !state.engaged && placement != null && result != null)
            logDepthCommit("event", frame.key, placement, result, lockedDepth, tracking)
        if (!state.busy) depthLock = null
        return TwoHandUpdate(wasBusy, state.busy, wasEngaged, state.engaged, result)
    }

    /** Move the held surface with the hands of this frame. See [TwoHandState.advance]. */
    fun advance(
        frame: TwoHandTargetFrame,
        tracking: GrabTracking,
        smoothingMs: Float = 0f,
    ): TwoHandUpdate {
        if (targetKey != null && targetKey != frame.key && state.busy) {
            state.cancel("target-changed")
            targetKey = null
            depthLock = null
            return TwoHandUpdate(true, false, false, false, null)
        }
        val wasBusy = state.busy
        val wasEngaged = state.engaged
        if (state.busy && targetKey == null) targetKey = frame.key
        val lockedDepth = depthLock
        val advanced = state.advance(tracking, frame.placement, smoothingMs)
        val released = wasEngaged && !state.engaged
        val result =
            (advanced ?: state.lastPlacement().takeIf { released })?.let {
                constrainDepth(it, lockedDepth)
            }
        if (released && result != null)
            logDepthCommit(
                "tracking",
                frame.key,
                advanced ?: state.lastPlacement() ?: result,
                result,
                lockedDepth,
                tracking,
            )
        clearOwnerIfIdle()
        if (!state.busy) depthLock = null
        return TwoHandUpdate(
            wasBusy,
            state.busy,
            wasEngaged,
            state.engaged,
            result,
        )
    }

    /** The guide for the shape that is on display. */
    fun displayGuide(frame: TwoHandTargetFrame): GrabGuide? =
        state.displayGuide(frame.placement, frame.mesh)

    private fun lockDepth(frame: TwoHandTargetFrame, tracking: GrabTracking) {
        val origin = frame.origin ?: return
        val radial = subtract(frame.placement.pose.position, origin.position)
        val radius = distance(frame.placement.pose.position, origin.position)
        if (!radius.isFinite() || radius < .0001f) return
        depthLock = TwoHandDepthLock(origin, radius, FloatArray(3) { radial[it] / radius })
        Log.i(
            "FloatdeskGrab",
            "depth lock started key=${frame.key} radius=$radius " +
                "depthMm=${radius/tracking.unitsPerMeter.coerceAtLeast(.0001f)*1000f} origin=${origin.position.contentToString()} sampleAt=${tracking.nowMs}",
        )
    }

    private fun constrainDepth(
        placement: MonitorPlacement,
        locked: TwoHandDepthLock?,
    ): MonitorPlacement {
        locked ?: return placement
        val radial = subtract(placement.pose.position, locked.origin.position)
        val length = distance(placement.pose.position, locked.origin.position)
        val direction =
            if (length.isFinite() && length > .0001f) FloatArray(3) { radial[it] / length }
            else locked.fallbackDirection
        val position = FloatArray(3) { locked.origin.position[it] + direction[it] * locked.radius }
        return placement.copy(pose = Pose(position, placement.pose.rotation))
    }

    private fun logDepthCommit(
        kind: String,
        key: String,
        raw: MonitorPlacement,
        result: MonitorPlacement,
        locked: TwoHandDepthLock?,
        tracking: GrabTracking,
    ) {
        val origin = locked?.origin?.position
        val depth = origin?.let {
            distance(result.pose.position, it) / tracking.unitsPerMeter.coerceAtLeast(.0001f) *
                1000f
        }
        Log.i(
            "FloatdeskGrab",
            "depth commit kind=$kind key=$key depthMm=$depth " +
                "rawPosition=${raw.pose.position.contentToString()} finalPosition=${result.pose.position.contentToString()} " +
                "rawSize=${raw.physicalWidthM}x${raw.physicalHeightM} finalSize=${result.physicalWidthM}x${result.physicalHeightM} " +
                "sampleAt=${tracking.nowMs}",
        )
    }

    private fun clearOwnerIfIdle() {
        if (!state.busy) {
            targetKey = null
            depthLock = null
        }
    }
}
