package dev.floatdesk.client.geometry

/**
 * Triangles of a video surface, as the native mesh takes them.
 *
 * [positions] holds monitor-local x, y and z in scene units. [texCoords] holds u and v from 0 to 1,
 * with v from the image's bottom edge. Gaps are absent geometry, keeping video on the opaque
 * compositor path used by foreground rays.
 */
internal data class VideoGeometry(
    val positions: FloatArray,
    val texCoords: FloatArray,
    val indices: IntArray,
)

/**
 * Whether the screens cover the whole image, so the mesh needs no clipping. [rects] holds each
 * screen's left, top, right and bottom in image coordinates; [spacing] is the fraction by which
 * each one is shrunk.
 */
internal fun videoCoverageIsFull(rects: FloatArray, spacing: Float): Boolean {
    if (spacing > 0f || rects.isEmpty()) return false
    val ys =
        (listOf(0f, 1f) + rects.indices.filter { it % 4 == 1 || it % 4 == 3 }.map { rects[it] })
            .distinct()
            .sorted()
    for (j in 0 until ys.lastIndex) {
        val y = (ys[j] + ys[j + 1]) * .5f
        var end = 0f
        val spans =
            (0 until rects.size / 4)
                .filter { y >= rects[it * 4 + 1] && y <= rects[it * 4 + 3] }
                .map { rects[it * 4] to rects[it * 4 + 2] }
                .sortedBy { it.first }
        for ((a, b) in spans) {
            if (a > end + .000001f) return false
            end = maxOf(end, b)
        }
        if (end < .999999f) return false
    }
    return true
}

/**
 * A convex silhouette extruded from the viewing eye: the region behind something in front of the
 * desktop. Each plane is a, b, c and d; a monitor-local point in scene units is inside when a·x +
 * b·y + c·z + d is not negative for all of them.
 */
internal data class VideoCutout(val planes: List<List<Float>>)

/**
 * The region hidden behind a convex [outline] as seen from [eye]. All points are monitor-local, in
 * scene units. Null when the outline has no area or reaches behind the eye.
 */
internal fun foregroundCutout(eye: FloatArray, outline: List<FloatArray>): VideoCutout? {
    if (outline.size < 3) return null
    fun unit(v: FloatArray): FloatArray? {
        val length = kotlin.math.sqrt(dot(v, v))
        return if (length > .000001f && length.isFinite()) FloatArray(3) { v[it] / length }
        else null
    }
    val rays = outline.map { point -> FloatArray(3) { point[it] - eye[it] } }
    val forward =
        unit(FloatArray(3) { axis -> rays.sumOf { it[axis].toDouble() }.toFloat() }) ?: return null
    // Any axis that is not close to the view direction serves to start the basis.
    val side =
        unit(
            cross3(
                if (kotlin.math.abs(forward[1]) < .9f) floatArrayOf(0f, 1f, 0f)
                else floatArrayOf(1f, 0f, 0f),
                forward,
            )
        ) ?: return null
    val up = cross3(forward, side)
    // The outline on a plane one unit in front of the eye, then its convex hull.
    val points =
        rays
            .map { ray ->
                val z = dot(forward, ray)
                if (z <= .00001f) return null
                dot(side, ray) / z to dot(up, ray) / z
            }
            .distinct()
            .sortedWith(compareBy({ it.first }, { it.second }))
    fun chain(sequence: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
        val result = mutableListOf<Pair<Float, Float>>()
        for (p in sequence) {
            while (result.size >= 2) {
                val a = result[result.lastIndex - 1]
                val b = result.last()
                if (
                    (b.first - a.first) * (p.second - a.second) >
                        (b.second - a.second) * (p.first - a.first)
                )
                    break
                result.removeAt(result.lastIndex)
            }
            result += p
        }
        return result.dropLast(1)
    }
    val hull = chain(points) + chain(points.asReversed())
    if (hull.size < 3) return null
    fun ray(p: Pair<Float, Float>) =
        FloatArray(3) { forward[it] + side[it] * p.first + up[it] * p.second }
    val planes =
        hull.indices.map { index ->
            val n =
                unit(cross3(ray(hull[index]), ray(hull[(index + 1) % hull.size]))) ?: return null
            listOf(n[0], n[1], n[2], -dot(n, eye))
        }
    return VideoCutout(planes)
}

/** A corner of a clipped triangle: monitor-local position in scene units, and image coordinates. */
private data class Vertex(
    val x: Float,
    val y: Float,
    val z: Float,
    val u: Float,
    val v: Float,
)

