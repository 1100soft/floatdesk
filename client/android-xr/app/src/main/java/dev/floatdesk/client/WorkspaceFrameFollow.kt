// Follow, as seen by the frame loop: fist recognition and the lock between head and layout.
package dev.floatdesk.client

import androidx.xr.runtime.math.Pose
import dev.floatdesk.client.manipulation.FollowLock
import dev.floatdesk.client.tracking.WorkspaceHandFrame

/** Consecutive frames with a closed fist before it counts as deliberate. */
private const val FistFrames = 16

/**
 * Holds the head and layout poses captured when Follow began, and moves the layout with the head.
 *
 * Any edit of the layout must not be undone by the older captured poses. Whoever makes one
 * increments [FollowRuntimeState.generation], and the lock is captured again.
 */
internal class WorkspaceFrameFollow(private val state: WorkspaceRuntimeState) {
    private val follow = state.follow
    private var lock: FollowLock? = null
    private var seenGeneration = follow.generation
    private var fistHeld = 0

    fun release() {
        lock = null
    }

    fun syncGeneration() {
        if (follow.generation != seenGeneration) {
            lock = null
            seenGeneration = follow.generation
        }
    }

    fun updateFist(hands: WorkspaceHandFrame) {
        val workspace = state.workspace
        if (workspace.handsOff) follow.suppressFist = true
        else if (hands.anyOpen && !hands.anyFist) follow.suppressFist = false
        val fingerContact =
            hands.mouseSamples.any { (side, sample) ->
                workspace.pinchThresholds.indexClosed(side, sample.indexMetres) ||
                    workspace.pinchThresholds.middleClosed(side, sample.middleMetres)
            }
        if (hands.anyFist && workspace.fistFollowAllowed(follow.suppressFist) && !fingerContact) {
            fistHeld += 1
            follow.holdingFist = fistHeld >= FistFrames
        } else {
            fistHeld = 0
            follow.holdingFist = false
        }
    }

    /** Move the layout with the head, or save it once when Follow ends. `head` is in desk space. */
    fun advance(head: Pose?) {
        val requested =
            state.pendingOriginSeat == null &&
                !state.workspace.layoutModeActive &&
                !state.input.manipulating &&
                state.workspace.followRequested(
                    follow.latched,
                    follow.holdingFist,
                    follow.suppressFist,
                )
        val current = lock
        if (!requested || head == null) {
            if (current != null) {
                state.store.save(state.workspace)
                lock = null
            }
        } else if (current == null) {
            lock = FollowLock.capture(head, state.workspace)
            state.gestureNote =
                if (follow.latched) "Following, latched with the button. Use Unlock follow to stop."
                else "Following while the fist stays closed."
        } else {
            state.workspace = current.advance(head, state.workspace)
        }
    }
}
