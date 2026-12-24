package dev.floatdesk.client.geometry

import dev.floatdesk.client.workspace.Pose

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