/** The point where the edge from [a] to [b] crosses a border at distances [da] and [db] from it. */
private fun crossing(a: Vertex, da: Float, b: Vertex, db: Float): Vertex {
    val f = da / (da - db)
    return Vertex(
        a.x + (b.x - a.x) * f,
        a.y + (b.y - a.y) * f,
        a.z + (b.z - a.z) * f,
        a.u + (b.u - a.u) * f,
        a.v + (b.v - a.v) * f,
    )
}

/**
 * The part of a convex [polygon] where [distance] is not negative. The rest goes to [outside], if
 * given. Points on the cut belong to both parts.
 */
private inline fun cut(
    polygon: List<Vertex>,
    outside: MutableList<Vertex>? = null,
    distance: (Vertex) -> Float,
): List<Vertex> {
    val inside = ArrayList<Vertex>()
    var a = polygon.last()
    var da = distance(a)
    for (b in polygon) {
        val db = distance(b)
        if ((da >= 0f) != (db >= 0f)) {
            val edge = crossing(a, da, b, db)
            inside += edge
            outside?.add(edge)
        }
        if (db >= 0f) inside += b else outside?.add(b)
        a = b
        da = db
    }
    return inside
}

private enum class ScreenSide {
    Inside,
    Outside,
    Across,
}

/** Where the triangle with the corners [a], [b] and [c] lies on the image, seen from [bounds]. */
private fun screenSide(uv: FloatArray, a: Int, b: Int, c: Int, bounds: FloatArray): ScreenSide {
    var inside = true
    for (axis in 0..1) {
        val first = uv[a * 2 + axis]
        val second = uv[b * 2 + axis]
        val third = uv[c * 2 + axis]
        val low = bounds[axis]
        val high = bounds[axis + 2]
        if (first < low && second < low && third < low) return ScreenSide.Outside
        if (first > high && second > high && third > high) return ScreenSide.Outside
        inside =
            inside &&
                first >= low &&
                second >= low &&
                third >= low &&
                first <= high &&
                second <= high &&
                third <= high
    }
    return if (inside) ScreenSide.Inside else ScreenSide.Across
}

/**
 * The part of [triangle] on the screen [bounds]: left, top, right and bottom as image coordinates.
 */
private fun clipToScreen(triangle: List<Vertex>, bounds: FloatArray): List<Vertex> {
    var polygon = triangle
    for (edge in 0..3) {
        if (polygon.isEmpty()) break
        polygon =
            cut(polygon) {
                when (edge) {
                    0 -> it.u - bounds[0]
                    1 -> it.v - bounds[1]
                    2 -> bounds[2] - it.u
                    else -> bounds[3] - it.v
                }
            }
    }
    return polygon
}

private fun distance(v: Vertex, plane: List<Float>) =
    plane[0] * v.x + plane[1] * v.y + plane[2] * v.z + plane[3]

/** The planes of a cutout in one array, four numbers each, for testing many triangles. */
private fun VideoCutout.flattened() = FloatArray(planes.size * 4) { planes[it / 4][it % 4] }

/**
 * Whether the triangle with the corners [a], [b] and [c] in [xyz] lies outside one of [planes], so
 * that the cutout leaves it whole.
 */
private fun clearOf(planes: FloatArray, xyz: FloatArray, a: Int, b: Int, c: Int): Boolean {
    var k = 0
    while (k < planes.size) {
        if (behind(planes, k, xyz, a) && behind(planes, k, xyz, b) && behind(planes, k, xyz, c))
            return true
        k += 4
    }
    return false
}

private fun behind(planes: FloatArray, k: Int, xyz: FloatArray, i: Int) =
    planes[k] * xyz[i * 3] +
        planes[k + 1] * xyz[i * 3 + 1] +
        planes[k + 2] * xyz[i * 3 + 2] +
        planes[k + 3] < 0f

/** Collects the corners of the visible triangles without an object for each number. */
private class CornerBuffer(corners: Int) {
    private var positions = FloatArray(corners * 3)
    private var tex = FloatArray(corners * 2)
    private var size = 0

    fun add(x: Float, y: Float, z: Float, u: Float, v: Float) {
        if (size * 2 == tex.size) {
            val larger = maxOf(size * 2, 96)
            positions = positions.copyOf(larger * 3)
            tex = tex.copyOf(larger * 2)
        }
        positions[size * 3] = x
        positions[size * 3 + 1] = y
        positions[size * 3 + 2] = z
        tex[size * 2] = u
        tex[size * 2 + 1] = 1f - v
        size++
    }

