// The tracking steps of one frame: head, eyes and hands, converted to desk space.
package dev.floatdesk.client

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.Hand
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.scene
import dev.floatdesk.client.diagnostics.HudGazeRegions
import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.surface.deskPose
import dev.floatdesk.client.surface.liveOrNull
import dev.floatdesk.client.surface.toArray
import dev.floatdesk.client.surface.toWorkspacePose
import dev.floatdesk.client.tracking.WorkspaceEyeTracking
import dev.floatdesk.client.tracking.WorkspaceHandFrame
import dev.floatdesk.client.tracking.WorkspaceHandTracking
import dev.floatdesk.client.tracking.WorkspaceHeadTracking
import dev.floatdesk.client.tracking.WorkspaceTrackingPlacement
import dev.floatdesk.client.tracking.frameConversion
import dev.floatdesk.client.tracking.recoverGestureFrame
import dev.floatdesk.client.tracking.trackingResult
import dev.floatdesk.client.workspace.Pose as WorkspacePose
import dev.floatdesk.client.workspace.RoomClock
import dev.floatdesk.client.workspace.ViewLayers
import java.util.concurrent.atomic.AtomicReference

/**
 * Head and eyes of one frame. Poses and rays are in the space of [root], in scene units, except
 * [perceived], which is in perception space.
 */
internal class TrackedFrame(
    val root: Entity,
    val unitsPerMeter: Float,
    val deviceState: ArDevice.State?,
    val perceived: Pose?,
    /** The head pose, or null while tracking is unreliable. */
    val head: Pose?,
    val reliable: Boolean,
    val eyeRays: List<Pair<FloatArray, FloatArray>>,
    /** Whether the wearer reads the diagnostics overlay, which gaze must not pass through. */
    val hudReading: Boolean,
    /** Free distance from the eye to the desktop surface, or null when there is no such room. */
    val desktopGuideRange: Float?,
) {
    /** The eye rays that may aim at content. */
    val contentEyeRays = if (hudReading) emptyList() else eyeRays
}

/**
 * Owns the tracking handles of one session and samples them for the frame loop.
 *
 * A failed coordinate conversion returns null after calling `onSkipped`, and the caller must
 * abandon the frame.
 */
