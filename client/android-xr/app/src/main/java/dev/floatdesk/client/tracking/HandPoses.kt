package dev.floatdesk.client.tracking

import android.util.Log
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.dot
import dev.floatdesk.client.palm.PalmPanelState
import dev.floatdesk.client.palm.firmFist
import dev.floatdesk.client.palm.openPalm
import dev.floatdesk.client.palm.palmNormal
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.surface.dot
import dev.floatdesk.client.surface.toArray
import dev.floatdesk.client.surface.toWorkspacePose

/**
 * The palm menu on this hand, or null when the palm is not shown to the face or the hand is not
 * open enough. Poses are in tracking space.
 */
internal fun palmControls(
    state: Hand.State,
    head: androidx.xr.runtime.math.Pose?,
    side: String,
    diagnostics: Boolean = false,
    allowMiddlePinch: Boolean = false,
    joints: Map<HandJointType, androidx.xr.runtime.math.Pose> = state.handJoints,
): PalmPanelState? {
    if (state.trackingState != TrackingState.TRACKING || head == null) return null
    val palm = joints[HandJointType.PALM] ?: return null
    val wrist = joints[HandJointType.WRIST]?.translation ?: return null
    val knuckle = joints[HandJointType.MIDDLE_PROXIMAL]?.translation ?: return null
    val toward = head.translation - palm.translation
    // OpenXR joint +Y points out of the back of the hand; -Y is the palm surface.
    // Use a signed test so showing the back of a hand cannot reveal the controls.
    val indexKnuckle = joints[HandJointType.INDEX_PROXIMAL]?.translation ?: return null
    val littleKnuckle = joints[HandJointType.LITTLE_PROXIMAL]?.translation ?: return null
    val planeNormal =
        palmNormal(
            wrist.toArray(),
            knuckle.toArray(),
            indexKnuckle.toArray(),
            littleKnuckle.toArray(),
            palm.down.toArray(),
        )
    val normal = Vector3(planeNormal[0], planeNormal[1], planeNormal[2])
    val span = distance(wrist, knuckle)
    val tips =
        listOf(
                HandJointType.INDEX_TIP,
                HandJointType.MIDDLE_TIP,
                HandJointType.RING_TIP,
                HandJointType.LITTLE_TIP,
            )
            .mapNotNull { joints[it]?.translation?.toArray() }
    val otherTips =
        listOf(HandJointType.INDEX_TIP, HandJointType.RING_TIP, HandJointType.LITTLE_TIP)
            .mapNotNull { joints[it]?.translation?.toArray() }
    val panelPinch =
        allowMiddlePinch &&
            otherTips.size == 3 &&
            otherTips.all { distance(it, wrist.toArray()) > span * 1.55f }
    val open = openPalm(wrist.toArray(), tips, span) || panelPinch
    val facing = dot(normal, toward.toNormalized())
    val inFront = dot(palm.translation - head.translation, head.forward)
    if (diagnostics)
        Log.i(
            "Floatdesk",
            "palm $side open=$open facing=$facing distance=${toward.length} front=$inFront",
        )
    if (!open || toward.length !in 0.15f..1.0f || inFront < 0.05f || facing < 0.5f) return null
    val up = knuckle - wrist
    val rotation = Quaternion.fromLookTowards(normal, up)
    val position = palm.translation + normal * 0.018f
    return PalmPanelState(side, androidx.xr.runtime.math.Pose(position, rotation).toWorkspacePose())
}

/** The shape of a hand. Both are false for a hand that is half open. */
internal data class HandRead(
    val fist: Boolean,
    val open: Boolean,
)

/** The shape of the hand, or null if it is not tracked well enough to tell. */
internal fun readHand(
    state: Hand.State,
    joints: Map<HandJointType, androidx.xr.runtime.math.Pose> = state.handJoints,
): HandRead? {
    if (state.trackingState != TrackingState.TRACKING) return null
    val palmPose = joints[HandJointType.PALM] ?: return null
    val wrist = joints[HandJointType.WRIST]?.translation ?: return null
    val palm = palmPose.translation
    val middle = joints[HandJointType.MIDDLE_TIP]?.translation ?: return null
    val knuckle = joints[HandJointType.MIDDLE_PROXIMAL]?.translation ?: return null
    val span = distance(wrist, knuckle)
    if (span < 0.025f || span > 0.15f) return null
    val tips =
        listOf(
                HandJointType.INDEX_TIP,
                HandJointType.MIDDLE_TIP,
                HandJointType.RING_TIP,
                HandJointType.LITTLE_TIP,
            )
            .mapNotNull { joints[it]?.translation }
    if (tips.size < 4) return null
    val reach = tips.map { distance(it, palm) }.average().toFloat()
    if (reach < 0.01f) return null
    val fist = firmFist(wrist.toArray(), palm.toArray(), tips.map { it.toArray() }, span)
    val open = tips.count { distance(it, wrist) > span * 1.65f } >= 3
    return HandRead(fist, open)
}
