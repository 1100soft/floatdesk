package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose

/** Resize a pane around its centre. The mesh no longer matches and is built again by the caller. */
internal fun resizedMagnifier(window: MagnifiedWindow, factor: Float): MagnifiedWindow {
    if (!factor.isFinite() || factor <= 0f) return window
    return window.copy(
        width = window.width * factor,
        height = window.height * factor,
        sizeScale = window.sizeScale * factor,
        mesh = null,
    )
}

/** Save a pane in metres relative to the desktop, never relative to the viewer. */
internal fun saveFixedMagnifier(
    id: String,
    window: MagnifiedWindow,
    desktop: MonitorPlacement,
    units: Float,
): FixedMagnifierPlacement {
    val local = viewerInMonitor(window.pose.position, desktop.pose.position, desktop.pose.rotation)
    val q = desktop.pose.rotation
    val rotation = multiplyQuaternion(floatArrayOf(-q[0], -q[1], -q[2], q[3]), window.pose.rotation)
    return FixedMagnifierPlacement(
        id,
        Pose(FloatArray(3) { local[it] / units }, rotation),
        window.width / units,
        window.height / units,
        window.freePose,
    )
}

/**
 * Rebuild a saved pane for the current desktop pose and source. Until the source is known, it has a
 * 1280 x 800 image.
 */
internal fun fixedMagnifier(
    record: FixedMagnifierPlacement,
    desktop: MonitorPlacement,
    source: DesktopWindow?,
    viewer: Pose,
    units: Float,
    spherical: Boolean,
    previous: MagnifiedWindow? = null,
    layerDistanceM: Float = MagnifierDistanceM,
    updateGeometry: Boolean = true,
): MagnifiedWindow {
    val pose =
        Pose(
            transformPoint(desktop.pose, FloatArray(3) { record.pose.position[it] * units }),
            multiplyQuaternion(desktop.pose.rotation, record.pose.rotation),
        )
    val window =
        MagnifiedWindow(
            source?.id ?: 0,
            pose,
            record.widthM * units,
            record.heightM * units,
            source?.width ?: 1280,
            source?.height ?: 800,
            spherical,
            units = units,
            fixed = true,
            desktopRotation = pose.rotation,
            requestedPosition = pose.position,
            layerDistanceM = layerDistanceM,
            freePose = record.freePose,
            anchoredPlacement = true,
        )
    val aspect = window.sourceWidth.toFloat() / window.sourceHeight.coerceAtLeast(1)
    val extent = maxOf(window.width, window.height)
    val footprint =
        PaneLayoutFootprint(
            record.id,
            pose,
            extent * minOf(1f, aspect),
            extent * minOf(1f, 1f / aspect),
        )
    return magnifierFrame(
        window.copy(layoutFootprint = footprint),
        previous ?: window,
        viewer,
        units,
        updateGeometry,
    )
}
