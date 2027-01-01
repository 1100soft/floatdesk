package dev.floatdesk.client.geometry

import kotlin.math.abs

/**
 * First point where a ray meets the triangles of [mesh], or null. [origin], [direction] and the
 * result are monitor-local, in scene units; the direction needs no particular length.
 *
 * Native hover, gaze and grab acquisition share this selection. It intersects the rendered
 * triangles, not a sphere plus a fixed coarse-collider tolerance.
 */
internal fun meshRayHit(mesh: MonitorMesh, origin: FloatArray, direction: FloatArray): FloatArray? {
    var nearest = Float.POSITIVE_INFINITY
    val blocks = mesh.blocks
    for (block in 0 until blocks.count) {
        if (!blocks.mayHit(block, origin, direction)) continue
        for (row in blocks.firstRow(block)..blocks.lastRow(block)) {
            for (column in blocks.firstColumn(block)..blocks.lastColumn(block)) {
                // Two triangles for each cell, as the mesh orders them.
                val cell = (row * mesh.columns + column) * 6
                nearest = minOf(nearest, triangleHit(mesh, cell, origin, direction))
                nearest = minOf(nearest, triangleHit(mesh, cell + 3, origin, direction))
            }
        }
    }
    return if (nearest.isFinite()) FloatArray(3) { origin[it] + direction[it] * nearest } else null
}

/** How far along [direction] the ray meets the triangle at index [i], or infinity. */
private fun triangleHit(
    mesh: MonitorMesh,
    i: Int,
    origin: FloatArray,
    direction: FloatArray,
): Float {
    val p = mesh.positions
    val a = mesh.indices[i] * 3
    val b = mesh.indices[i + 1] * 3
    val c = mesh.indices[i + 2] * 3
    val ex = p[b] - p[a]
    val ey = p[b + 1] - p[a + 1]
    val ez = p[b + 2] - p[a + 2]
    val fx = p[c] - p[a]
    val fy = p[c + 1] - p[a + 1]
    val fz = p[c + 2] - p[a + 2]
    val hx = direction[1] * fz - direction[2] * fy
    val hy = direction[2] * fx - direction[0] * fz
    val hz = direction[0] * fy - direction[1] * fx
    val det = ex * hx + ey * hy + ez * hz
    if (abs(det) < 1e-10f) return Float.POSITIVE_INFINITY
    val tx = origin[0] - p[a]
    val ty = origin[1] - p[a + 1]
    val tz = origin[2] - p[a + 2]
    val u = (tx * hx + ty * hy + tz * hz) / det
    if (u < -.00001f || u > 1.00001f) return Float.POSITIVE_INFINITY
    val qx = ty * ez - tz * ey
    val qy = tz * ex - tx * ez
    val qz = tx * ey - ty * ex
    val v = (direction[0] * qx + direction[1] * qy + direction[2] * qz) / det
    if (v < -.00001f || u + v > 1.00001f) return Float.POSITIVE_INFINITY
    val t = (fx * qx + fy * qy + fz * qz) / det
    return if (t > 0f) t else Float.POSITIVE_INFINITY
}

/** Slack in scene units around the image, so a hit exactly on its edge counts. */
private const val EDGE_SLACK = .001f

/** Whether the monitor-local surface point [hit] shows a pixel of the image. */
private fun showsImage(hit: FloatArray, width: Float, height: Float, mesh: MonitorMesh?): Boolean {
    val flat = if (mesh != null) mesh.unproject(hit) ?: return false else hit
    return abs(flat[0]) <= width * .5f + EDGE_SLACK && abs(flat[1]) <= height * .5f + EDGE_SLACK
}

/**
 * Point where a ray meets the visible image of [width] by [height] scene units, or null. The image
 * is flat when [mesh] is null.
 *
 * The ray and the result are monitor-local, in scene units. Never pass a hit that the SDK has
 * localized.
 */
internal fun monitorRayHit(
    origin: FloatArray,
    direction: FloatArray,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
): FloatArray? {
    if (mesh == null) {
        if (abs(direction[2]) < 1e-6f) return null
        val t = -origin[2] / direction[2]
        if (t <= 0f) return null
        return FloatArray(3) { origin[it] + direction[it] * t }
            .takeIf {
                showsImage(it, width, height, mesh)
            }
    }
    return meshRayHit(mesh, origin, direction)?.takeIf { showsImage(it, width, height, mesh) }
}

/** The point [p] moved by the column-major 4 by 4 [matrix]. */
private fun transformByMatrix(matrix: FloatArray, p: FloatArray): FloatArray {
    val w = matrix[3] * p[0] + matrix[7] * p[1] + matrix[11] * p[2] + matrix[15]
    return FloatArray(3) {
        (matrix[it] * p[0] + matrix[4 + it] * p[1] + matrix[8 + it] * p[2] + matrix[12 + it]) / w
    }
}

/** Distance in scene units from the monitor-local point [p] to the flat image or the sphere. */
private fun distanceToSurface(p: FloatArray, mesh: MonitorMesh?): Float =
    if (mesh == null) abs(p[2])
    else abs(wideLength(FloatArray(3) { p[it] - mesh.eye[it] }) - mesh.geometryRadius)

/**
 * The monitor-local point, in scene units, that a native collision event touched on the image of
 * [width] by [height], or null when it touched something else.
 *
 * [hit], [rayOrigin] and [rayDirection] are what the event reports, in its own space. [matrix] is
 * the event's column-major transform into monitor-local space. Use that one, not a potentially
 * different scene-reference pose. The event's lengths are divided by [inputScale] first.
 *
 * On a curved surface the collider is coarser than the picture. With a ray the exact triangle is
 * found again; without one the hit only has to be close to the surface.
 */
internal fun eventMatrixHit(
    hit: FloatArray,
    matrix: FloatArray,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
    inputScale: Float = 1f,
    rayDirection: FloatArray? = null,
    rayOrigin: FloatArray? = null,
): FloatArray? {
    if (!inputScale.isFinite() || inputScale <= 0f) return null
    fun local(point: FloatArray) =
        transformByMatrix(matrix, FloatArray(3) { point[it] / inputScale })
    val transformed = local(hit)
    if (rayDirection != null && mesh != null) {
        val ray =
            FloatArray(3) { axis ->
                matrix[axis] * rayDirection[0] +
                    matrix[4 + axis] * rayDirection[1] +
                    matrix[8 + axis] * rayDirection[2]
            }
        val length = wideLength(ray)
        if (!length.isFinite() || length < 1e-8f) return null
        for (i in ray.indices) ray[i] /= length
        // Callers without a native origin start before the whole sphere.
        val origin =
            if (rayOrigin != null) local(rayOrigin)
            else FloatArray(3) { transformed[it] - ray[it] * (2f * mesh.geometryRadius + .03f) }
        return monitorRayHit(origin, ray, width, height, mesh)
    }
    return transformed.takeIf { p ->
        p.all { it.isFinite() } &&
            distanceToSurface(p, mesh) <= .015f &&
            showsImage(p, width, height, mesh)
    }
}
