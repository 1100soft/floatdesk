package dev.floatdesk.client.workspace

import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.focusViewHalfAngles
import dev.floatdesk.client.geometry.quaternionBetween
import dev.floatdesk.client.geometry.viewHalfAngles
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.surface.distance

/** UI panel compositing plus ordered physical planes; all values are in meters. */
internal object ViewLayers {
    // The nearest layer defaults to the headset's ~0.9 m accommodation distance. Layers step evenly
    // in diopters between the user's nearest and farthest distances so neighbouring planes keep
    // their depth order.
    const val DefaultNearestM = .9f
    const val DefaultFarthestM = 1.2f
    const val MinNearestM = .6f
    const val MaxNearestM = 4.7f
    const val MinSpanM = .3f
    const val MaxFarthestM = 5f
    /** The palm menu is touched directly, so it stays at arm's length whatever the layers are. */
    const val PalmMenuDistanceM = .40f
    private const val Steps = 4
    @Volatile
    var nearestM = DefaultNearestM
        private set

    @Volatile
    var farthestM = DefaultFarthestM
        private set

    fun clampNearest(value: Float) =
        (if (value.isFinite()) value else DefaultNearestM).coerceIn(MinNearestM, MaxNearestM)

    fun clampFarthest(nearest: Float, value: Float) =
        (if (value.isFinite()) value else DefaultFarthestM).coerceIn(
            clampNearest(nearest) + MinSpanM,
            MaxFarthestM,
        )

    fun configure(nearest: Float, farthest: Float) {
        val near = clampNearest(nearest)
        nearestM = near
        farthestM = clampFarthest(near, farthest)
    }

    /** Layer [step] from 0 (nearest) to 4 (farthest), evenly spaced in diopters. */
    fun layer(step: Int, nearest: Float = nearestM, farthest: Float = farthestM): Float =
        distance(step.coerceIn(0, Steps).toFloat() / Steps, nearest, farthest)

    fun distance(depthFraction: Float, nearest: Float, farthest: Float): Float =
        1f / (1f / nearest + (1f / farthest - 1f / nearest) * depthFraction)

    val DiagnosticsDistanceM
        get() = layer(0)

    val ControlsDistanceM
        get() = layer(1)

    val ShellDistanceM
        get() = layer(2)

    val MagnifierDistanceM
        get() = layer(3)

    val DesktopDistanceM
        get() = layer(4)

    /** Size factor that keeps a fixed-size object on layer [step] at its default apparent size. */
    fun sizeScale(step: Int) = layer(step) / layer(step, DefaultNearestM, DefaultFarthestM)

    fun popupDistance(owner: Float, level: Int = 0): Float {
        val near = if (owner > ShellDistanceM) ShellDistanceM else DiagnosticsDistanceM
        return near + (owner - near) * Math.pow(.5, level.coerceAtMost(8) + 1.0).toFloat()
    }
}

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

private fun Pose.isUsableNear(viewer: Pose, units: Float): Boolean {
    val limit = ViewLayers.MaxFarthestM * 20 * units
    val normSquared = rotation.sumOf { it.toDouble() * it }
    return normSquared in .95..1.05 &&
        position.indices.all {
            position[it].isFinite() && kotlin.math.abs(position[it] - viewer.position[it]) <= limit
        }
}

internal fun MonitorPlacement.hasUsableGeometry(reference: Pose, units: Float): Boolean {
    val limit = ViewLayers.MaxFarthestM * 20 * units
    return pose.isUsableNear(reference, units) &&
        physicalWidthM in .001f..limit &&
        physicalHeightM in .001f..limit
}

