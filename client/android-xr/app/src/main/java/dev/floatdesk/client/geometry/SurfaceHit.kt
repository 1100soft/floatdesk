package dev.floatdesk.client.geometry

import dev.floatdesk.client.workspace.Pose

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
