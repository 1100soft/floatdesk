package dev.floatdesk.client.desktop

import android.annotation.SuppressLint
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.VideoCutout
import dev.floatdesk.client.geometry.clippedVideoGeometry
import dev.floatdesk.client.geometry.videoCoverageIsFull
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.nativeVideoMesh

/**
 * The native shape of the desktop's video canvas, [width] by [height] scene units large.
 *
 * It follows [sphere], or is flat without one, and shows only the areas in [screens]: left, top,
 * right and bottom of each in image coordinates, shrunk by the fraction [spacing]. [cutouts] are
 * left open for things in front of the desktop. If they would hide everything they are ignored.
 *
 * Vertices are monitor-local, in scene units, relative to [origin]. The geometry is checked here,
 * before native code sees it. An unusable one becomes a quad too small to see.
 */
@SuppressLint("RestrictedApi") // CustomMesh is available in the pinned SceneCore 1.0 runtime.
internal fun desktopVideoShape(
    width: Float,
    height: Float,
    sphere: MonitorMesh?,
    screens: FloatArray,
    spacing: Float,
    origin: Vector3 = Vector3.Zero,
    cutouts: List<VideoCutout> = emptyList(),
): SurfaceEntity.Shape {
    if (
        sphere == null &&
            cutouts.isEmpty() &&
            (!RenderPolicy.CustomMeshes || videoCoverageIsFull(screens, spacing))
    )
        return SurfaceEntity.Shape.Quad(FloatSize2d(width, height))
    val masked = clippedVideoGeometry(width, height, sphere, screens, spacing, cutouts)
    val geometry =
        if (masked.indices.isEmpty() && cutouts.isNotEmpty())
            clippedVideoGeometry(width, height, sphere, screens, spacing)
        else masked
    val valid =
        geometry.indices.isNotEmpty() &&
            geometry.positions.size % 3 == 0 &&
            geometry.texCoords.size * 3 == geometry.positions.size * 2 &&
            geometry.indices.size % 3 == 0 &&
            geometry.positions.all { it.isFinite() } &&
            geometry.texCoords.all { it.isFinite() } &&
            geometry.indices.all { it >= 0 && it < geometry.positions.size / 3 }
    if (!valid) return SurfaceEntity.Shape.Quad(FloatSize2d(.00001f, .00001f))
    if (origin != Vector3.Zero) {
        val offset = floatArrayOf(origin.x, origin.y, origin.z)
        val shifted =
            FloatArray(geometry.positions.size) { i -> geometry.positions[i] - offset[i % 3] }
        return nativeVideoMesh(geometry.copy(positions = shifted))
    }
    return nativeVideoMesh(geometry)
}
