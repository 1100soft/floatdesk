package dev.floatdesk.client.geometry

/**
 * The flat frame shown behind an image while it is resized. [center] is monitor-local and the sizes
 * are lengths, all in scene units. [normal] points to the viewer and [up] to the image's top; both
 * are monitor-local unit vectors.
 */
internal data class ResizeFrameGeometry(
    val center: FloatArray,
    val normal: FloatArray,
    val up: FloatArray,
    val width: Float,
    val height: Float,
)

/**
 * The frame behind the sphere's tangent plane, with corners on the image's viewing rays. It is
 * monitor-local, in scene units.
 */
internal fun curvedResizeFrame(mesh: MonitorMesh): ResizeFrameGeometry {
    val offset = mesh.geometryRadius * .003f
    val n = mesh.normal
    val xAxis = mesh.tangentX
    val yAxis = mesh.tangentY
    val base = FloatArray(3) { mesh.eye[it] - n[it] * (mesh.geometryRadius + offset) }
    var minX = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    // A wraparound desktop crosses the tangent-plane horizon. Perspective projection
    // there has an asymptote; use a finite orthographic backing frame for that case.
    val wraparound =
        (0 until mesh.positions.size / 3).any { v ->
            val i = v * 3
            wideDot(FloatArray(3) { mesh.positions[i + it] - mesh.eye[it] }, n) >
                -mesh.geometryRadius * .05f
        }
    // A curved outline can extend beyond its four corners. Include its complete perimeter.
    for (row in 0..mesh.rows) for (col in 0..mesh.columns) {
        if (!wraparound && row != 0 && row != mesh.rows && col != 0 && col != mesh.columns) continue
        if (
            mesh.focus == null &&
                ((row != 0 && row != mesh.rows) || (col != 0 && col != mesh.columns))
        )
            continue
        val i = (row * (mesh.columns + 1) + col) * 3
        val ray = FloatArray(3) { mesh.positions[i + it] - mesh.eye[it] }
        val t = if (wraparound) 1f else -(mesh.geometryRadius + offset) / wideDot(ray, n)
        val p = FloatArray(3) { mesh.eye[it] + ray[it] * t - base[it] }
        val px = wideDot(p, xAxis)
        val py = wideDot(p, yAxis)
        minX = minOf(minX, px)
        maxX = maxOf(maxX, px)
        minY = minOf(minY, py)
        maxY = maxOf(maxY, py)
    }
    return ResizeFrameGeometry(
        FloatArray(3) {
            base[it] + xAxis[it] * (minX + maxX) * .5f + yAxis[it] * (minY + maxY) * .5f
        },
        n,
        yAxis,
        maxX - minX,
        maxY - minY,
    )
}

/**
 * Parallel backing plane, perspective-corrected to the flat image's corner rays. [eye] is
 * monitor-local; without a usable one the frame has the image's own size. Lengths are scene units.
 */
internal fun flatResizeFrame(width: Float, height: Float, eye: FloatArray?): ResizeFrameGeometry {
    val offset = minOf(width, height) * .01f
    val factor = if (eye != null && eye[2] > .1f) (eye[2] + offset) / eye[2] else 1f
    val center =
        floatArrayOf(
            (eye?.get(0) ?: 0f) * (1f - factor),
            (eye?.get(1) ?: 0f) * (1f - factor),
            -offset,
        )
    return ResizeFrameGeometry(
        center,
        floatArrayOf(0f, 0f, 1f),
        floatArrayOf(0f, 1f, 0f),
        width * factor,
        height * factor,
    )
}

/**
 * [width] by [height] scene units resized by [factor], or null when the result is not usable.
 *
 * Preview and release both use this one aspect-preserving size. It has a floor and no fixed
 * workspace-size ceiling.
 */
internal fun resizeDimensions(width: Float, height: Float, factor: Float): Pair<Float, Float>? {
    if (
        !width.isFinite() ||
            !height.isFinite() ||
            !factor.isFinite() ||
            width <= 0f ||
            height <= 0f ||
            factor <= 0f
    )
        return null
    // An object already under the floor must stay put when the grab starts at factor 1.
    val scale = maxOf(factor, minOf(1f, .28f / width), minOf(1f, .16f / height))
    val w = width * scale
    val h = height * scale
    return if (w.isFinite() && h.isFinite()) w to h else null
}

/**
 * Corner-handle length in the surface's local units. 1.4 cm at arm's length (0.40 m), growing in
 * proportion to the viewing distance so every handle keeps that angle, including on a thin panel.
 */
internal fun resizeHandleEdge(distanceM: Float, localPerMeter: Float): Float {
    val scale = localPerMeter.takeIf { it.isFinite() && it > 0f } ?: 1f
    val distance = distanceM.takeIf { it.isFinite() && it >= .05f } ?: .40f
    return .014f * scale * distance / .40f
}

/**
 * Monitor-local place for a corner handle, in scene units. [x] and [y] are -1 or 1 and select the
 * corner toward the image's right and top. The handle sits on the submitted aperture, moved toward
 * [eye] by up to [clearance] to avoid coplanar clipping.
 */
internal fun resizeHandlePosition(
    x: Int,
    y: Int,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
    eye: FloatArray?,
    clearance: Float,
): FloatArray {
    val flat = floatArrayOf(x * width * .5f, y * height * .5f, 0f)
    val point = mesh?.project(flat, onTriangles = true) ?: flat
    if (eye == null) return point.also { it[2] += clearance }
    val delta = FloatArray(3) { eye[it] - point[it] }
    val length = wideLength(delta)
    if (length < 1e-6f) return point
    val offset = minOf(clearance, length * .5f)
    return FloatArray(3) { point[it] + delta[it] * offset / length }
}

/**
 * Aspect-preserving size factor for a hand that moved by [dx] and [dy] scene units along the pane's
 * frozen right and top axes, holding the corner [x], [y] (each -1 or 1). [base] is the factor at
 * the start of the movement.
 */
internal fun cornerResizeFactor(
    width: Float,
    height: Float,
    x: Int,
    y: Int,
    dx: Float,
    dy: Float,
    base: Float = 1f,
): Float {
    val radius = (width * width + height * height) * .25f
    return if (radius > 0f) base + (dx * x * width * .5f + dy * y * height * .5f) / radius else base
}

/**
 * Size factor for a hand now at [projection], which grabbed the pane at [grabbed]. Both are lengths
 * along the diagonal from the pane's center to its corner, at [radius]. The factor is relative to
 * the grabbed point, so a hit away from the corner does not resize immediately. NaN when it cannot
 * be calculated.
 */
internal fun anchoredCornerFactor(projection: Float, grabbed: Float, radius: Float): Float {
    if (!projection.isFinite() || !grabbed.isFinite() || !(radius > 0f)) return Float.NaN
    return 1f + (projection - grabbed) / radius
}
