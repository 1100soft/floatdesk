package dev.floatdesk.client.surface

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.PixelDensity
import androidx.xr.scenecore.scene
import dev.floatdesk.client.workspace.Pose

internal fun Pose.toQuaternion(): Quaternion =
    Quaternion(rotation[0], rotation[1], rotation[2], rotation[3])

/** A length in scene units as the size of a spatial panel. */
internal fun Float.meters(density: Density, pixelDensity: PixelDensity): Dp {
    return with(density) { pixelDensity.convertMetersToPixels(this@meters).toDp() }
}

internal fun Vector3.toArray() = floatArrayOf(x, y, z)

/** Find the parent the video is actually rendered in; never infer it from a saved pose. */
internal fun deskPose(
    session: Session,
    root: Entity,
    perceived: androidx.xr.runtime.math.Pose,
): androidx.xr.runtime.math.Pose = session.scene.perceptionSpace.transformPoseTo(perceived, root)

internal fun dot(a: Vector3, b: Vector3): Float = a.x * b.x + a.y * b.y + a.z * b.z

/** The pose for SceneCore. Missing components of a damaged file become the identity. */
internal fun Pose.toRuntimePose(): androidx.xr.runtime.math.Pose {
    return androidx.xr.runtime.math.Pose(
        Vector3(
            position.getOrElse(0) { 0f },
            position.getOrElse(1) { 0f },
            position.getOrElse(2) { 0f },
        ),
        Quaternion(
            rotation.getOrElse(0) { 0f },
            rotation.getOrElse(1) { 0f },
            rotation.getOrElse(2) { 0f },
            rotation.getOrElse(3) { 1f },
        ),
    )
}

internal fun androidx.xr.runtime.math.Pose.toWorkspacePose(): Pose {
    return Pose(
        floatArrayOf(translation.x, translation.y, translation.z),
        floatArrayOf(rotation.x, rotation.y, rotation.z, rotation.w),
    )
}

internal fun distance(a: Vector3, b: Vector3): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    val dz = a.z - b.z
    return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
}
