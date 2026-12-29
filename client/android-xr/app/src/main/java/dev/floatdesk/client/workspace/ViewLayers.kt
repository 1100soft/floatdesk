package dev.floatdesk.client.workspace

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
