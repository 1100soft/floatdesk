// Follow, as seen by the frame loop: when it is wanted, and the lock between head and layout.
package dev.floatdesk.client

import android.util.Log
import androidx.xr.runtime.math.Pose
import dev.floatdesk.client.input.FistGesture
import dev.floatdesk.client.manipulation.FollowLock
import dev.floatdesk.client.surface.toWorkspacePose
import dev.floatdesk.client.tracking.HeadSettling
import dev.floatdesk.client.tracking.WorkspaceHandFrame

/**
 * Holds the head and layout poses captured when Follow began, and moves the layout with the head.
 *
 * Any edit of the layout must not be undone by the older captured poses. Whoever makes one
 * increments [FollowRuntimeState.generation], and the lock is captured again.
 *
 * The palm button and a fist ask for Follow, and so does a fresh seat until the head rests.
 */
internal class WorkspaceFrameFollow(private val state: WorkspaceRuntimeState) {
    private val follow = state.follow
    private var lock: FollowLock? = null
    private var saveLock = false
    private var seenGeneration = follow.generation
    private val fist = FistGesture()
    private var fistSuppressed = false
    private var fistNote = ""
    private val settling = HeadSettling()

    fun release() {
        lock = null
    }

    /** The layout has just been seated. Let it go along with the head until that rests. */
    fun settle() {
        settling.begin(state.handTracking.nowMs)
    }

    fun syncGeneration() {
        if (follow.generation != seenGeneration) {
            lock = null
            seenGeneration = follow.generation
        }
    }

    /**
     * Take the hands of this frame. [gazeAllows] tells for a side whether the wearer looks near
     * that fist. While the other hand pinches, no fist starts, because that hand is at work.
     */
    fun updateFist(hands: WorkspaceHandFrame, gazeAllows: (String) -> Boolean) {
        val workspace = state.workspace
        // Whoever sets the flag means the fists that are closed at that moment.
        if (workspace.handsOff || follow.suppressFist && !fistSuppressed) fist.spend()
        val held =
            fist.update(state.handTracking.nowMs, hands.shapes) { side ->
                hands.mouseSamples.none { (other, sample) ->
                    other != side &&
                        (workspace.pinchThresholds.indexClosed(other, sample.indexMetres) ||
                            workspace.pinchThresholds.middleClosed(other, sample.middleMetres))
                } && gazeAllows(side)
            }
        fistSuppressed = workspace.handsOff || fist.spent && !held
        follow.suppressFist = fistSuppressed
        follow.holdingFist = held
        logFist()
    }

    /** Log when a fist starts, ends or is refused, to explain one that seems to do nothing. */
    private fun logFist() {
        val note =
            when {
                fist.side != null -> "held side=${fist.side}"
                fist.refused != null -> "refused side=${fist.refused}"
                fist.spent -> "must open first"
                else -> "none"
            }
        if (note == fistNote) return
        fistNote = note
        Log.i("Floatdesk", "follow fist $note")
    }

    /** Move the layout with the head, or save it once when Follow ends. `head` is in desk space. */
    fun advance(head: Pose?) {
        val movable =
            state.pendingOriginSeat == null &&
                !state.workspace.layoutModeActive &&
                !state.input.manipulating
        val asked =
            state.workspace.followRequested(
                follow.latched,
                follow.holdingFist,
                follow.suppressFist,
            )
        updateSettling(head, movable)
        val current = lock
        if (!movable || !asked && !settling.active || head == null) {
            if (current != null) {
                if (saveLock) state.store.save(state.workspace)
                lock = null
                saveLock = false
            }
        } else if (current == null) {
            lock = FollowLock.capture(head, state.workspace)
            saveLock = asked
            if (asked)
                state.gestureNote =
                    if (follow.latched)
                        "Following, latched with the button. Use Unlock follow to stop."
                    else "Following while the fist stays closed."
        } else {
            state.workspace = current.advance(head, state.workspace)
        }
    }

    /** A hand that starts to use the layout needs it to stand still. */
    private fun updateSettling(head: Pose?, movable: Boolean) {
        if (!settling.active) return
        val inUse = !movable || state.handTracking.pinched.isNotEmpty()
        if (inUse) settling.end()
        val pose = head?.toWorkspacePose()
        val end =
            if (inUse) "use"
            else
                settling.update(
                    state.handTracking.nowMs,
                    pose?.position,
                    pose?.rotation,
                    state.handTracking.unitsPerMeter,
                )
        if (end != null)
            Log.i(
                "FloatdeskLayout",
                "op=seat_settled by=$end origin=" +
                    "${state.workspace.layoutOrigin?.position?.contentToString()}/" +
                    "${state.workspace.layoutOrigin?.rotation?.contentToString()}",
            )
    }
}
