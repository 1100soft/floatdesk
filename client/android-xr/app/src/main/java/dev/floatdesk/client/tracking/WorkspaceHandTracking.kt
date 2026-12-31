package dev.floatdesk.client.tracking

import android.util.Log
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.input.FingerPinch
import dev.floatdesk.client.input.HandAimPose
import dev.floatdesk.client.input.PinchThresholds
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.palm.PalmPanelState
import dev.floatdesk.client.surface.deskPose
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.surface.toArray
import dev.floatdesk.client.surface.toRuntimePose
import dev.floatdesk.client.surface.toWorkspacePose

/**
 * The usable hands of one frame, by side. [fingerTips] and the menus are in the space of the
 * workspace root, the rest in tracking space. [rawTracking] counts the tracked hands and [tracking]
 * those whose shape could be read.
 */
internal data class WorkspaceHandFrame(
    val quality: HandTrackingDecision,
    val palmCandidates: MutableMap<String, PalmPanelState>,
    val aimPoses: Map<String, HandAimPose>,
    val fingerTips: Map<String, FloatArray>,
    val mouseSamples: Map<String, FingerPinch>,
    val anyFist: Boolean,
    val anyOpen: Boolean,
    val palmShown: Boolean,
    val tracking: Int,
    val rawTracking: Int,
)

/** Collect joint poses and gesture inputs from the same native hand snapshot. */
internal class WorkspaceHandTracking(private val current: Session) {
    private val handQuality = HandTrackingQuality()
    private var lastHandRejection = emptySet<String>()
    private var lastHandOverlap = false

    fun sample(
        hands: List<Pair<String, Hand>>,
        root: Entity,
        perceived: Pose?,
        diagnostics: Boolean,
        panelHand: String?,
        thresholds: PinchThresholds,
        handTracking: GrabTracking,
        onQuality: (Boolean, HandTrackingDecision) -> Unit,
    ): WorkspaceHandFrame {
        var anyFist = false
        var anyOpen = false
        var palmShown = false
        val palmCandidates = mutableMapOf<String, PalmPanelState>()
        val aimPoses = mutableMapOf<String, HandAimPose>()
        val fingerTips = mutableMapOf<String, FloatArray>()
        val mouseSamples = mutableMapOf<String, FingerPinch>()
        val handStates = hands.map { (side, hand) ->
            val state = hand.state.value
            Triple(side, state, snapshotHandJoints(state))
        }
        val handSamples =
            handStates
                .mapNotNull { (side, state, joints) ->
                    if (state.trackingState != TrackingState.TRACKING) null
                    else {
                        val wrist = joints[HandJointType.WRIST]
                        val palm = joints[HandJointType.PALM]
                        val thumb = joints[HandJointType.THUMB_TIP]
                        val index = joints[HandJointType.INDEX_TIP]
                        val middle = joints[HandJointType.MIDDLE_TIP]
                        if (
                            wrist == null ||
                                palm == null ||
                                thumb == null ||
                                index == null ||
                                middle == null
                        )
                            null
                        else {
                            val q = wrist.rotation
                            side to
                                HandTrackingSample(
                                    wrist.translation.toArray(),
                                    palm.translation.toArray(),
                                    thumb.translation.toArray(),
                                    index.translation.toArray(),
                                    middle.translation.toArray(),
                                    floatArrayOf(q.x, q.y, q.z, q.w),
                                )
                        }
                    }
                }
                .toMap()
        val quality = handQuality.update(handTracking.nowMs, handSamples)
        val allowed = quality.rejected.isEmpty() && handSamples.isNotEmpty()
        onQuality(allowed, quality)
        if (quality.rejected != lastHandRejection || quality.overlapping != lastHandOverlap) {
            Log.i(
                "Floatdesk",
                "hand quality rejected=${quality.rejected} overlap=${quality.overlapping} owner=${quality.continuousOwner} reasons=${quality.reasons}",
            )
            lastHandRejection = quality.rejected
            lastHandOverlap = quality.overlapping
        }
        var tracking = 0
        var rawTracking = 0
        for ((side, state, joints) in handStates) {
            if (state.trackingState == TrackingState.TRACKING) rawTracking++
            if (side in quality.rejected || side !in handSamples) continue
            if (state.trackingState == TrackingState.TRACKING) {
                joints[HandJointType.WRIST]?.let { pose ->
                    val q = pose.rotation
                    aimPoses[side] =
                        HandAimPose(pose.translation.toArray(), floatArrayOf(q.x, q.y, q.z, q.w))
                }
                val thumb = joints[HandJointType.THUMB_TIP]?.translation
                val index = joints[HandJointType.INDEX_TIP]?.translation
                val middle = joints[HandJointType.MIDDLE_TIP]?.translation
                if (thumb != null && index != null && middle != null) {
                    val q = perceived?.rotation
                    val quaternion =
                        if (q == null) floatArrayOf(0f, 0f, 0f, 1f)
                        else floatArrayOf(q.x, q.y, q.z, q.w)
                    mouseSamples[side] =
                        FingerPinch(
                            distance(thumb, index),
                            distance(thumb, middle),
                            (joints[HandJointType.PALM]?.translation
                                    ?: joints[HandJointType.WRIST]?.translation)
                                ?.toArray(),
                            rotateVector(quaternion, 1f, 0f, 0f),
                            rotateVector(quaternion, 0f, 1f, 0f),
                            joints[HandJointType.RING_TIP]?.let {
                                distance(thumb, it.translation)
                            } ?: Float.POSITIVE_INFINITY,
                        )
                }
                if (thumb != null && index != null) {
                    if (thresholds.indexClosed(side, distance(thumb, index)))
                        handTracking.pinched.add(side)
                    handTracking.points[side] =
                        frameConversion { deskPose(current, root, Pose((thumb + index) * 0.5f)) }
                            .translation
                            .toArray()
                    fingerTips[side] =
                        frameConversion { deskPose(current, root, Pose(index)) }
                            .translation
                            .toArray()
                }
                palmControls(state, perceived, side, diagnostics, panelHand == side, joints)?.let {
                    palmCandidates[side] =
                        it.copy(
                            pose =
                                frameConversion { deskPose(current, root, it.pose.toRuntimePose()) }
                                    .toWorkspacePose(),
                            unitsPerMeter = handTracking.unitsPerMeter,
                        )
                }
            }
            val read = readHand(state, joints)
            if (read == null) continue
            tracking += 1
            if (read.fist) anyFist = true
            if (read.open) anyOpen = true
            if (palmCandidates.isNotEmpty()) palmShown = true
        }
        return WorkspaceHandFrame(
            quality,
            palmCandidates,
            aimPoses,
            fingerTips,
            mouseSamples,
            anyFist,
            anyOpen,
            palmShown,
            tracking,
            rawTracking,
        )
    }
}
