// Shows an older curve where the desktop is placed now, while its image slides along the sphere.
package dev.floatdesk.client.desktop

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.monitorProjectionCenter
import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.quaternionBetween
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.workspace.MonitorPlacement
import kotlin.math.hypot

/**
 * Farthest a curve may slide from the center of its map and still stand in for a new one, in
 * radians at the eye. The image is squeezed around a point that is farther out: here by a sixth,
 * and at a right angle already by a third.
 */
private const val MaxSlide = 1f

/** Where to put a curve, in desk space: a position in scene units and a unit quaternion. */
internal class CanvasFit(val position: FloatArray, val rotation: FloatArray)

/**
 * Where this curve looks most like the one of the [placement], which has the same size but may be
 * centered on another point of the image.
 *
 * That point is put where the placement has it, facing the eye, and with its axes along the
 * placement's. The curve turns around the eye for that, so its distance stays the same. The result
 * is the pose of the placement itself if the curve is already centered there. After a long slide
 * the parts far from that point are tilted a little against a new curve.
 */
internal fun MonitorMesh.fitTo(placement: MonitorPlacement): CanvasFit {
    val target = placement.flatCenter()
    val pose = placement.pose
    if (center.contentEquals(target)) return CanvasFit(pose.position, pose.rotation)
    val outward = normalize3(subtract(project(target), eye))
    val point = FloatArray(3) { eye[it] + outward[it] * radius }
    val facing = FloatArray(3) { -outward[it] }
    // Carry the axes along the sphere as the mesh does: from its center to its focus to the point.
    val turn =
        multiplyQuaternion(
            quaternionBetween(frameNormal, facing),
            quaternionBetween(normal, frameNormal),
        )
    val back = floatArrayOf(-turn[0], -turn[1], -turn[2], turn[3])
    val rotation = multiplyQuaternion(pose.rotation, back)
    val offset = rotateVector(rotation, point[0], point[1], point[2])
    return CanvasFit(subtract(transformPoint(pose, target), offset), rotation)
}

/**
 * Whether this curve can stand in for the one of the [placement] during a pan. It needs the same
 * size. A pan across an enlarged desktop goes farther than one curve can show. While the wearer
 * looks far to the side the curve's own center is that far from its map already, and staying as
 * near is then enough.
 */
internal fun MonitorMesh.standsInFor(placement: MonitorPlacement): Boolean {
    if (width != placement.physicalWidthM || height != placement.physicalHeightM) return false
    val map = focus ?: center
    fun slide(point: FloatArray) = hypot(point[0] - map[0], point[1] - map[1]) * radiansPerMeter
    return slide(placement.flatCenter()) <= maxOf(MaxSlide, slide(center))
}

/** The flat point on the sphere, local to the desktop. */
internal fun MonitorPlacement.flatCenter() =
    monitorProjectionCenter(physicalWidthM, physicalHeightM, viewCenterU, viewCenterV)
