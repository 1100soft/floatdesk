package dev.floatdesk.client

internal fun surfaceInputHit(
    ray: Pair<FloatArray, FloatArray>,
    pose: dev.floatdesk.client.workspace.Pose,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
): FloatArray? {
    val origin = viewerInMonitor(ray.first, pose.position, pose.rotation)
    val end = viewerInMonitor(add(ray.first, ray.second), pose.position, pose.rotation)
    return monitorRayHit(origin, subtract(end, origin), width, height, mesh)
}