/** Repair an invalid desktop without discarding valid settings or auxiliary positions. */
internal fun WorkspaceFile.repairDesktopPlacement(
    viewer: Pose,
    angles: FloatArray,
    units: Float,
): WorkspaceFile {
    val saved = layouts[activeLayout]?.firstOrNull() ?: return this
    val scale = referenceUnitsPerMeter ?: units
    val reference = workspaceSeat(scale) ?: viewer
    val valid =
        saved.hasUsableGeometry(reference, scale) &&
            desktopHome?.isUsableNear(reference, scale) != false
    if (valid) return this
    val specs =
        layouts[activeLayout].orEmpty().map {
            Triple(it.hostSourceId, it.pixelWidth, it.pixelHeight)
        }
    val fitted =
        fitDesktopInView(
            deskLayout(specs),
            viewer,
            angles[0],
            angles[1],
            units,
            sphericalWarp,
            centralView = true,
            distanceM = farthestDistanceM,
        )
    val home = fitted.firstOrNull()?.pose ?: return this
    val origin = layoutOrigin?.takeIf { it.isUsableNear(viewer, units) } ?: home
    return copy(
        referenceUnitsPerMeter = units,
        desktopHome = home,
        layoutOrigin = origin,
        cursorMapReference = viewer,
        layouts = layouts.toMutableMap().also { it[activeLayout] = fitted },
    )
}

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

internal fun WorkspaceFile.withoutDesktopFocus(): WorkspaceFile {
    val authored = unfocusedDesktop ?: return this
    val screens = layouts[activeLayout]?.toMutableList() ?: return copy(unfocusedDesktop = null)
    if (screens.firstOrNull()?.logicalMonitorUuid != authored.logicalMonitorUuid)
        return copy(unfocusedDesktop = null)
    screens[0] = authored
    return copy(
        unfocusedDesktop = null,
        layouts = layouts.toMutableMap().also { it[activeLayout] = screens },
    )
}

