package dev.floatdesk.client.cursor

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.meshRayHit
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.workspace.Pose

/**
 * The rectangle that a surface takes in the cursor map, as a list with at most one patch. It is
 * empty if the surface is behind the viewer. Orientation and curvature never skew a cursor space.
 *
 * [width] and [height] are in scene units, and [region] is the part of the surface with content.
 * With [projectBounds] the rectangle encloses the real outline, sampled along its edges. Otherwise
 * the surface is taken as facing the viewer. [containedProjection] is used if it can map the whole
 * outline.
 */
internal fun cursorPatches(
    key: String,
    pose: Pose,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
    source: FocusRect,
    viewer: Pose,
    region: FocusRect = FocusRect(0f, 0f, 1f, 1f),
    front: Boolean = false,
    projectBounds: Boolean = false,
    containedProjection: ((FloatArray) -> Pair<Float, Float>?)? = null,
): List<CursorPatch> {
    val center = viewerInMonitor(pose.position, viewer.position, viewer.rotation)
    val depth = -center[2]
    if (depth <= .001f || center.any { !it.isFinite() } || width <= 0 || height <= 0)
        return emptyList()
    if (projectBounds) {
        val aperture = buildList {
            for (edge in 0..3) for (step in 0..8) {
                val t = step / 8f
                val u =
                    if (edge < 2) region.left + t * (region.right - region.left)
                    else if (edge == 2) region.left else region.right
                val v =
                    if (edge >= 2) region.top + t * (region.bottom - region.top)
                    else if (edge == 0) region.top else region.bottom
                val flat = floatArrayOf((u - .5f) * width, (.5f - v) * height, 0f)
                add(transformPoint(pose, mesh?.project(flat, onTriangles = true) ?: flat))
            }
        }
        val contained = containedProjection?.let { project -> aperture.map(project) }
        val points =
            if (contained != null && contained.all { it != null }) contained.filterNotNull()
            else
                aperture.mapNotNull { world ->
                    val local = viewerInMonitor(world, viewer.position, viewer.rotation)
                    if (local[2] < -.001f) local[0] / -local[2] to local[1] / local[2] else null
                }
        if (points.isEmpty()) return emptyList()
        val left = points.minOf { it.first }
        val right = points.maxOf { it.first }
        val top = points.minOf { it.second }
        val bottom = points.maxOf { it.second }
        return listOf(
            CursorPatch(
                key,
                listOf(left to top, right to top, right to bottom, left to bottom),
                source,
                depth,
                front,
            )
        )
    }
    val left = (center[0] + (region.left - .5f) * width) / depth
    val right = (center[0] + (region.right - .5f) * width) / depth
    val top = (-center[1] + (region.top - .5f) * height) / depth
    val bottom = (-center[1] + (region.bottom - .5f) * height) / depth
    return listOf(
        CursorPatch(
            key,
            listOf(left to top, right to top, right to bottom, left to bottom),
            source,
            depth,
            front,
        )
    )
}

/** Use one desktop image projection when the entire foreground aperture meets the desktop. */
internal fun containedCursorProjection(
    pose: Pose,
    mesh: MonitorMesh,
    viewer: Pose,
    bounds: FocusRect,
    sourceUv: (Float, Float) -> Pair<Float, Float>?,
): (FloatArray) -> Pair<Float, Float>? {
    val eye = viewerInMonitor(viewer.position, pose.position, pose.rotation)
    return project@{ world ->
        val local = viewerInMonitor(world, pose.position, pose.rotation)
        val ray = FloatArray(3) { local[it] - eye[it] }
        val hit = meshRayHit(mesh, eye, ray) ?: return@project null
        val flat = mesh.unproject(hit) ?: return@project null
        val (u, v) =
            sourceUv(flat[0] / mesh.width + .5f, .5f - flat[1] / mesh.height) ?: return@project null
        (bounds.left + u * (bounds.right - bounds.left)) to
            (bounds.top + v * (bounds.bottom - bounds.top))
    }
}

/** Screen seams share one affine desktop projection. Spacing affects video only. */
internal fun CursorPatch.desktopScreens(sources: List<FocusRect>): List<CursorPatch> {
    val width = source.right - source.left
    val height = source.bottom - source.top
    fun x(value: Float) =
        viewBounds.left + (value - source.left) / width * (viewBounds.right - viewBounds.left)
    fun y(value: Float) =
        viewBounds.top + (value - source.top) / height * (viewBounds.bottom - viewBounds.top)
    return sources.map { screen ->
        val left = x(screen.left)
        val right = x(screen.right)
        val top = y(screen.top)
        val bottom = y(screen.bottom)
        copy(
            points = listOf(left to top, right to top, right to bottom, left to bottom),
            source = screen,
        )
    }
}
