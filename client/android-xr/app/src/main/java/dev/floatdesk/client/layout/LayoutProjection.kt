package dev.floatdesk.client.layout

import dev.floatdesk.client.cursor.cursorPatches
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.desktopSphericalMesh
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.monitorProjectionCenter
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.projectMagnifier
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers

/** Projected image bounds in the viewer's tangent plane, as the cursor map measures them. */
internal fun projectedBounds(
    key: String,
    viewer: Pose,
    pose: Pose,
    width: Float,
    height: Float,
    spherical: Boolean,
    units: Float,
    screen: MonitorPlacement? = null,
): FocusRect? {
    val mesh =
        if (!spherical) null
        else if (screen != null) {
            val eye = viewerInMonitor(viewer.position, pose.position, pose.rotation)
            val anchor =
                monitorProjectionCenter(width, height, screen.viewCenterU, screen.viewCenterV)
            if (anchor.all { it.isFinite() } && distance(eye, anchor) > .0001f)
                desktopSphericalMesh(
                    width,
                    height,
                    eye,
                    anchor,
                    ViewLayers.DesktopDistanceM * units,
                )
            else null
        } else
            projectMagnifier(
                MagnifiedWindow(0, pose, width, height, 1, 1, spherical = true),
                viewer,
                pose,
                width,
                height,
                true,
                .003f,
                .003f,
            )
    return cursorPatches(
            key,
            pose,
            width,
            height,
            mesh,
            FocusRect(0f, 0f, 1f, 1f),
            viewer,
            projectBounds = true,
        )
        .firstOrNull()
        ?.viewBounds
}