internal fun WorkspaceFile.withDesktopFrom(source: WorkspaceFile): WorkspaceFile {
    val screen = source.layouts[activeLayout]?.firstOrNull() ?: return this
    val current = layouts[activeLayout]?.firstOrNull() ?: return this
    if (screen.logicalMonitorUuid != current.logicalMonitorUuid) return this
    return copy(
            unfocusedDesktop =
                current.copy(
                    pose = screen.pose,
                    physicalWidthM = screen.physicalWidthM,
                    physicalHeightM = screen.physicalHeightM,
                    viewCenterU = .5f,
                    viewCenterV = .5f,
                    freePose = screen.freePose,
                ),
            desktopHome = source.desktopHome,
        )
        .withoutDesktopFocus()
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

private fun WorkspaceFile.localSeat(units: Float) =
    Pose(
        layoutSeat.position(farthestDistanceM * units),
        layoutSeat.rotation.toFloatArray(),
    )

internal fun WorkspaceFile.workspaceSeat(units: Float): Pose? {
    val origin = layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: return null
    return originTransform(Pose(), origin)(localSeat(units))
}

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

/** Center the origin's sightline by rotating the entire arrangement about its seat. */
internal fun WorkspaceFile.resetDesktopAroundSeat(viewer: Pose, units: Float): WorkspaceFile {
    if (!units.isFinite() || units <= 0f) return this
    val seat = localSeat(units)
    val originInSeat = viewerInMonitor(FloatArray(3), seat.position, seat.rotation)
    val sweep = quaternionBetween(originInSeat, floatArrayOf(0f, 0f, -1f))
    return seatOrigin(
        viewer.copy(rotation = composeLayoutRotation(viewer.rotation, sweep)),
        units,
        units,
    )
}

internal fun WorkspaceFile.restoreDesktopFraming(
    sources: List<Triple<String, Int, Int>>,
    viewer: Pose,
    angles: FloatArray,
    units: Float,
): WorkspaceFile {
    val origin = layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: return this
    if (sources.isEmpty()) return this
    val fitted =
        fitDesktopInView(
            deskLayout(sources),
            viewer,
            angles[0],
            angles[1],
            units,
            sphericalWarp,
            centralView = true,
            distanceM = farthestDistanceM,
        )
    return restoreDefaultDesktopSize(origin, fitted)
}

internal fun WorkspaceFile.resetDesktopForViewer(
    sources: List<Triple<String, Int, Int>>,
    viewer: Pose,
    angles: FloatArray,
    units: Float,
): WorkspaceFile {
    val legacyFocus =
        unfocusedDesktop == null &&
            layouts[activeLayout]?.firstOrNull()?.let {
                it.viewCenterU != .5f || it.viewCenterV != .5f
            } == true
    val reset = withoutDesktopFocus().resetDesktopAroundSeat(viewer, units)
    return if (legacyFocus) reset.restoreDesktopFraming(sources, viewer, angles, units) else reset
}

/** Preserve the authored desktop center/orientation and replace its size and view framing. */
internal fun WorkspaceFile.restoreDefaultDesktopSize(
    origin: Pose,
    defaults: List<MonitorPlacement>,
): WorkspaceFile {
    val current = layouts[activeLayout]
    val resized =
        defaults
            .mapIndexed { index, fitted ->
                current?.getOrNull(index)?.let { saved ->
                    saved.copy(
                        pose = if (index == 0) desktopHome ?: saved.pose else saved.pose,
                        physicalWidthM = fitted.physicalWidthM,
                        physicalHeightM = fitted.physicalHeightM,
                        viewCenterU = .5f,
                        viewCenterV = .5f,
                    )
                } ?: fitted
            }
            .toMutableList()
    return copy(
        layoutOrigin = origin,
        desktopHome = resized.firstOrNull()?.pose,
        layouts = layouts.toMutableMap().also { it[activeLayout] = resized },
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

/** Fit the complete desktop into a symmetric, inset portion of the current camera view. */
internal fun fitDesktopInView(
    screens: List<MonitorPlacement>,
    viewer: Pose,
    horizontalHalfAngle: Float,
    verticalHalfAngle: Float,
    unitsPerMeter: Float,
    spherical: Boolean,
    centralView: Boolean = false,
    distanceM: Float = ViewLayers.DesktopDistanceM,
): MutableList<MonitorPlacement> {
    if (screens.isEmpty()) return mutableListOf()
    val units = unitsPerMeter.takeIf { it.isFinite() && it > 0f } ?: 1f
    val distance = distanceM * units
    val bounds =
        if (centralView) focusViewHalfAngles(horizontalHalfAngle, verticalHalfAngle)
        else viewHalfAngles(horizontalHalfAngle, verticalHalfAngle)
    val horizontal = bounds.first
    val vertical = bounds.second
    val left = screens.minOf { it.pose.position[0] - it.physicalWidthM * .5f }
    val right = screens.maxOf { it.pose.position[0] + it.physicalWidthM * .5f }
    val bottom = screens.minOf { it.pose.position[1] - it.physicalHeightM * .5f }
    val top = screens.maxOf { it.pose.position[1] + it.physicalHeightM * .5f }
    val width = right - left
    val height = top - bottom
    var scale =
        minOf(
            2f * distance * kotlin.math.tan(horizontal) / width,
            2f * distance * kotlin.math.tan(vertical) / height,
        )
    if (spherical) {
        // Check the corners, not just the central horizontal/vertical arcs.
        var low = 0f
        var high = scale
        repeat(28) {
            val candidate = (low + high) * .5f
            val x = width * candidate / (2f * distance)
            val y = height * candidate / (2f * distance)
            val a = kotlin.math.sqrt(x * x + y * y)
            val sinc = if (a < 1e-6f) 1f else kotlin.math.sin(a) / a
            val fits =
                a < 1.45f &&
                    kotlin.math.atan2(sinc * x, kotlin.math.cos(a)) <= horizontal &&
                    kotlin.math.atan2(sinc * y, kotlin.math.cos(a)) <= vertical
            if (fits) low = candidate else high = candidate
        }
        scale = low
    }
    val q = viewer.rotation
    fun rotate(v: FloatArray): FloatArray {
        val t =
            floatArrayOf(
                2 * (q[1] * v[2] - q[2] * v[1]),
                2 * (q[2] * v[0] - q[0] * v[2]),
                2 * (q[0] * v[1] - q[1] * v[0]),
            )
        return floatArrayOf(
            v[0] + q[3] * t[0] + q[1] * t[2] - q[2] * t[1],
            v[1] + q[3] * t[1] + q[2] * t[0] - q[0] * t[2],
            v[2] + q[3] * t[2] + q[0] * t[1] - q[1] * t[0],
        )
    }
    return screens
        .map { screen ->
            val offset =
                rotate(
                    floatArrayOf(
                        (screen.pose.position[0] - (left + right) * .5f) * scale,
                        (screen.pose.position[1] - (bottom + top) * .5f) * scale,
                        -distance,
                    )
                )
            screen.copy(
                pose = Pose(FloatArray(3) { viewer.position[it] + offset[it] }, q.copyOf()),
                physicalWidthM = screen.physicalWidthM * scale,
                physicalHeightM = screen.physicalHeightM * scale,
            )
        }
        .toMutableList()
}

/** Reframe a displayed source region using Reset's fit policy, preserving the whole desktop. */
internal fun focusDesktopRegion(
    screen: MonitorPlacement,
    rect: FloatArray,
    viewer: Pose,
    horizontal: Float,
    vertical: Float,
    units: Float,
    spherical: Boolean,
    home: Pose? = null,
    authored: MonitorPlacement = screen,
): MonitorPlacement {
    require(rect.size == 4 && rect.all { it.isFinite() } && rect[2] > rect[0] && rect[3] > rect[1])
    val u = (rect[0] + rect[2]) * .5f
    val v = (rect[1] + rect[3]) * .5f
    val region =
        screen.copy(
            pose = Pose(),
            physicalWidthM = screen.physicalWidthM * (rect[2] - rect[0]),
            physicalHeightM = screen.physicalHeightM * (rect[3] - rect[1]),
        )
    val distanceM =
        home
            ?.let { target ->
                kotlin.math
                    .sqrt(
                        (0..2).sumOf { axis ->
                            val d = (target.position[axis] - viewer.position[axis]).toDouble()
                            d * d
                        }
                    )
                    .toFloat() / units
            }
            ?.takeIf { it.isFinite() && it > 0f } ?: ViewLayers.DesktopDistanceM
    val fitted =
        fitDesktopInView(
                listOf(region),
                viewer,
                horizontal,
                vertical,
                units,
                spherical,
                centralView = true,
                distanceM = distanceM,
            )
            .single()
    val fitScale =
        minOf(
            1f,
            authored.physicalWidthM / fitted.physicalWidthM,
            authored.physicalHeightM / fitted.physicalHeightM,
        )
    val width = fitted.physicalWidthM * fitScale / (rect[2] - rect[0])
    val height = fitted.physicalHeightM * fitScale / (rect[3] - rect[1])
    val x = (u - .5f) * width
    val y = (.5f - v) * height
    val target = home ?: fitted.pose
    val q = home?.rotation ?: viewer.rotation
    val tx = -2f * q[2] * y
    val ty = 2f * q[2] * x
    val tz = 2f * (q[0] * y - q[1] * x)
    val offset =
        floatArrayOf(
            x + q[3] * tx + q[1] * tz - q[2] * ty,
            y + q[3] * ty + q[2] * tx - q[0] * tz,
            q[3] * tz + q[0] * ty - q[1] * tx,
        )
    return screen.copy(
        pose = Pose(FloatArray(3) { target.position[it] - offset[it] }, q.copyOf()),
        physicalWidthM = width,
        physicalHeightM = height,
        viewCenterU = u,
        viewCenterV = v,
        freePose = home != null,
    )
}

/**
 * Hold the desktop at a fixed spherical focus radius or flat-plane depth. Scaling about the eye
 * preserves angular location/size (for explicit placement); a rigid push along the view ray keeps
 * physical size, so head motion changes parallax but never depth.
 */
internal fun fixedDesktopDepth(
    screen: MonitorPlacement,
    viewer: Pose,
    unitsPerMeter: Float,
    spherical: Boolean = true,
    preserveAngularSize: Boolean = true,
    distanceM: Float = ViewLayers.DesktopDistanceM,
): MonitorPlacement {
    val units = unitsPerMeter.takeIf { it.isFinite() && it > 0f } ?: 1f
    val x = (screen.viewCenterU - .5f) * screen.physicalWidthM
    val y = (.5f - screen.viewCenterV) * screen.physicalHeightM
    val q = screen.pose.rotation
    val tx = -2f * q[2] * y
    val ty = 2f * q[2] * x
    val tz = 2f * (q[0] * y - q[1] * x)
    val offset =
        floatArrayOf(
            x + q[3] * tx + q[1] * tz - q[2] * ty,
            y + q[3] * ty + q[2] * tx - q[0] * tz,
            q[3] * tz + q[0] * ty - q[1] * tx,
        )
    val d = FloatArray(3) { screen.pose.position[it] + offset[it] - viewer.position[it] }
    val radial = kotlin.math.sqrt(d.sumOf { (it * it).toDouble() }).toFloat()
    // A tilted, enlarged plane can enter the HUD even with its focus point far away.
    val normal =
        floatArrayOf(
            2f * (q[0] * q[2] + q[3] * q[1]),
            2f * (q[1] * q[2] - q[3] * q[0]),
            1f - 2f * (q[0] * q[0] + q[1] * q[1]),
        )
    val distance =
        if (spherical) radial
        else kotlin.math.abs((0..2).sumOf { (d[it] * normal[it]).toDouble() }).toFloat()
    if (!distance.isFinite() || distance < .05f * units) return screen
    val target = distanceM * units
    if (kotlin.math.abs(distance - target) < .002f * units) return screen
    if (!preserveAngularSize) {
        val axis =
            if (spherical) FloatArray(3) { d[it] / radial }
            else {
                val facing = if ((0..2).sumOf { (d[it] * normal[it]).toDouble() } < 0.0) -1f else 1f
                FloatArray(3) { normal[it] * facing }
            }
        return screen.copy(
            pose =
                Pose(
                    FloatArray(3) { screen.pose.position[it] + axis[it] * (target - distance) },
                    screen.pose.rotation,
                )
        )
    }
    val scale = target / distance
    return screen.copy(
        pose =
            Pose(
                FloatArray(3) {
                    viewer.position[it] + (screen.pose.position[it] - viewer.position[it]) * scale
                },
                screen.pose.rotation,
            ),
        physicalWidthM = screen.physicalWidthM * scale,
        physicalHeightM = screen.physicalHeightM * scale,
    )
}

/** Resolve the same records over the new range while keeping the authored eye fixed. */
internal fun WorkspaceFile.withViewingDistances(nearest: Float, farthest: Float): WorkspaceFile {
    val near = ViewLayers.clampNearest(nearest)
    val far = ViewLayers.clampFarthest(near, farthest)
    if (near == nearestDistanceM && far == farthestDistanceM) return this
    val configured = copy(nearestDistanceM = near, farthestDistanceM = far)
    val units = referenceUnitsPerMeter ?: 1f
    val origin = layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: return configured
    val eye = workspaceSeat(units) ?: return configured
    val desktopScale = far / farthestDistanceM
    fun resizeDesktopPose(pose: Pose) =
        pose.copy(
            position =
                FloatArray(3) {
                    eye.position[it] + (pose.position[it] - eye.position[it]) * desktopScale
                }
        )
    return configured
        .copy(layoutOrigin = resizeDesktopPose(origin))
        .withLayoutRecords(toLayoutRecords())
        .copy(
            desktopHome = desktopHome?.let(::resizeDesktopPose),
            cursorMapReference = cursorMapReference,
            unfocusedDesktop =
                unfocusedDesktop?.let { screen ->
                    screen.copy(
                        pose = resizeDesktopPose(screen.pose),
                        physicalWidthM = screen.physicalWidthM * desktopScale,
                        physicalHeightM = screen.physicalHeightM * desktopScale,
                    )
                },
        )
}
