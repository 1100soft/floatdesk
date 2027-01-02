package dev.floatdesk.client.workspace

import dev.floatdesk.client.geometry.viewerInMonitor
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private fun inverseRotation(q: FloatArray) = floatArrayOf(-q[0], -q[1], -q[2], q[3])

private fun unitLayoutRotation(q: FloatArray): FloatArray {
    val norm = kotlin.math.sqrt(q.sumOf { it.toDouble() * it })
    return if (!norm.isFinite() || norm < 1e-6) Pose().rotation
    else FloatArray(4) { (q[it] / norm).toFloat() }
}

private fun composeLayoutRotation(left: FloatArray, right: FloatArray): FloatArray {
    val a = unitLayoutRotation(left)
    val b = unitLayoutRotation(right)
    return unitLayoutRotation(
        floatArrayOf(
            a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
            a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
            a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
            a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
        )
    )
}

/**
 * Map poses between origin frames, scaling positions in tracking units and preserving orientation.
 */
internal fun originTransform(from: Pose, to: Pose, scale: Float = 1f): (Pose) -> Pose {
    val delta = composeLayoutRotation(to.rotation, inverseRotation(from.rotation))
    val inverseDelta = inverseRotation(delta)
    return { pose ->
        val rotated = viewerInMonitor(pose.position, from.position, inverseDelta)
        Pose(
            FloatArray(3) { to.position[it] + rotated[it] * scale },
            composeLayoutRotation(delta, pose.rotation),
        )
    }
}

/** Reset and explicit Follow carry the environment along with its origin. */
internal fun WorkspaceFile.moveLayoutOrigin(target: Pose, scale: Float = 1f): WorkspaceFile {
    val origin = layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: return this
    val transform = originTransform(origin, target, scale)
    fun move(screen: MonitorPlacement) =
        screen.copy(
            pose = transform(screen.pose),
            physicalWidthM = screen.physicalWidthM * scale,
            physicalHeightM = screen.physicalHeightM * scale,
        )
    val moved =
        layouts.mapValues { (_, screens) -> screens.map(::move).toMutableList() }.toMutableMap()
    return copy(
        layoutOrigin = target,
        desktopHome = desktopHome?.let(transform),
        cursorMapReference = cursorMapReference?.let(transform),
        layouts = moved,
        unfocusedDesktop = unfocusedDesktop?.let(::move),
        control = control.copy(pose = transform(control.pose)),
    )
}

/** The seat in the space of the layout origin, which placements are saved in. */
internal fun WorkspaceFile.localSeat(units: Float) =
    Pose(
        layoutSeat.position(farthestDistanceM * units),
        layoutSeat.rotation.toFloatArray(),
    )

internal fun WorkspaceFile.workspaceSeat(units: Float): Pose? {
    val origin = layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: return null
    return originTransform(Pose(), origin)(localSeat(units))
}

/**
 * The rotation of an origin at [position]: facing the [seat] and upright by the seat's own axes.
 *
 * It depends only on the direction, so moving the origin around and back never leaves a roll
 * behind. Composing the shortest turns between directions does.
 */
internal fun levelOriginRotation(position: FloatArray, seat: Pose): FloatArray {
    val local = viewerInMonitor(position, seat.position, seat.rotation)
    val yaw = atan2(-local[0], -local[2]) / 2
    val pitch = atan2(local[1], hypot(local[0], local[2])) / 2
    val turned =
        composeLayoutRotation(
            floatArrayOf(0f, sin(yaw), 0f, cos(yaw)),
            floatArrayOf(sin(pitch), 0f, 0f, cos(pitch)),
        )
    return composeLayoutRotation(seat.rotation, turned)
}

/** Put the origin at [position] in the world, level for the saved seat. Objects stay put. */
internal fun WorkspaceFile.levelOriginAt(position: FloatArray, units: Float): Pose? =
    workspaceSeat(units)?.let { Pose(position.copyOf(), levelOriginRotation(position, it)) }

/** Seat the layout using the viewer's full tracked orientation. */
internal fun WorkspaceFile.seatOrigin(
    viewer: Pose,
    units: Float,
    priorUnits: Float,
): WorkspaceFile {
    if (!units.isFinite() || units <= 0f || !priorUnits.isFinite() || priorUnits <= 0f) return this
    val target = originTransform(localSeat(units), viewer)(Pose())
    val seated = moveLayoutOrigin(target, units / priorUnits)
    return if (seated === this) this else seated.copy(referenceUnitsPerMeter = units)
}

/** Carry the pre-loss view into the recovered tracking frame without choosing a new seat. */
internal fun WorkspaceFile.recoverOrigin(
    previousViewer: Pose,
    viewer: Pose,
    units: Float,
    priorUnits: Float,
): WorkspaceFile {
    val origin = layoutOrigin ?: return this
    if (!units.isFinite() || units <= 0f || !priorUnits.isFinite() || priorUnits <= 0f) return this
    val scale = units / priorUnits
    val target = originTransform(previousViewer, viewer, scale)(origin)
    return moveLayoutOrigin(target, scale).copy(referenceUnitsPerMeter = units)
}

/**
 * Center the origin's sightline by rotating the entire arrangement about its seat. An origin that
 * is level for the seat ends up level for the viewer.
 */
internal fun WorkspaceFile.resetDesktopAroundSeat(
    viewer: Pose,
    units: Float,
    priorUnits: Float = units,
): WorkspaceFile {
    if (!units.isFinite() || units <= 0f) return this
    val seat = localSeat(units)
    val originInSeat = viewerInMonitor(FloatArray(3), seat.position, seat.rotation)
    val sweep = inverseRotation(levelOriginRotation(originInSeat, Pose()))
    return seatOrigin(
        viewer.copy(rotation = composeLayoutRotation(viewer.rotation, sweep)),
        units,
        priorUnits,
    )
}

internal fun LayoutSeat.rebase(from: Pose, to: Pose, farthest: Float, units: Float): LayoutSeat {
    val distance = farthest * units
    val seat = Pose(FloatArray(3) { offset[it] * distance }, rotation.toFloatArray())
    val world = originTransform(Pose(), from)(seat)
    val local = originTransform(to, Pose())(world)
    return LayoutSeat(List(3) { local.position[it] / distance }, local.rotation.toList())
}

/** Dragging the axes changes coordinates while world-space object poses stay put. */
internal fun WorkspaceFile.rebaseLayoutOrigin(target: Pose, units: Float): WorkspaceFile {
    val origin = layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: return this
    fun rebase(record: FixedMagnifierPlacement) =
        rebaseSupportingPlacement(record, origin, target, units)
    return copy(
        layoutOrigin = target,
        layoutSeat = layoutSeat.rebase(origin, target, farthestDistanceM, units),
        fixedMagnifiers = fixedMagnifiers.map(::rebase),
        systemPanels = systemPanels.map(::rebase),
        referencePlacement = referencePlacement?.let(::rebase),
    )
}

internal fun rebaseSupportingPlacement(
    record: FixedMagnifierPlacement,
    old: Pose,
    next: Pose,
    units: Float,
): FixedMagnifierPlacement {
    val toWorld = originTransform(Pose(), old)
    val toLocal = originTransform(next, Pose())
    val scaled = record.pose.copy(position = FloatArray(3) { record.pose.position[it] * units })
    val local = toLocal(toWorld(scaled))
    return record.copy(pose = local.copy(position = FloatArray(3) { local.position[it] / units }))
}
