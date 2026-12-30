package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.meshRayHit
import dev.floatdesk.client.geometry.monitorRayHit
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.workspace.Pose
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Where a desk-space ray meets a pane, as UV with the origin at the top left. A flat pane without a
 * mesh accepts hits up to [margin] outside its edge.
 */
internal fun magnifierPoint(
    window: MagnifiedWindow,
    origin: FloatArray,
    direction: FloatArray,
    margin: Float = 0f,
): Pair<Float, Float>? {
    val o = viewerInMonitor(origin, window.pose.position, window.pose.rotation)
    val end =
        viewerInMonitor(
            FloatArray(3) { origin[it] + direction[it] },
            window.pose.position,
            window.pose.rotation,
        )
    val d = FloatArray(3) { end[it] - o[it] }
    if (abs(d[2]) < 1e-6f) return null
    if (window.mesh != null) {
        val hit = monitorRayHit(o, d, window.width, window.height, window.mesh) ?: return null
        val flat = window.mesh.unproject(hit) ?: return null
        return flat[0] / window.width + .5f to (.5f - flat[1] / window.height)
    }
    val t = -o[2] / d[2]
    if (t <= 0f) return null
    val u = (o[0] + t * d[0]) / window.width + .5f
    val v = .5f - (o[1] + t * d[1]) / window.height
    return (u to v).takeIf { u in -margin..1f + margin && v in -margin..1f + margin }
}

/**
 * The part of the pane that shows the image, in UV. It is smaller than the pane if their aspects
 * differ.
 */
internal fun magnifierContentRect(window: MagnifiedWindow): FocusRect {
    val source = window.sourceWidth.toFloat() / window.sourceHeight.coerceAtLeast(1)
    val pane = window.width / window.height
    if (abs(source / pane - 1f) < .00001f) return FocusRect(0f, 0f, 1f, 1f)
    val x = minOf(1f, source / pane)
    val y = minOf(1f, pane / source)
    return FocusRect((1 - x) * .5f, (1 - y) * .5f, (1 + x) * .5f, (1 + y) * .5f)
}

/** Bounds of the image in the actual video buffer, including retained canvas padding. */
internal fun paneVideoContentRect(
    pane: MagnifiedWindow,
    canvas: MagnifiedWindow?,
    showFrame: Boolean,
): FocusRect {
    if (canvas != null) {
        val w = (pane.width / canvas.width).coerceIn(0f, 1f)
        val h = (pane.height / canvas.height).coerceIn(0f, 1f)
        return FocusRect((1f - w) * .5f, (1f - h) * .5f, (1f + w) * .5f, (1f + h) * .5f)
    }
    val rect = magnifierContentRect(pane)
    if (!showFrame) return rect
    val x = .005f * pane.units / (pane.width + .01f * pane.units)
    val y = .005f * pane.units / (pane.height + .01f * pane.units)
    return FocusRect(
        x + rect.left * (1f - 2 * x),
        y + rect.top * (1f - 2 * y),
        x + rect.right * (1f - 2 * x),
        y + rect.bottom * (1f - 2 * y),
    )
}

/** Convert pane UV to image UV, also beyond the image. */
internal fun magnifierContentUv(
    window: MagnifiedWindow,
    point: Pair<Float, Float>,
): Pair<Float, Float> {
    val rect = magnifierContentRect(window)
    return (point.first - rect.left) / (rect.right - rect.left) to
        (point.second - rect.top) / (rect.bottom - rect.top)
}

/** Convert pane UV to image UV, clamped to the image. */
internal fun magnifierContentPoint(
    window: MagnifiedWindow,
    point: Pair<Float, Float>,
): Pair<Float, Float> {
    val (u, v) = magnifierContentUv(window, point)
    return u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f)
}

/** Resolve curved input against the submitted sphere, then bound it to the visible aperture. */
internal fun sphericalPaneContact(
    pane: MagnifiedWindow,
    canvas: MonitorMesh,
    ray: Pair<FloatArray, FloatArray>,
): Pair<FloatArray, Pair<Float, Float>>? {
    val origin = viewerInMonitor(ray.first, pane.pose.position, pane.pose.rotation)
    val end = viewerInMonitor(add(ray.first, ray.second), pane.pose.position, pane.pose.rotation)
    val hit = meshRayHit(canvas, origin, subtract(end, origin)) ?: return null
    return sphericalPanePoint(pane, canvas, hit)
}

/** Convert one submitted-mesh hit to the image aperture's top-left UV. */
internal fun sphericalPanePoint(
    pane: MagnifiedWindow,
    canvas: MonitorMesh,
    hit: FloatArray,
): Pair<FloatArray, Pair<Float, Float>>? {
    val flat = canvas.unproject(hit) ?: return null
    val u = flat[0] / pane.width + .5f
    val v = .5f - flat[1] / pane.height
    if (u !in -.001f..1.001f || v !in -.001f..1.001f) return null
    return hit to (u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f))
}

/** The desk-space position of an image UV on the pane's triangles. */
internal fun magnifierCursorPoint(window: MagnifiedWindow, u: Float, v: Float): FloatArray {
    val content = magnifierContentRect(window)
    val x = content.left + u * (content.right - content.left)
    val y = content.top + v * (content.bottom - content.top)
    val point = floatArrayOf((x - .5f) * window.width, (.5f - y) * window.height, 0f)
    return transformPoint(window.pose, window.mesh?.project(point, onTriangles = true) ?: point)
}

/**
 * The distance in scene units from a ray's origin to a flat or curved surface, or null for a miss.
 */
internal fun surfaceRayDistance(
    pose: Pose,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
    origin: FloatArray,
    direction: FloatArray,
): Float? {
    val o = viewerInMonitor(origin, pose.position, pose.rotation)
    val end =
        viewerInMonitor(FloatArray(3) { origin[it] + direction[it] }, pose.position, pose.rotation)
    val hit =
        monitorRayHit(o, FloatArray(3) { end[it] - o[it] }, width, height, mesh) ?: return null
    return sqrt(
            (0..2).sumOf {
                val d = hit[it] - o[it]
                (d * d).toDouble()
            }
        )
        .toFloat()
}
