package dev.floatdesk.client.geometry

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Placement of one triangle of the invisible input grid.
 *
 * The native model holds unit right triangles and cannot change its vertices, but it can move its
 * nodes. Two nested nodes give a triangle any shape: turn the unit triangle by [childRotation],
 * stretch it by [scale], turn it by [rotation] and move it to [center]. Quaternions are
 * [x, y, z, w]; [center] is monitor-local and [scale] a length, both in scene units.
 */
internal data class InteractionPatch(
    val center: FloatArray,
    val rotation: FloatArray,
    val scale: FloatArray,
    val childRotation: FloatArray,
)

/** [interactionPatches] over the whole image of [mesh]. */
internal fun interactionPatches(
    mesh: MonitorMesh,
    columns: Int = 12,
    rows: Int = 8,
): List<InteractionPatch> = interactionPatches(mesh.width, mesh.height, mesh, columns, rows)

/**
 * Triangles covering an image of [width] by [height] scene units on [mesh], or on its flat plane
 * without one. There are two for each cell, row by row from the image's top left.
 */
internal fun interactionPatches(
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
    columns: Int = 12,
    rows: Int = 8,
): List<InteractionPatch> =
    gridPatches(
        floatArrayOf(-.5f * width, .5f * height, .5f * width, -.5f * height),
        mesh,
        columns,
        rows,
    )

/**
 * The same [count] triangles divided among several [areas] of [mesh], so that everything between
 * them lets a pointer through. An area is its left, top, right and bottom edge in flat scene units.
 * Later ones are in front. If there are more than the triangles can cover, the first are left out.
 */
internal fun interactionAreaPatches(
    areas: List<FloatArray>,
    mesh: MonitorMesh,
    count: Int,
): List<InteractionPatch> {
    val cells = count / 2
    val covered = areas.takeLast(cells)
    require(covered.isNotEmpty())
    val each = cells / covered.size
    val rows = sqrt(each.toFloat()).toInt()
    val patches = covered.flatMap { gridPatches(it, mesh, each / rows, rows) }
    // The model always has all its triangles. Those left over lie on ones that are in use.
    return patches + List(count - patches.size) { patches[it % patches.size] }
}

/** Two triangles for each cell of a grid over [area], given as its left, top, right and bottom. */
private fun gridPatches(
    area: FloatArray,
    mesh: MonitorMesh?,
    columns: Int,
    rows: Int,
): List<InteractionPatch> = buildList {
    val (left, top, right, bottom) = area
    for (row in 0 until rows) for (col in 0 until columns) {
        fun p(x: Int, y: Int): FloatArray {
            val flat =
                floatArrayOf(
                    left + (right - left) * (col + x) / columns,
                    top + (bottom - top) * (row + y) / rows,
                    0f,
                )
            return mesh?.project(flat) ?: flat
        }
        val a = p(0, 0)
        val b = p(1, 0)
        val c = p(0, 1)
        val d = p(1, 1)
        add(trianglePatch(a, c, b))
        add(trianglePatch(b, c, d))
    }
}

/**
 * Exact affine transform of the unit right triangle to the monitor-local corners [a], [b] and [c],
 * as two rotations around a diagonal scale (a singular value decomposition in the triangle's
 * plane). The corners must not lie on one line.
 */
private fun trianglePatch(a: FloatArray, b: FloatArray, c: FloatArray): InteractionPatch {
    val first = subtract(b, a)
    val second = subtract(c, a)
    val right = unit(first)
    val normal = unit(cross3(first, second))
    val up = unit(cross3(normal, right))
    // In the triangle's plane its edges are (l, 0) and (shear, h).
    val l = wideDot(first, right).toDouble()
    val shear = wideDot(second, right).toDouble()
    val h = wideDot(second, up).toDouble()
    val angle = .5 * atan2(2 * l * shear, l * l - shear * shear - h * h)
    val co = cos(angle)
    val si = sin(angle)
    val sx = hypot(l * co + shear * si, h * si)
    val sy = l * h / sx
    val ux = (l * co + shear * si) / sx
    val uy = h * si / sx
    val x = FloatArray(3) { (right[it] * ux + up[it] * uy).toFloat() }
    val y = FloatArray(3) { (-right[it] * uy + up[it] * ux).toFloat() }
    return InteractionPatch(
        a,
        quaternionFromAxes(x, y, normal),
        floatArrayOf(sx.toFloat(), sy.toFloat(), 1f),
        floatArrayOf(0f, 0f, -sin(angle / 2).toFloat(), cos(angle / 2).toFloat()),
    )
}

private fun unit(v: FloatArray): FloatArray {
    val length = sqrt(wideDot(v, v))
    return FloatArray(3) { v[it] / length }
}

/** The rotation whose turned axes are the perpendicular unit vectors [x], [y] and [z]. */
private fun quaternionFromAxes(x: FloatArray, y: FloatArray, z: FloatArray): FloatArray {
    val trace = x[0] + y[1] + z[2]
    return if (trace > 0) {
        val t = sqrt(trace + 1) * 2
        floatArrayOf((y[2] - z[1]) / t, (z[0] - x[2]) / t, (x[1] - y[0]) / t, t / 4)
    } else if (x[0] > y[1] && x[0] > z[2]) {
        val t = sqrt(1 + x[0] - y[1] - z[2]) * 2
        floatArrayOf(t / 4, (y[0] + x[1]) / t, (z[0] + x[2]) / t, (y[2] - z[1]) / t)
    } else if (y[1] > z[2]) {
        val t = sqrt(1 + y[1] - x[0] - z[2]) * 2
        floatArrayOf((y[0] + x[1]) / t, t / 4, (z[1] + y[2]) / t, (z[0] - x[2]) / t)
    } else {
        val t = sqrt(1 + z[2] - x[0] - y[1]) * 2
        floatArrayOf((z[0] + x[2]) / t, (z[1] + y[2]) / t, t / 4, (x[1] - y[0]) / t)
    }
}
