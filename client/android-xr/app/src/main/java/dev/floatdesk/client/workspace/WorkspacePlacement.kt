package dev.floatdesk.client.workspace

import dev.floatdesk.client.geometry.focusViewHalfAngles
import dev.floatdesk.client.geometry.viewHalfAngles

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

/**
 * This workspace with the desktop placed as in [source], if both show the same screen. A temporary
 * framing ends.
 */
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

/**
 * Give the desktop the default size for the field of view, but keep its place. [angles] are the
 * horizontal and vertical half angles of the view in radians, and [sources] the names and pixel
 * sizes of the screens.
 */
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

/**
 * What Reset desktop does: end a temporary framing and turn the layout so that its origin is
 * straight ahead of [viewer]. Files from before framings were kept separately also get the default
 * size.
 */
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
