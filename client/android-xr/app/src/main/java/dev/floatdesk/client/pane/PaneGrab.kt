package dev.floatdesk.client.pane

import android.util.Log
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.manipulation.TwoHandContact
import dev.floatdesk.client.manipulation.TwoHandTargetFrame
import dev.floatdesk.client.manipulation.applyTwoHandPlacement
import dev.floatdesk.client.manipulation.previewGrabGuide
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose

/** A move survives this long without a pinch sample at its start, in milliseconds. */
private const val MoveStartGraceMs = 120

/**
 * Follows the hands that hold one pane, once a frame on the main thread. The results are left in
 * [MagnifierResources.pending] for [PaneFrame].
 */
internal class PaneGrab(private val request: PaneRequest, private val live: PaneLive) {
    private val resources = request.resources
    private val tracking = request.tracking

    /**
     * Advance a two-hand grab. Returns true in the frame in which it is released. [shown] is the
     * pane in the last frame.
     */
    fun followTwoHands(shown: MagnifiedWindow): Boolean {
        if (!live.freeManipulation || resources.resizing) {
            stopTwoHands()
            return false
        }
        val active = resources.rendered ?: shown
        val current =
            MonitorPlacement(
                "pane",
                "pane",
                active.pose,
                active.width,
                active.height,
                0f,
                active.sourceWidth,
                active.sourceHeight,
                0,
            )
        traceReadiness(active)
        val wasEngaged = resources.free.engaged
        val targetKey = request.name(active.id)
        val targetFrame =
            TwoHandTargetFrame(
                targetKey,
                current,
                active.mesh,
                live.placementOrigin,
            )
        val frameContacts =
            resources.freeContacts.mapNotNull { (side, uv) ->
                retainedPaneContactLocal(active, uv)?.let {
                    TwoHandContact(targetKey, side, it)
                }
            }
        if (
            !wasEngaged &&
                frameContacts.size == 2 &&
                resources.freeContacts.keys.containsAll(listOf("LEFT", "RIGHT"))
        )
            resources.free.acquire(targetFrame, frameContacts, tracking)
        // A second hand takes over a one-hand drag; the two-hand release commits the placement.
        if (resources.free.engaged && resources.moving) resources.endMove()
        val update = resources.free.advance(targetFrame, tracking)
        if (update.wasEngaged && !update.engaged) {
            // Preserve the controller's final pose and physical extent, then
            // pass it through the same retained-sphere submission path below.
            resources.freePlaced = true
            resources.pending =
                update.placement?.let { applyTwoHandPlacement(active, it) }
                    ?: resources.rendered
                    ?: active
            resources.dragged = true
            Log.i(
                "FloatdeskGrab",
                "pane pair commit key=$targetKey " +
                    "controller=${update.placement?.physicalWidthM}x${update.placement?.physicalHeightM} " +
                    "rendered=${resources.rendered?.width}x${resources.rendered?.height} " +
                    "pending=${resources.pending?.width}x${resources.pending?.height} pose=${resources.pending?.pose?.position?.contentToString()}",
            )
        } else
            update.placement?.let { next ->
                resources.freePlaced = true
                resources.pending = applyTwoHandPlacement(active, next)
                resources.dragged = true
            }
        var released = false
        if (wasEngaged != resources.free.engaged) {
            if (wasEngaged) released = true else live.moving(true)
        }
        if (request.topologyKey != null) {
            val guide =
                resources.free.guide
                    ?: resources.freeContacts
                        .takeIf { it.size == 2 }
                        ?.let {
                            val left = retainedPaneContactLocal(active, it.getValue("LEFT"))
                            val right = retainedPaneContactLocal(active, it.getValue("RIGHT"))
                            if (left != null && right != null)
                                previewGrabGuide(
                                    current,
                                    left,
                                    right,
                                    tracking,
                                    active.mesh,
                                )
                            else null
                        }
            if (guide == null) tracking.paneGuides.remove(request.topologyKey)
            else tracking.paneGuides[request.topologyKey] = guide
        }
        return released
    }

    private fun stopTwoHands() {
        if (resources.freeTraceReadiness != null) {
            resources.freeTraceReadiness = null
            Log.i(
                "FloatdeskGrab",
                "pane readiness disabled key=${request.name(live.window?.id)} " +
                    "enabled=${live.freeManipulation} resizing=${resources.resizing} sampleAt=${tracking.nowMs}",
            )
        }
        request.topologyKey?.let { tracking.paneGuides.remove(it) }
        if (resources.free.busy) {
            resources.free.cancel()
            live.moving(false)
        }
    }

    /** Log which hands could grab the pane, when that changes. */
    private fun traceReadiness(active: MagnifiedWindow) {
        val freeState =
            "key=${request.name(active.id)} contacts=${resources.freeContacts.keys.sorted()} " +
                "tracked=${tracking.points.keys.filter{it=="LEFT" || it=="RIGHT"}.sorted()} " +
                "pinched=${tracking.pinched.filter{it=="LEFT" || it=="RIGHT"}.sorted()} " +
                "busy=${resources.free.busy} engaged=${resources.free.engaged} moving=${resources.moving} resizing=${resources.resizing}"
        if (resources.freeTraceReadiness != freeState) {
            resources.freeTraceReadiness = freeState
            Log.i(
                "FloatdeskGrab",
                "pane readiness $freeState sampleAt=${tracking.nowMs}",
            )
        }
    }

    /** End a move whose pinch was lost without an event, or that is no longer allowed. */
    fun endLostMove() {
        if (
            resources.moving &&
                (!live.allowManipulation ||
                    resources.dragHandSide?.let {
                        tracking.nowMs - resources.moveStarted >= MoveStartGraceMs &&
                            it !in tracking.pinched
                    } == true)
        ) {
            finishPlacement(resources, live)
            resources.endMove()
            live.moving(false)
        }
    }

    /** Move the pane with the tracked hand that holds it. */
    fun followOneHand(head: Pose) {
        if (!resources.moving || resources.resizing) return
        // Mixed gaze input can arrive before the joint sampler confirms which hand pinched. Bind
        // once it becomes unambiguous, without switching hands or jumping position.
        if (resources.dragHandSide == null) {
            val side =
                resources.dragSide?.takeIf { it == "LEFT" || it == "RIGHT" }
                    ?: tracking.pinched.filter { it in tracking.points }.singleOrNull()
            val hand = side?.let { tracking.points[it] }
            val pane = live.window
            val uv = resources.moveContact
            if (hand != null && pane != null && uv != null) {
                val flat =
                    floatArrayOf(
                        (uv.first - .5f) * pane.width,
                        (.5f - uv.second) * pane.height,
                        0f,
                    )
                val contact = transformPoint(pane.pose, pane.mesh?.project(flat) ?: flat)
                resources.drag.begin(
                    pane,
                    head,
                    head.position,
                    FloatArray(3) { contact[it] - head.position[it] },
                    contact,
                    hand,
                )
                resources.dragHandSide = side
            }
        }
        val hand = resources.dragHandSide?.let { tracking.points[it] }
        val active = live.window
        if (hand != null && active != null) {
            resources.drag.moveHand(head, hand)?.let { proposed ->
                resources.dragged = true
                resources.freePlaced = true
                resources.pending =
                    angularMagnifierPlacement(
                        active,
                        head,
                        request.units(),
                        proposed,
                        updateMesh = false,
                        origin = live.placementOrigin ?: head,
                    )
            }
        }
    }
}
