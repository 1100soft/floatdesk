// Where the layout is in the room, so that it is still there after a restart or a short break.
package dev.floatdesk.client.workspace

import dev.floatdesk.client.geometry.distance
import kotlin.math.abs
import kotlin.math.acos

/** How long the wearer may be away for the layout to wait in its place, in milliseconds. */
private const val WaitMs = 5 * 60_000L

/** How far the eyes may be from the seat then, in meters. */
private const val SeatReachM = .4f

/** How far the layout may then be turned from where a reset would put it: 45 degrees. */
private const val FrontAngle = .7854f

/** Two readings of the start of the device agree within this time, in milliseconds. */
private const val BootToleranceMs = 60_000L

/**
 * A moment. [elapsed] counts since the device was started, sleep included, and [bootedAt] is when
 * that was by the wall clock. Both in milliseconds. The room has other coordinates after a start.
 */
internal data class RoomClock(val elapsed: Long, val bootedAt: Long)

/**
 * The [origin] of the layout in the room at a moment. The room is the perception space of the
 * headset, in meters. Unlike the activity's space it stays the same when the app is restarted.
 */
internal data class RoomPlacement(val origin: Pose, val clock: RoomClock)

/** One head pose in desk space and in the room. This is all that converts between the two. */
internal class RoomView(val head: Pose, val room: Pose, val unitsPerMeter: Float) {
    fun toRoom(pose: Pose) = originTransform(head, room, 1 / unitsPerMeter)(pose)

    fun toDesk(pose: Pose) = originTransform(room, head, unitsPerMeter)(pose)
}

/**
 * The layout back at [place] in the room, or null if it would not do there: too much time has
 * passed, or the wearer is not in the seat any more, or does not have the layout in front. [front]
 * is the same layout as a reset would place it now.
 */
internal fun WorkspaceFile.returnedTo(
    place: RoomPlacement,
    clock: RoomClock,
    view: RoomView,
    front: WorkspaceFile,
    priorUnits: Float,
): WorkspaceFile? {
    val units = view.unitsPerMeter
    val waited = clock.elapsed - place.clock.elapsed
    if (waited !in 0..WaitMs || abs(clock.bootedAt - place.clock.bootedAt) > BootToleranceMs)
        return null
    val origin = view.toDesk(place.origin)
    val returned = moveLayoutOrigin(origin, units / priorUnits).copy(referenceUnitsPerMeter = units)
    val seat = returned.workspaceSeat(units) ?: return null
    val ahead = front.layoutOrigin ?: return null
    val usable =
        distance(seat.position, view.head.position) <= SeatReachM * units &&
            angleBetween(origin.rotation, ahead.rotation) <= FrontAngle
    return returned.takeIf { usable }
}

/** Whether [other] is the same place, apart from the noise of tracking. */
internal fun Pose.nearlyAt(other: Pose) =
    distance(position, other.position) < .01f && angleBetween(rotation, other.rotation) < .01f

private fun angleBetween(a: FloatArray, b: FloatArray): Float =
    2 * acos(abs((0..3).sumOf { (a[it] * b[it]).toDouble() }).coerceAtMost(1.0)).toFloat()
