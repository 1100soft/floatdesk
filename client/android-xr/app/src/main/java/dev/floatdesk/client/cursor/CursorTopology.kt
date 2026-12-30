package dev.floatdesk.client.cursor

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.add
import kotlin.math.abs

/**
 * One surface in the 2D map that the mouse moves in. The map is what the wearer sees from the saved
 * seat, flattened into the pixels of the desktop and continued around it, with y pointing down.
 *
 * [points] are the corners of its upright rectangle, clockwise from the top left. [outline] is the
 * seen shape, which decides only whether overlap marks are drawn. [source] is the shown part of the
 * host desktop in pixels. [depth] is the viewing distance, and the pane with the smallest one gets
 * the cursor. [front] marks panes in front of the desktop.
 */
internal data class CursorPatch(
    val key: String,
    val points: List<Pair<Float, Float>>,
    val source: FocusRect,
    val depth: Float,
    val front: Boolean,
    val outline: List<Pair<Float, Float>> = points,
) {
    val viewBounds =
        FocusRect(
            points.minOf { it.first },
            points.minOf { it.second },
            points.maxOf { it.first },
            points.maxOf { it.second },
        )

    fun valid() =
        depth.isFinite() &&
            viewBounds.left.isFinite() &&
            viewBounds.right.isFinite() &&
            viewBounds.top.isFinite() &&
            viewBounds.bottom.isFinite() &&
            viewBounds.right - viewBounds.left > .00001f &&
            viewBounds.bottom - viewBounds.top > .00001f &&
            source.left.isFinite() &&
            source.right.isFinite() &&
            source.top.isFinite() &&
            source.bottom.isFinite() &&
            source.right > source.left &&
            source.bottom > source.top
}

/**
 * The whole map. The host multiplies mouse movement by [scale] in x and y. An empty map switches
 * the remapping off.
 */
internal data class CursorTopology(
    val patches: List<CursorPatch> = emptyList(),
    val scale: Pair<Float, Float> = .001f to .001f,
)

/** Keep the last published owner while the wake frame has no usable geometry. */
internal fun holdCursorMap(enabled: Boolean, remap: Boolean, geometryReady: Boolean) =
    enabled && remap && !geometryReady

/**
 * A line from [a] to [b] in host pixels, drawn on the surface [back] where a pane in front of it
 * ends.
 */
internal data class CursorWire(
    val back: String,
    val a: Pair<Float, Float>,
    val b: Pair<Float, Float>,
)

/** Map [point] through one triangle of the patch, or null if it lies outside. */
private fun patchTriangle(
    patch: CursorPatch,
    point: Pair<Float, Float>,
    ai: Int,
    bi: Int,
    ci: Int,
): Pair<Float, Float>? {
    val a = patch.points[ai]
    val b = patch.points[bi]
    val c = patch.points[ci]
    val det =
        (b.second - c.second) * (a.first - c.first) + (c.first - b.first) * (a.second - c.second)
    if (abs(det) < 1e-10f) return null
    val u =
        ((b.second - c.second) * (point.first - c.first) +
            (c.first - b.first) * (point.second - c.second)) / det
    val v =
        ((c.second - a.second) * (point.first - c.first) +
            (a.first - c.first) * (point.second - c.second)) / det
    if (u < -.0001f || v < -.0001f || u + v > 1.0001f) return null
    fun x(i: Int) = if (i == 0 || i == 3) patch.source.left else patch.source.right
    fun y(i: Int) = if (i < 2) patch.source.top else patch.source.bottom
    return u * x(ai) + v * x(bi) + (1 - u - v) * x(ci) to
        u * y(ai) + v * y(bi) + (1 - u - v) * y(ci)
}

/** The host pixel shown at a [point] of the map, or null outside this patch. */
internal fun CursorPatch.sourceAt(point: Pair<Float, Float>): Pair<Float, Float>? {
    if (!viewBounds.contains(point.first, point.second)) return null
    return patchTriangle(this, point, 0, 1, 2) ?: patchTriangle(this, point, 0, 2, 3)
}

/** Surfaces placed side by side share an edge only up to rounding. In desktop pixels. */
private const val MinOverlap = 1f

/**
 * Whether two seen shapes cover each other. Each is shrunk by a hundredth towards its middle first,
 * so that shapes which only touch do not count.
 */
