package dev.floatdesk.client.geometry

import dev.floatdesk.client.workspace.Pose
import kotlin.math.acos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where a desk-space [ray], given as origin and direction, meets the visible image of a surface at
 * [pose]. The result is local to the surface; null means a miss. The image is flat when [mesh] is
 * null. Everything is in scene units.
 */
internal fun surfaceInputHit(
    ray: Pair<FloatArray, FloatArray>,
    pose: Pose,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
): FloatArray? {
    val origin = viewerInMonitor(ray.first, pose.position, pose.rotation)
    val end = viewerInMonitor(add(ray.first, ray.second), pose.position, pose.rotation)
    return monitorRayHit(origin, subtract(end, origin), width, height, mesh)
}

/** Halvings in the search for the edge of a curved image. They leave less than a pixel. */
private const val EdgeSearchSteps = 12

/**
 * The flat point that a desk-space [ray] aims at, in scene units, also beyond the edges of the
 * image. The arguments are those of [surfaceInputHit]. Null if the ray points away from the
 * surface.
 *
 * A held drag needs it: with a point beyond the edge each direction can be limited by itself, so
 * the drag slides along an edge and comes back at once.
 */
internal fun surfaceRayFlat(
    ray: Pair<FloatArray, FloatArray>,
    pose: Pose,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
): FloatArray? {
    surfaceInputHit(ray, pose, width, height, mesh)?.let { hit ->
        return if (mesh == null) hit else mesh.unproject(hit)
    }
    val origin = viewerInMonitor(ray.first, pose.position, pose.rotation)
    val end = viewerInMonitor(add(ray.first, ray.second), pose.position, pose.rotation)
    val direction = normalize3(subtract(end, origin))
    if (mesh == null || mesh.planar) {
        val t = -origin[2] / direction[2]
        if (!t.isFinite() || t <= 0f) return null
        return FloatArray(3) { origin[it] + direction[it] * t }
    }
    val offset = subtract(origin, mesh.eye)
    val along = wideDot(offset, direction)
    val squared =
        along * along - wideDot(offset, offset) + mesh.geometryRadius * mesh.geometryRadius
    if (squared < 0f || sqrt(squared) <= along) return null
    val t = sqrt(squared) - along
    return mesh.flatBeyondEdge(normalize3(FloatArray(3) { offset[it] + direction[it] * t }))
}

/**
 * Continue the image past its edge in the unit [direction] from the eye. On the curve the distance
 * from the focus is an angle around the eye, so the last point inside the image is found on the arc
 * from there, and its distance is stretched to the whole arc.
 */
private fun MonitorMesh.flatBeyondEdge(direction: FloatArray): FloatArray? {
    val middle = focus ?: center
    val start =
        floatArrayOf(
            middle[0].coerceIn(-width * .5f, width * .5f),
            middle[1].coerceIn(-height * .5f, height * .5f),
            0f,
        )
    val from = normalize3(subtract(project(start), eye))
    val angle = acos(wideDot(from, direction).coerceIn(-1f, 1f))
    if (angle < 1e-4f || sin(angle) < 1e-4f) return start
    fun onArc(share: Float): FloatArray? {
        val a = sin((1f - share) * angle) / sin(angle)
        val b = sin(share * angle) / sin(angle)
        return unproject(
            FloatArray(3) { eye[it] + (from[it] * a + direction[it] * b) * geometryRadius }
        )
    }
    var inside = 0f
    var outside = 1f
    var edge = start
    repeat(EdgeSearchSteps) {
        val share = (inside + outside) * .5f
        val flat = onArc(share)
        if (flat == null) outside = share
        else {
            inside = share
            edge = flat
        }
    }
    if (inside == 0f) return start
    return FloatArray(3) { start[it] + (edge[it] - start[it]) / inside }
}