    fun geometry() =
        VideoGeometry(positions.copyOf(size * 3), tex.copyOf(size * 2), IntArray(size) { it })
}

/** The convex pieces of [piece] outside [cutout]; [piece] itself when they do not overlap. */
private fun outsideCutout(piece: List<Vertex>, cutout: VideoCutout): List<List<Vertex>> {
    if (cutout.planes.any { plane -> piece.all { distance(it, plane) < 0f } }) return listOf(piece)
    if (cutout.planes.all { plane -> piece.all { distance(it, plane) >= 0f } }) return emptyList()
    var inside = piece
    val outside = mutableListOf<List<Vertex>>()
    // If a plane rejects the whole polygon, the original needs no splits.
    for (plane in cutout.planes) {
        if (inside.size < 3) break
        val rest = mutableListOf<Vertex>()
        inside = cut(inside, rest) { distance(it, plane) }
        if (rest.size >= 3) outside += rest
    }
    return if (inside.size < 3) listOf(piece) else outside
}

/**
 * The visible triangles of an image of [width] by [height] scene units on [mesh], or on its flat
 * plane without one.
 *
 * Only the screens in [rects] are kept: left, top, right and bottom of each in image coordinates,
 * shrunk around its center by the fraction [spacing]. The regions in [cutouts] are left out.
 */
internal fun clippedVideoGeometry(
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
    rects: FloatArray,
    spacing: Float,
    cutouts: List<VideoCutout> = emptyList(),
): VideoGeometry {
    val xyz =
        mesh?.positions
            ?: floatArrayOf(
                -width / 2,
                height / 2,
                0f,
                width / 2,
                height / 2,
                0f,
                -width / 2,
                -height / 2,
                0f,
                width / 2,
                -height / 2,
                0f,
            )
    val uv = mesh?.texCoords ?: floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    val indices = mesh?.indices ?: intArrayOf(0, 2, 1, 1, 2, 3)
    if (cutouts.isEmpty() && videoCoverageIsFull(rects, spacing))
        return VideoGeometry(
            xyz,
            FloatArray(uv.size) { if (it % 2 == 1) 1f - uv[it] else uv[it] },
            indices,
        )
    fun vertex(i: Int) =
        Vertex(xyz[i * 3], xyz[i * 3 + 1], xyz[i * 3 + 2], uv[i * 2], uv[i * 2 + 1])
    val corners = CornerBuffer(indices.size + indices.size / 4)
    val cutoutPlanes = cutouts.map { it.flattened() }
    for (r in 0 until rects.size / 4) {
        val k = r * 4
        val cx = (rects[k] + rects[k + 2]) * .5f
        val cy = (rects[k + 1] + rects[k + 3]) * .5f
        val scale = 1f - spacing
        val bounds =
            floatArrayOf(
                cx + (rects[k] - cx) * scale,
                cy + (rects[k + 1] - cy) * scale,
                cx + (rects[k + 2] - cx) * scale,
                cy + (rects[k + 3] - cy) * scale,
            )
        for (t in indices.indices step 3) {
            val a = indices[t]
            val b = indices[t + 1]
            val c = indices[t + 2]
            val side = screenSide(uv, a, b, c, bounds)
            if (side == ScreenSide.Outside) continue
            // Most triangles lie on one screen with nothing in front of them, and stay whole.
            if (side == ScreenSide.Inside && cutoutPlanes.all { clearOf(it, xyz, a, b, c) }) {
                for (i in t..t + 2) {
                    val k3 = indices[i] * 3
                    val k2 = indices[i] * 2
                    corners.add(xyz[k3], xyz[k3 + 1], xyz[k3 + 2], uv[k2], uv[k2 + 1])
                }
                continue
            }
            val triangle = listOf(vertex(a), vertex(b), vertex(c))
            var pieces = listOf(clipToScreen(triangle, bounds)).filter { it.size >= 3 }
            for (cutout in cutouts) pieces = pieces.flatMap { outsideCutout(it, cutout) }
            // Each piece is convex, so a fan from its first corner fills it.
            for (piece in pieces) for (i in 1 until piece.size - 1) for (v in
                listOf(piece[0], piece[i], piece[i + 1])) corners.add(v.x, v.y, v.z, v.u, v.v)
        }
    }
    return corners.geometry()
}
