package dev.floatdesk.client.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Density
import androidx.xr.compose.subspace.draw.scale
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.offset as offset3d
import androidx.xr.compose.subspace.layout.requiredHeight
import androidx.xr.compose.subspace.layout.requiredWidth
import androidx.xr.compose.subspace.layout.rotate
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.surface.meters
import dev.floatdesk.client.surface.toQuaternion
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers

/**
 * Size and place a panel or surface. [pose] and the sizes are in scene units in the space of the
 * workspace root. [dx], [dy] and [dz] move it along the axes of that space.
 */
@Composable
internal fun placedPanel(
    pose: Pose,
    widthM: Float,
    heightM: Float,
    density: Density,
    pixelDensity: PixelDensity,
    dx: Float = 0f,
    dy: Float = 0f,
    dz: Float = 0f,
    scale: Float = 1f,
): SubspaceModifier {
    // Translation must wrap rotation: T * R, so turning a panel cannot orbit its center.
    val placed =
        SubspaceModifier.requiredWidth(widthM.meters(density, pixelDensity))
            .requiredHeight(heightM.meters(density, pixelDensity))
            .offset3d(
                x = (pose.position[0] + dx).meters(density, pixelDensity),
                y = (pose.position[1] + dy).meters(density, pixelDensity),
                z = (pose.position[2] + dz).meters(density, pixelDensity),
            )
            .rotate(pose.toQuaternion())
    return if (scale == 1f) placed else placed.scale(scale)
}

/**
 * The Settings panel was laid out for 0.9 scene units; keep that apparent size on the controls
 * layer.
 */
internal fun settingsPanelScale(unitsPerMeter: Float) =
    ViewLayers.ControlsDistanceM * unitsPerMeter / .9f
