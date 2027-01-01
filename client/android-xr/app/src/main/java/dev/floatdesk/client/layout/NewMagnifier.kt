// Where a new magnifier appears.
package dev.floatdesk.client.layout

import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.dot
import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.MaxMagnifiers
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.localSeat
import dev.floatdesk.client.workspace.workspaceSeat
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** The gap between a magnifier and its copy, in radians. About one degree. */
private const val CopyGap = .02f

/** The size of a magnifier as it is shown, in metres. It differs from the saved one by aspect. */
internal typealias ShownSize = Pair<Float, Float>

/**
 * Add the magnifier [id] as a copy of [sourceId], or of the newest magnifier if that is null. It
 * has the same size and the same turn towards the seat, and lies below the original. If there is a
 * magnifier already, it goes below that one.
 *
 * Nothing depends on the head, so a copy is never tilted unless the original is.
 */
internal fun WorkspaceFile.withCopiedMagnifier(
    id: String,
    sourceId: String?,
    shown: Map<String, ShownSize>,
): WorkspaceFile? {
    val source =
        fixedMagnifiers.firstOrNull { it.id == sourceId }
            ?: fixedMagnifiers.lastOrNull()
            ?: return null
    val seat = localSeat(1f).position
    val size = shown[source.id] ?: (source.widthM to source.heightM)
    val step = size.second / distance(source.pose.position, seat) + CopyGap
    val places = (1..MaxMagnifiers).map { turnedDown(source.pose, seat, step * it) }
    val free = places.firstOrNull { place ->
        fixedMagnifiers.none {
            covers(place, size, it, shown[it.id] ?: (it.widthM to it.heightM), seat)
        }
    }
    val copy = source.copy(id = id, pose = free ?: places.first())
    return copy(fixedMagnifiers = fixedMagnifiers + copy)
}

/**
 * Add the first magnifier, [record], in the default place of magnifiers below the desktop, in the
 * size that it has. Its [aspect] is that of its window.
 */
internal fun WorkspaceFile.withFirstMagnifier(
    record: FixedMagnifierPlacement,
    aspect: Float,
    units: Float,
): WorkspaceFile {
    val added = copy(fixedMagnifiers = fixedMagnifiers + record)
    val seat = workspaceSeat(units) ?: return added
    val seats =
        added.supportSeats(aspects = mapOf(record.id to aspect)).filter {
            it.id == record.id
        }
    return added
        .seatSupportObjects(seat, units, seats, resize = false, orientation = seat.rotation)
        .copy(cursorMapReference = cursorMapReference)
}

/**
 * [pose] after a turn around the [eye] by [angle] radians, downwards as the pane itself is turned.
 */
private fun turnedDown(pose: Pose, eye: FloatArray, angle: Float): Pose {
    val axis = rotateVector(pose.rotation, 1f, 0f, 0f)
    val half = sin(-angle / 2)
    val turn = floatArrayOf(axis[0] * half, axis[1] * half, axis[2] * half, cos(angle / 2))
    val ray = subtract(pose.position, eye)
    val turned = rotateVector(turn, ray[0], ray[1], ray[2])
    return Pose(
        FloatArray(3) { eye[it] + turned[it] },
        multiplyQuaternion(turn, pose.rotation),
    )
}

/** Whether a magnifier of [size] at [place] would overlap [other], seen from [eye]. */
private fun covers(
    place: Pose,
    size: ShownSize,
    other: FixedMagnifierPlacement,
    otherSize: ShownSize,
    eye: FloatArray,
): Boolean {
    val center = normalize3(subtract(place.position, eye))
    val ray = normalize3(subtract(other.pose.position, eye))
    val right = rotateVector(place.rotation, 1f, 0f, 0f)
    val up = rotateVector(place.rotation, 0f, 1f, 0f)
    val x = atan2(dot(ray, right), dot(ray, center))
    val y = asin(dot(ray, up).coerceIn(-1f, 1f))
    val range = distance(place.position, eye)
    val otherRange = distance(other.pose.position, eye)
    return abs(x) < (size.first / range + otherSize.first / otherRange) / 2 &&
        abs(y) < (size.second / range + otherSize.second / otherRange) / 2
}
