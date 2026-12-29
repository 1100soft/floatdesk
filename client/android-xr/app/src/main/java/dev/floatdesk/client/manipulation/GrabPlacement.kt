package dev.floatdesk.client.manipulation

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.dot
import dev.floatdesk.client.geometry.midpoint
import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.quaternionBetween
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.input.pointerSurfacePoint
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose

/** Shorter spans between the two contacts do not define a usable direction. */
private const val MIN_CONTACT_SPAN = .02f

/** The hands must be this far apart, in physical meters, when a pair locks. */
private const val MIN_LOCK_HAND_SPAN_M = .09f

/** Smallest angle between the two contacts as seen by the viewer. */
private const val MIN_CONTACT_ANGLE_DEGREES = 5.0

/**
 * One rigid transform of the screen. The two grabbed pixels are [localLeft] and [localRight], in
 * the space of the surface. [targetLeft] and [targetRight] are where those pixels have to be, in
 * the space of the workspace root. Scale is the ratio of the two spans, rotation is the smallest
 * turn that maps one span onto the other, and the center is whatever puts the middle of the pixels
 * on the middle of the targets.
 *
 * [referenceRotation], [baseWidth] and [baseHeight] describe the surface when it was grabbed.
 * Returns null when either span is too short.
 */
internal fun placeGrabbed(
    localLeft: FloatArray,
    localRight: FloatArray,
    targetLeft: FloatArray,
    targetRight: FloatArray,
    referenceRotation: FloatArray,
    baseWidth: Float,
    baseHeight: Float,
    current: MonitorPlacement,
): MonitorPlacement? {
    val localSpan = subtract(localRight, localLeft)
    val targetSpan = subtract(targetRight, targetLeft)
    val localLength = distance(localLeft, localRight)
    val targetLength = distance(targetLeft, targetRight)
    if (localLength < MIN_CONTACT_SPAN || targetLength < MIN_CONTACT_SPAN) return null
    // A similarity transform must preserve both endpoints. Size clamps here make them slide.
    val scale = targetLength / localLength
    val initialSpan = rotateVector(referenceRotation, localSpan[0], localSpan[1], localSpan[2])
    // Transport the previous orientation, avoiding a roll flip when the span passes 180 degrees.
    // Two endpoints do not constrain twist about their connecting line.
    val turn = quaternionBetween(initialSpan, targetSpan)
    val rotation = multiplyQuaternion(turn, referenceRotation)
    val localMid = midpoint(localLeft, localRight)
    val rotatedMid =
        rotateVector(rotation, localMid[0] * scale, localMid[1] * scale, localMid[2] * scale)
    val center = subtract(midpoint(targetLeft, targetRight), rotatedMid)
    return current.copy(
        pose = Pose(center, rotation),
        physicalWidthM = baseWidth * scale,
        physicalHeightM = baseHeight * scale,
    )
}

/**
 * True when the two contacts are far enough apart to grab. The limit is an angle at the viewer, so
 * it does not depend on the size or distance of the desktop.
 */
internal fun grabContactsSeparated(
    placement: MonitorPlacement,
    left: FloatArray,
    right: FloatArray,
    tracking: GrabTracking,
    mesh: MonitorMesh?,
): Boolean {
    val eye =
        tracking.points["VIEWER"]
            ?: tracking.points["HEAD"]
            ?: mesh?.eye?.let { transformPoint(placement.pose, it) }
            ?: return false
    val a = subtract(transformPoint(placement.pose, left), eye)
    val b = subtract(transformPoint(placement.pose, right), eye)
    val denominator = distance(a, floatArrayOf(0f, 0f, 0f)) * distance(b, floatArrayOf(0f, 0f, 0f))
    return denominator > 1e-8f &&
        dot(a, b) / denominator <=
            kotlin.math.cos(Math.toRadians(MIN_CONTACT_ANGLE_DEGREES)).toFloat()
}

/**
 * The fixed relation between the hands and a grabbed surface, taken when the pair locks.
 *
 * The hands hold a miniature of the surface. [handLeft] and [handRight] are the pinch points and
 * [left] and [right] the grabbed points of the surface at that moment, all in the space of the
 * workspace root. [gain] is the size of the surface relative to the miniature and [alignment] turns
 * a direction between the hands into one on the surface.
 */
