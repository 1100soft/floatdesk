package dev.floatdesk.client

import dev.floatdesk.client.workspace.Pose

/** Intersect the ray with the last presented desktop geometry. */
internal fun gazePointerTarget(
    origin: FloatArray,
    direction: FloatArray,
    desktops: Map<Int, SubmittedDesktop>,
): PointerTarget? {
    var best: PointerTarget? = null
    var nearest = Float.POSITIVE_INFINITY
    for ((index, placement) in desktops) {
        val localOrigin = viewerInMonitor(origin, placement.pose.position, placement.pose.rotation)
        val endpoint =
            viewerInMonitor(
                add(origin, direction),
                placement.pose.position,
                placement.pose.rotation,
            )
        val mesh = placement.mesh
        val hit =
            monitorRayHit(
                localOrigin,
                subtract(endpoint, localOrigin),
                placement.width,
                placement.height,
                mesh,
            ) ?: continue
        val flat = mesh?.unproject(hit) ?: hit
        val range = distance(localOrigin, hit)
        val u = flat[0] / placement.width + .5f
        val v = .5f - flat[1] / placement.height
        if (range < nearest && u in 0f..1f && v in 0f..1f) {
            nearest = range
            best = PointerTarget(index, u, v, hit)
        }
    }
    return best
}

/** Convert one image contact through the pose and mesh that produced the desktop image. */
internal fun SubmittedDesktop.pointerWorldPoint(target: PointerTarget): FloatArray =
    transformPoint(pose, pointerSurfacePoint(target, width, height, mesh))

/** Average binocular contacts on one monitor. A single valid eye can still aim. */
internal fun binocularDesktopTarget(hits: List<PointerTarget>): PointerTarget? {
    val first = hits.firstOrNull() ?: return null
    val same = hits.filter { it.monitor == first.monitor }
    return first.copy(
        u = same.map { it.u }.average().toFloat(),
        v = same.map { it.v }.average().toFloat(),
    )
}

internal fun desktopGazeDepth(
    origin: FloatArray,
    hit: PointerTarget,
    desktop: SubmittedDesktop,
): Float = distance(origin, transformPoint(desktop.pose, hit.local))

/** Apply only the native gesture delta; native Start must not replace a saved monitor pose. */
internal fun nativeRelativePose(before: Pose, after: Pose, held: Pose): Pose {
    val inverse =
        floatArrayOf(
            -before.rotation[0],
            -before.rotation[1],
            -before.rotation[2],
            before.rotation[3],
        )
    val turn = multiplyQuaternion(after.rotation, inverse)
    val translation = subtract(after.position, before.position)
    return Pose(add(held.position, translation), multiplyQuaternion(turn, held.rotation))
}
