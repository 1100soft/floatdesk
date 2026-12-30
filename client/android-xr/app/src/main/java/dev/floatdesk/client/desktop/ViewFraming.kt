// The math of panning and zooming the desktop outside Layout. Nothing here is saved: the results
// are temporary framings like the one of Focus.
package dev.floatdesk.client.desktop

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.desktopSphericalMesh
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.dot
import dev.floatdesk.client.geometry.monitorProjectionCenter
import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.sphericalFlatPoint
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.pane.lateralHandDelta
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/** Largest size of a zoomed desktop, as a multiple of its authored size. */
private const val MaxZoom = 8f

/** Farthest the desktop turns up or down, in radians. Beyond it left and right lose their sense. */
private const val MaxPitch = 1.4f

/** Least share of a flat desktop's normal in a direction that can still place it. */
private const val MinPlaneSlope = .1f

/** The desktop during a zoom: its pose in desk space, and the scale of its unchanged surface. */
internal data class DesktopPreview(val pose: Pose, val scale: Float)

/**
 * The desktop as it was when a view gesture took hold, and what the gesture may do with it.
 *
 * Everything is in desk space, in scene units. [contact] is the held point on the presented
 * surface, and [contactU] and [contactV] its image coordinates. [mesh] is the presented curve, or
 * null for a flat desktop. [authored] is the placement outside any temporary framing. The rotation
 * of [home] says what level means, and its position always stays covered by the desktop, so that
 * the desktop can never be lost.
 */
internal class ViewGrip(
    val placement: MonitorPlacement,
    val authored: MonitorPlacement,
    val home: Pose,
    val eye: FloatArray,
    val contact: FloatArray,
    val contactU: Float,
    val contactV: Float,
    val mesh: MonitorMesh?,
)

/**
 * The direction from the eye to where the hand has carried the held point. The point follows the
 * hand's movement across the line of sight, seen at the same angle, times [speed]. A negative speed
 * moves it the other way.
 */
internal fun ViewGrip.draggedDirection(
    handStart: FloatArray,
    hand: FloatArray,
    speed: Float,
    unitsPerMeter: Float,
): FloatArray {
    val sight = subtract(contact, eye)
    val reach = distance(eye, handStart).coerceAtLeast(.1f * unitsPerMeter)
    val gain = distance(contact, eye) / reach * speed
    val lateral = lateralHandDelta(subtract(hand, handStart), normalize3(sight))
    return normalize3(FloatArray(3) { sight[it] + lateral[it] * gain })
}

/**
 * The desktop with the held point in this [direction] from the eye, or null when it cannot be
 * there. A curved desktop turns around the eye, so its mesh stays right, and a flat one slides in
 * its plane.
 */
internal fun ViewGrip.panned(direction: FloatArray): MonitorPlacement? =
    placement.withPointAt(contact, direction, eye, home.rotation, mesh != null)?.let {
        keepHomeCovered(it, eye)
    }

/** Size factor for a hand that has moved [forwardM] meters away from the wearer. */
internal fun zoomFactor(forwardM: Float, travelM: Float, reversed: Boolean): Float =
    2f.pow((if (reversed) -forwardM else forwardM) / travelM)

/**
 * [factor] limited so that the desktop is never smaller than authored, or than it was, and never
 * larger than [MaxZoom].
 */
internal fun ViewGrip.boundedZoom(factor: Float): Float {
    val zoom = placement.physicalWidthM / authored.physicalWidthM
    if (!factor.isFinite() || !zoom.isFinite() || zoom <= 0f) return 1f
    return factor.coerceIn(minOf(1f, 1f / zoom), maxOf(1f, MaxZoom / zoom))
}

/** The unchanged surface scaled around the held point, which stands in for the zoomed desktop. */
internal fun ViewGrip.zoomPreview(factor: Float): DesktopPreview =
    DesktopPreview(
        Pose(
            FloatArray(3) { contact[it] + (placement.pose.position[it] - contact[it]) * factor },
            placement.pose.rotation,
        ),
        factor,
    )

/**
 * The desktop zoomed by [factor], with the held point where it was. [viewer] is the eye now and
 * [minimumRadius] the nearest that the new curve may come to it.
 */
internal fun ViewGrip.zoomed(
    factor: Float,
    viewer: FloatArray,
    minimumRadius: Float,
): MonitorPlacement {
    val width = placement.physicalWidthM * factor
    val height = placement.physicalHeightM * factor
    if (mesh == null)
        return keepHomeCovered(
            placement.copy(
                pose = zoomPreview(factor).pose,
                physicalWidthM = width,
                physicalHeightM = height,
                freePose = true,
            ),
            viewer,
        )
    // Growing around the point on the sphere keeps the sphere. The held point then moves along it.
    val pose = placement.pose
    val center = placement.flatCenter()
    val shift =
        rotateVector(pose.rotation, center[0] * (1f - factor), center[1] * (1f - factor), 0f)
    val grown =
        placement.copy(
            pose = Pose(FloatArray(3) { pose.position[it] + shift[it] }, pose.rotation),
            physicalWidthM = width,
            physicalHeightM = height,
            freePose = true,
        )
    val focus = mesh.focus ?: mesh.center
    val curve =
        desktopSphericalMesh(
            width,
            height,
            viewerInMonitor(viewer, grown.pose.position, grown.pose.rotation),
            grown.flatCenter(),
            minimumRadius,
            focus[0] * width / mesh.width,
            focus[1] * height / mesh.height,
        )
    val held =
        curve.project(
            monitorProjectionCenter(width, height, contactU, contactV),
            onTriangles = true,
        )
    val placed =
        grown.withPointAt(
            transformPoint(grown.pose, held),
            subtract(contact, viewer),
            viewer,
            home.rotation,
            curved = true,
        )
    return keepHomeCovered(placed ?: grown, viewer)
}