internal class GrabMapping(
    val handLeft: FloatArray,
    val handRight: FloatArray,
    val left: FloatArray,
    val right: FloatArray,
    val gain: Float,
    val alignment: FloatArray,
) {
    /** Where the left contact has to be when the left hand is at [hand]. */
    fun leftTarget(hand: FloatArray) = target(handLeft, hand, left)

    /** Where the right contact has to be when the right hand is at [hand]. */
    fun rightTarget(hand: FloatArray) = target(handRight, hand, right)

    private fun target(start: FloatArray, now: FloatArray, contact: FloatArray): FloatArray {
        val delta = subtract(now, start)
        return add(
            contact,
            rotateVector(alignment, delta[0] * gain, delta[1] * gain, delta[2] * gain),
        )
    }

    /** The place in the miniature between the hands of a [point] on the surface. */
    fun miniature(point: FloatArray): FloatArray {
        val inverse = floatArrayOf(-alignment[0], -alignment[1], -alignment[2], alignment[3])
        val delta = subtract(point, left)
        return add(
            handLeft,
            rotateVector(inverse, delta[0] / gain, delta[1] / gain, delta[2] / gain),
        )
    }
}

/**
 * The mapping for a grab at the surface points [left] and [right], or null when this pair may not
 * lock. Preview and activation both use it, so they agree on what can be grabbed and how it moves.
 */
internal fun grabMapping(
    placement: MonitorPlacement,
    left: FloatArray,
    right: FloatArray,
    tracking: GrabTracking,
    mesh: MonitorMesh?,
): GrabMapping? {
    val handLeft = tracking.points["LEFT"] ?: return null
    val handRight = tracking.points["RIGHT"] ?: return null
    val handSpan = distance(handLeft, handRight)
    if (
        !grabContactsSeparated(placement, left, right, tracking, mesh) ||
            handSpan < MIN_LOCK_HAND_SPAN_M * tracking.unitsPerMeter
    )
        return null
    val worldLeft = transformPoint(placement.pose, left)
    val worldRight = transformPoint(placement.pose, right)
    return GrabMapping(
        handLeft.copyOf(),
        handRight.copyOf(),
        worldLeft,
        worldRight,
        distance(left, right) / handSpan,
        quaternionBetween(subtract(handRight, handLeft), subtract(worldRight, worldLeft)),
    )
}

/** The corners of a flat surface in its own space, clockwise from the top left. */
internal fun surfaceCorners(placement: MonitorPlacement): List<FloatArray> {
    val w = placement.physicalWidthM / 2f
    val h = placement.physicalHeightM / 2f
    return listOf(
        floatArrayOf(-w, h, 0f),
        floatArrayOf(w, h, 0f),
        floatArrayOf(w, -h, 0f),
        floatArrayOf(-w, -h, 0f),
    )
}

/** The guide of a possible grab on a [desktop], measured on the geometry that is presented. */
internal fun previewGrabGuide(
    placement: MonitorPlacement,
    desktop: SubmittedDesktop,
    left: PointerTarget,
    right: PointerTarget,
    tracking: GrabTracking,
): GrabGuide? {
    val presented =
        placement.copy(
            pose = desktop.pose,
            physicalWidthM = desktop.width,
            physicalHeightM = desktop.height,
        )
    return previewGrabGuide(
        presented,
        pointerSurfacePoint(left, desktop.width, desktop.height, desktop.mesh),
        pointerSurfacePoint(right, desktop.width, desktop.height, desktop.mesh),
        tracking,
        desktop.mesh,
    )
}

/**
 * The guide of a possible grab at the surface points [left] and [right], or null when the pair
 * could not lock.
 */
internal fun previewGrabGuide(
    placement: MonitorPlacement,
    left: FloatArray,
    right: FloatArray,
    tracking: GrabTracking,
    mesh: MonitorMesh?,
): GrabGuide? {
    val mapping = grabMapping(placement, left, right, tracking, mesh) ?: return null
    fun miniature(local: FloatArray) = mapping.miniature(transformPoint(placement.pose, local))
    val corners = surfaceCorners(placement).map(::miniature)
    return GrabGuide(
        corners,
        listOf(mapping.left, mapping.right),
        listOf(mapping.handLeft, mapping.handRight),
        tracking.unitsPerMeter,
        tracking.points["HEAD"],
        mesh?.outline?.map(::miniature) ?: corners,
    )
}
