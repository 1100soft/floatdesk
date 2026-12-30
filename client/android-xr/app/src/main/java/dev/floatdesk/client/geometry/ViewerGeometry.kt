package dev.floatdesk.client.geometry

import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Half the horizontal and vertical angle that Focus and its surrounding HUD may fill, in radians.
 * [horizontal] and [vertical] are half the headset's field of view. Unusable values are replaced by
 * a typical one.
 */
internal fun viewHalfAngles(horizontal: Float, vertical: Float): Pair<Float, Float> {
    fun inset(value: Float, fallback: Double) =
        ((value.takeIf { it.isFinite() && it > .05f } ?: Math.toRadians(fallback).toFloat()) * .85f)
            .coerceAtMost(1.2f)
    return inset(horizontal, 35.0) to inset(vertical, 30.0)
}

/** Half the angles in radians for the focused window itself, inside [viewHalfAngles]. */
internal fun focusViewHalfAngles(horizontal: Float, vertical: Float): Pair<Float, Float> {
    val view = viewHalfAngles(horizontal, vertical)
    return minOf(view.first, Math.toRadians(18.0).toFloat()) to
        minOf(view.second, Math.toRadians(12.0).toFloat())
}

/**
 * [viewer], a desk-space point, in the local space of the monitor at [position] with [rotation].
 *
 * Everything is in scene units: desk poses and image dimensions share them. Do not send an
 * already-local eye through another scene space. This is `screenLocal` with its sums in another
 * order, which can change the last bit.
 */
internal fun viewerInMonitor(
    viewer: FloatArray,
    position: FloatArray,
    rotation: FloatArray,
): FloatArray {
    val x = viewer[0] - position[0]
    val y = viewer[1] - position[1]
    val z = viewer[2] - position[2]
    val qx = -rotation[0]
    val qy = -rotation[1]
    val qz = -rotation[2]
    val qw = rotation[3]
    val tx = 2f * (qy * z - qz * y)
    val ty = 2f * (qz * x - qx * z)
    val tz = 2f * (qx * y - qy * x)
    return floatArrayOf(
        x + qw * tx + qy * tz - qz * ty,
        y + qw * ty + qz * tx - qx * tz,
        z + qw * tz + qx * ty - qy * tx,
    )
}

/** The flat point, monitor-local in scene units, at the image coordinates ([u], [v]). */
internal fun monitorProjectionCenter(width: Float, height: Float, u: Float, v: Float) =
    floatArrayOf((u - .5f) * width, (.5f - v) * height, 0f)

/**
 * The flat point of [mesh], monitor-local in scene units, that a gaze along the monitor-local
 * [direction] looks at. The result stays on the image. Null for a direction without a length, and
 * for one that points straight away from the image.
 */
internal fun sphericalViewFocus(mesh: MonitorMesh, direction: FloatArray): FloatArray? =
    sphericalFlatPoint(mesh, direction)?.let {
        floatArrayOf(
            it[0].coerceIn(-mesh.width * .5f, mesh.width * .5f),
            it[1].coerceIn(-mesh.height * .5f, mesh.height * .5f),
        )
    }

/**
 * [sphericalViewFocus] on an image without edges, so the result can lie beside the real one.
 *
 * This inverts the sphere's mapping around the mesh's center analytically instead of hitting
 * triangles, so a curved edge outside the reference rectangle can still focus.
 */
internal fun sphericalFlatPoint(mesh: MonitorMesh, direction: FloatArray): FloatArray? {
    if (direction.size != 3 || !direction.all { it.isFinite() }) return null
    val length = wideLength(direction)
    if (length < .00001f) return null
    fun dot(axis: FloatArray) =
        (0..2).sumOf { (direction[it] * axis[it] / length).toDouble() }.toFloat()
    val forward = -dot(mesh.normal)
    if (forward < -.9999f) return null
    val x = dot(mesh.tangentX)
    val y = dot(mesh.tangentY)
    val sine = sqrt(x * x + y * y)
    val angle = atan2(sine, forward)
    val scale = (if (sine < .00001f) 1f else expandedAngle(angle) / sine) / mesh.radiansPerMeter
    return floatArrayOf(
        mesh.center[0] + x * scale,
        mesh.center[1] + y * scale,
    )
}