/** The flat point on the sphere, local to the desktop. */
private fun MonitorPlacement.flatCenter() =
    monitorProjectionCenter(physicalWidthM, physicalHeightM, viewCenterU, viewCenterV)

/** Pull a desktop back whose edge has passed [ViewGrip.home], so that the edge ends there. */
private fun ViewGrip.keepHomeCovered(next: MonitorPlacement, eye: FloatArray): MonitorPlacement {
    val pose = next.pose
    val direction = subtract(home.position, eye)
    val local = viewerInMonitor(eye, pose.position, pose.rotation)
    val end = viewerInMonitor(home.position, pose.position, pose.rotation)
    val localDirection = subtract(end, local)
    val center = next.flatCenter()
    val curve =
        if (mesh == null) null
        else
            desktopSphericalMesh(
                next.physicalWidthM,
                next.physicalHeightM,
                local,
                center,
                minimumRadius = 0f,
            )
    val flat =
        if (curve != null) sphericalFlatPoint(curve, localDirection)
        else if (abs(localDirection[2]) < 1e-6f) null
        else
            (-local[2] / localDirection[2]).let {
                floatArrayOf(
                    local[0] + localDirection[0] * it,
                    local[1] + localDirection[1] * it,
                )
            }
    if (flat == null) return next
    val halfWidth = next.physicalWidthM * .5f
    val halfHeight = next.physicalHeightM * .5f
    val inside =
        floatArrayOf(
            flat[0].coerceIn(-halfWidth, halfWidth),
            flat[1].coerceIn(-halfHeight, halfHeight),
            0f,
        )
    if (inside[0] == flat[0] && inside[1] == flat[1]) return next
    val edge = transformPoint(pose, curve?.project(inside) ?: inside)
    return next.withPointAt(edge, direction, eye, home.rotation, curve != null) ?: next
}

/**
 * This desktop moved so that [point] on it lies in this [direction] from the [eye], or null when a
 * flat one cannot reach that far. [level] is the rotation without yaw and pitch.
 */
private fun MonitorPlacement.withPointAt(
    point: FloatArray,
    direction: FloatArray,
    eye: FloatArray,
    level: FloatArray,
    curved: Boolean,
): MonitorPlacement? {
    val position: FloatArray
    val rotation: FloatArray
    if (curved) {
        rotation = levelRotation(pose.rotation, subtract(point, eye), direction, level)
        val turn = multiplyQuaternion(rotation, inverted(pose.rotation))
        val offset = subtract(pose.position, eye)
        val turned = rotateVector(turn, offset[0], offset[1], offset[2])
        position = FloatArray(3) { eye[it] + turned[it] }
    } else {
        val normal = rotateVector(pose.rotation, 0f, 0f, 1f)
        val unit = normalize3(direction)
        val slope = dot(unit, normal)
        val depth = dot(subtract(point, eye), normal)
        if (abs(slope) < MinPlaneSlope || slope * depth <= 0f) return null
        rotation = pose.rotation
        position =
            FloatArray(3) { pose.position[it] + eye[it] + unit[it] * (depth / slope) - point[it] }
    }
    if (!position.all { it.isFinite() } || !rotation.all { it.isFinite() }) return null
    return copy(pose = Pose(position, rotation), freePose = true)
}

/**
 * The rotation that takes the direction [from], seen on a desktop with [rotation], to the direction
 * [to].
 *
 * It is made of yaw and pitch in the axes of [level] only. Chaining the shortest turns instead
 * would roll the desktop a little more with every pan.
 */
private fun levelRotation(
    rotation: FloatArray,
    from: FloatArray,
    to: FloatArray,
    level: FloatArray,
): FloatArray {
    fun local(quaternion: FloatArray, vector: FloatArray): FloatArray {
        val unit = normalize3(vector)
        return rotateVector(inverted(quaternion), unit[0], unit[1], unit[2])
    }
    val held = local(rotation, from)
    val wanted = local(level, to)
    val reach = hypot(held[1], held[2]).coerceAtLeast(.0001f)
    val pitch =
        (asin((wanted[1] / reach).coerceIn(-1f, 1f)) - atan2(held[1], -held[2])).coerceIn(
            -MaxPitch,
            MaxPitch,
        )
    val pitchedZ = held[1] * sin(pitch) + held[2] * cos(pitch)
    val yaw = atan2(-wanted[0], -wanted[2]) - atan2(-held[0], -pitchedZ)
    return multiplyQuaternion(
        level,
        multiplyQuaternion(
            floatArrayOf(0f, sin(yaw / 2), 0f, cos(yaw / 2)),
            floatArrayOf(sin(pitch / 2), 0f, 0f, cos(pitch / 2)),
        ),
    )
}

private fun inverted(rotation: FloatArray) =
    floatArrayOf(-rotation[0], -rotation[1], -rotation[2], rotation[3])
