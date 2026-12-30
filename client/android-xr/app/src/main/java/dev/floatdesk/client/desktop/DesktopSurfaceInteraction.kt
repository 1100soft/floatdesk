package dev.floatdesk.client.desktop

import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.monitorRayHit
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.input.pointerSurfacePoint
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.distance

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

/** Distance from [origin] to the [hit] on the presented desktop, in scene units. */
internal fun desktopGazeDepth(
    origin: FloatArray,
    hit: PointerTarget,
    desktop: SubmittedDesktop,
): Float = distance(origin, transformPoint(desktop.pose, hit.local))