private fun outlinesOverlap(
    a: List<Pair<Float, Float>>,
    b: List<Pair<Float, Float>>,
): Boolean {
    fun shrunk(shape: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
        val x = shape.map { it.first }.average().toFloat()
        val y = shape.map { it.second }.average().toFloat()
        return shape.map { x + (it.first - x) * .99f to y + (it.second - y) * .99f }
    }
    fun side(p: Pair<Float, Float>, q: Pair<Float, Float>, r: Pair<Float, Float>) =
        (q.first - p.first) * (r.second - p.second) - (q.second - p.second) * (r.first - p.first)
    fun inside(p: Pair<Float, Float>, shape: List<Pair<Float, Float>>) =
        shape.indices.count { i ->
            val q = shape[i]
            val r = shape[(i + 1) % shape.size]
            (q.second > p.second) != (r.second > p.second) &&
                p.first <
                    q.first + (p.second - q.second) * (r.first - q.first) / (r.second - q.second)
        } % 2 == 1
    val s = shrunk(a)
    val t = shrunk(b)
    if (inside(s[0], t) || inside(t[0], s)) return true
    return s.indices.any { i ->
        val p = s[i]
        val q = s[(i + 1) % s.size]
        t.indices.any { j ->
            val r = t[j]
            val u = t[(j + 1) % t.size]
            side(p, q, r) * side(p, q, u) < 0f && side(r, u, p) * side(r, u, q) < 0f
        }
    }
}

/**
 * The same logical shadow is visible on every layer behind its owner that the owner is seen to
 * cover.
 */
internal fun CursorTopology.wires(): List<CursorWire> = buildList {
    for (front in patches.filter { it.front }) for (back in
        patches.filter { it.key != front.key && it.depth > front.depth }) {
        val f = front.viewBounds
        val b = back.viewBounds
        fun edge(x0: Float, y0: Float, x1: Float, y1: Float) {
            val a = back.sourceAt(x0 to y0) ?: return
            val end = back.sourceAt(x1 to y1) ?: return
            if (x0 != x1 || y0 != y1) add(CursorWire(back.key, a, end))
        }
        val left = maxOf(f.left, b.left)
        val right = minOf(f.right, b.right)
        val top = maxOf(f.top, b.top)
        val bottom = minOf(f.bottom, b.bottom)
        val overlap = right - left > MinOverlap && bottom - top > MinOverlap
        if (overlap && outlinesOverlap(front.outline, back.outline)) {
            edge(left, top, right, top)
            edge(right, top, right, bottom)
            edge(right, bottom, left, bottom)
            edge(left, bottom, left, top)
        }
    }
}

/**
 * The outlines for the layout preview. Five numbers for each line: two end points, and 1 for a pane
 * in front.
 */
internal fun CursorTopology.debugSegments(): FloatArray =
    patches
        .flatMap { p ->
            (0..3).flatMap { i ->
                val a = p.points[i]
                val b = p.points[(i + 1) % 4]
                listOf(a.first, a.second, b.first, b.second, if (p.front) 1f else 0f)
            }
        }
        .toFloatArray()

/** Reduce tessellation, rather than silently disabling routing when a map exceeds one datagram. */
internal fun CursorTopology.coarsened(): CursorTopology {
    val reduced =
        patches
            .groupBy { it.key }
            .values
            .flatMap { group ->
                group
                    .groupBy { it.source.top to it.source.bottom }
                    .values
                    .flatMap { row ->
                        row.sortedBy { it.source.left }
                            .chunked(2)
                            .flatMap { pair ->
                                val a = pair.first()
                                val b = pair.getOrNull(1)
                                if (
                                    b != null &&
                                        a.source.right == b.source.left &&
                                        a.points[1] == b.points[0] &&
                                        a.points[2] == b.points[3]
                                )
                                    listOf(
                                        a.copy(
                                            points =
                                                listOf(
                                                    a.points[0],
                                                    b.points[1],
                                                    b.points[2],
                                                    a.points[3],
                                                ),
                                            source = a.source.copy(right = b.source.right),
                                            depth = (a.depth + b.depth) * .5f,
                                        )
                                    )
                                else pair
                            }
                    }
            }
    return copy(patches = reduced)
}