internal class WorkspaceFrameTracking(
    private val session: Session,
    private val context: Context,
    private val state: WorkspaceRuntimeState,
    private val follow: WorkspaceFrameFollow,
    private val sampledHands: AtomicReference<List<Pair<String, Hand>>>,
    private val onSkipped: () -> Unit,
) {
    private val connection = state.connection
    private val handTracking = state.handTracking
    private val headTracking = WorkspaceHeadTracking(session)
    private val placement: WorkspaceTrackingPlacement
    private val handFrames: WorkspaceHandTracking
    private val eyeTracking: WorkspaceEyeTracking
    private val hudGaze = HudGazeRegions(ViewLayers.DiagnosticsDistanceM)

    var hands = emptyList<Pair<String, Hand>>()
        private set

    init {
        Log.i(
            "Floatdesk",
            "head source view=${headTracking.hasViewpoint} device=${headTracking.hasDevice}",
        )
        placement =
            WorkspaceTrackingPlacement(state.store) {
                val elapsed = SystemClock.elapsedRealtime()
                RoomClock(elapsed, System.currentTimeMillis() - elapsed)
            }
        handFrames = WorkspaceHandTracking(session)
        eyeTracking = WorkspaceEyeTracking(session, context)
    }

    /** Acquire or release the eyes. Returns whether the frame loop may run at all. */
    fun updateEyes(): Boolean {
        val wantEyes = context.eyeTrackingAllowed()
        val resumed = connection.isRenderingActive() && session.isResumed()
        eyeTracking.update(wantEyes, resumed)
        return resumed
    }

    /** Replace handles that do not survive standby. */
    fun reacquire() {
        placement.reacquire()
        hands = emptyList()
        headTracking.reacquire()
    }

    /** Sample head and eyes, and seat or recover the origin if that is pending. */
    fun sampleHead(tick: Int): TrackedFrame? {
        acquireMissing(tick)
        val deviceState = headTracking.deviceState
        val trackingAvailable =
            session.isResumed() &&
                (deviceState == null || deviceState.trackingState == TrackingState.TRACKING)
        val perceived =
            headTracking.leftPose ?: deviceState?.devicePose?.takeIf { trackingAvailable }
        headTracking.viewHalfAngles()?.let(state.viewHalfAngles::set)

        // SpatialExternalSurface is under Compose's recommended root, whose scale/pose
        // are independent of ActivitySpace. Always target the actual surface parent.
        val root = state.deskSpace.get().liveOrNull()
        if (root == null) {
            state.palm.interaction.panel = null
            onSkipped()
            state.input.pointerControl.clear()
            return null
        }
        // A detached Compose root can still be returned by SceneCore until its
        // replacement is parented. Skip that frame instead of treating it as live.
        val coordinates =
            recoverGestureFrame(onSkipped) {
                frameConversion {
                    val scale =
                        session.scene.perceptionSpace.transformVectorTo(Vector3.Right, root).length
                    scale to perceived?.let { deskPose(session, root, it) }
                }
            } ?: return null
        val (unitsPerMeter, candidateHead) = coordinates
        if (!unitsPerMeter.isFinite() || unitsPerMeter <= 0f) {
            onSkipped()
            return null
        }
        handTracking.unitsPerMeter = unitsPerMeter
        handTracking.nowMs = SystemClock.uptimeMillis()
        handTracking.pinched.clear()
        val candidateReference = candidateHead?.toWorkspacePose()
        state.displayHead.set(candidateReference)
        val reliable =
            updatePlacement(candidateReference, perceived, trackingAvailable, unitsPerMeter)
        val head = candidateHead?.takeIf { reliable }
        // Head quality controls follow, not availability of independently tracked hands.
        if (!reliable) follow.release()
        val eyeRays =
            recoverGestureFrame(onSkipped) {
                eyeTracking.rays(root, deviceState?.devicePose.takeIf { trackingAvailable })
            } ?: return null
        val hudReading = readsDiagnostics(eyeRays, unitsPerMeter)
        val desktopGuideRange = desktopGuideRange(candidateHead, unitsPerMeter)
        handTracking.desktopSphereRadius = desktopGuideRange
        connection.detailDebug(state.workspace.viewDetailDebug, state.workspace.showResources)
        handTracking.points.clear()
        head?.let(::publishHeadPoints)
        if (!publishViewer(root, perceived, reliable)) return null
        return TrackedFrame(
            root,
            unitsPerMeter,
            deviceState,
            perceived,
            head,
            reliable,
            eyeRays,
            hudReading,
            desktopGuideRange,
        )
    }

    /** Sample the hands, and tell the pinch capture which ones to observe from now on. */
    fun sampleHands(frame: TrackedFrame, tick: Int): WorkspaceHandFrame? {
        sampledHands.set(hands)
        return recoverGestureFrame(onSkipped) {
            handFrames.sample(
                hands,
                frame.root,
                frame.perceived,
                tick % 100 == 0,
                state.palm.interaction.hostSide,
                state.workspace.pinchThresholds,
                handTracking,
            ) { allowed, quality ->
                state.palm.inputEpoch = state.palm.inputEpoch.update(allowed)
                for (side in quality.rejected) state.input.pointerControl.rejectHand(side)
            }
        }
    }

    fun logPalmGaze(frame: TrackedFrame, hits: Int) {
        Log.i(
            "Floatdesk",
            "panel gaze resources=${eyeTracking.count} tracked=${eyeTracking.tracked} open=${eyeTracking.open} device=${frame.deviceState?.trackingState} rays=${frame.eyeRays.size} hits=$hits",
        )
    }

    private fun acquireMissing(tick: Int) {
        if (hands.size < 2 && tick % 50 == 1) {
            hands =
                listOfNotNull(
                    trackingResult { "LEFT" to Hand.left(session) }.getOrNull(),
                    trackingResult { "RIGHT" to Hand.right(session) }.getOrNull(),
                )
        }
        if (tick % 25 == 1) headTracking.retryMissing()
    }

    private fun updatePlacement(
        candidate: WorkspacePose?,
        perceived: Pose?,
        trackingAvailable: Boolean,
        unitsPerMeter: Float,
    ): Boolean =
        placement.update(
            handTracking.nowMs,
            candidate,
            perceived?.toWorkspacePose(),
            trackingAvailable,
            unitsPerMeter,
            state.viewHalfAngles::get,
            { state.workspace },
            { state.pendingOriginSeat },
            onWorkspace = { state.workspace = it },
            onRecovered = {
                follow.release()
                state.cancelGrabs()
            },
            onSeated = { inFront ->
                if (inFront) follow.settle()
                state.pendingOriginSeat = null
                state.input.originInteraction.clear()
                state.input.originInteraction.pendingDownAt = null
                state.cancelGrabs()
                state.input.pointerControl.clear()
                state.input.manipulating = false
                follow.release()
                state.windowSelection.dismiss(handTracking.nowMs)
                state.windowSelection.inPlaceWindow = null
            },
        )

    private fun readsDiagnostics(
        eyeRays: List<Pair<FloatArray, FloatArray>>,
        unitsPerMeter: Float,
    ): Boolean {
        val head = state.displayHead.get() ?: return false
        val workspace = state.workspace
        fun inHeadMeters(point: FloatArray) =
            viewerInMonitor(point, head.position, head.rotation)
                .map { it / unitsPerMeter }
                .toFloatArray()
        return eyeRays.any { (origin, direction) ->
            val local = inHeadMeters(origin)
            val end = inHeadMeters(add(origin, direction))
            hudGaze.hit(
                local,
                subtract(end, local),
                state.viewHalfAngles.get()[0],
                state.viewHalfAngles.get()[1],
                workspace.showResources && workspace.viewDetailDebug,
                workspace.viewDetailDebug || workspace.layoutModeActive,
                workspace.sphericalWarp,
            )
        }
    }

    private fun desktopGuideRange(candidateHead: Pose?, unitsPerMeter: Float): Float? {
        val desktop = state.panes.submittedSurfaces.desktop(0) ?: return null
        val eye =
            handTracking.points["VIEWER"] ?: candidateHead?.translation?.toArray() ?: return null
        val localEye = viewerInMonitor(eye, desktop.pose.position, desktop.pose.rotation)
        val mesh = desktop.mesh
        val range =
            if (mesh != null) mesh.innerRadius - distance(localEye, mesh.eye)
            else
                distance(
                    localEye,
                    floatArrayOf(
                        localEye[0].coerceIn(-desktop.width * .5f, desktop.width * .5f),
                        localEye[1].coerceIn(-desktop.height * .5f, desktop.height * .5f),
                        0f,
                    ),
                )
        return range.takeIf { it > .02f * unitsPerMeter }
    }

    private fun publishHeadPoints(head: Pose) {
        val points = handTracking.points
        points["HEAD"] = head.translation.toArray()
        val q = head.rotation
        points["VIEW_DIRECTION"] =
            floatArrayOf(
                -2f * (q.x * q.z + q.w * q.y),
                2f * (q.w * q.x - q.y * q.z),
                -1f + 2f * (q.x * q.x + q.y * q.y),
            )
    }

    /** Publish the point between the eyes. Returns false when the frame must be abandoned. */
    private fun publishViewer(root: Entity, perceived: Pose?, reliable: Boolean): Boolean {
        val points = handTracking.points
        // A sphere can be equidistant from one point: use the midpoint between the eyes.
        val rightEye = headTracking.rightPose
        val viewer =
            if (perceived != null && rightEye != null)
                Pose((perceived.translation + rightEye.translation) * 0.5f)
            else perceived
        if (viewer != null && reliable) {
            points["VIEWER"] =
                recoverGestureFrame(onSkipped) {
                    frameConversion { deskPose(session, root, viewer) }.translation.toArray()
                } ?: return false
        }
        state.displayHead
            .get()
            ?.takeIf { reliable }
            ?.let { reference ->
                state.magnifierViewer.set(
                    WorkspacePose(
                        points["VIEWER"]?.copyOf() ?: reference.position,
                        reference.rotation,
                    )
                )
                if (!state.magnifierViewerReady) state.magnifierViewerReady = true
            }
        return true
    }
}
