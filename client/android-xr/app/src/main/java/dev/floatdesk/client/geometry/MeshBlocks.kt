// Finding the part of a curved mesh that a ray can reach, without testing every triangle.
package dev.floatdesk.client.geometry

import kotlin.math.sqrt

/** Cells along each side of a block. */
private const val BlockCells = 8

/** Room around a block, as a factor, so that rounding never excludes a triangle that is hit. */
private const val BlockMargin = 1.01f

/**
 * The cells of a mesh in blocks of eight by eight, each with a sphere around it.
 *
 * Aiming tests several rays against every pane and the desktop in each frame. The desktop has 5120
 * triangles in 40 blocks, and a ray passes through one to three of them.
 */
internal class MeshBlocks(positions: FloatArray, private val columns: Int, private val rows: Int) {
    private val across = (columns + BlockCells - 1) / BlockCells
    val count = across * ((rows + BlockCells - 1) / BlockCells)

    /** The center of each sphere and its squared radius. */
    private val spheres = FloatArray(count * 4)

    init {
        val low = FloatArray(3)
        val high = FloatArray(3)
        for (block in 0 until count) {
            low.fill(Float.POSITIVE_INFINITY)
            high.fill(Float.NEGATIVE_INFINITY)
            eachVertex(block) { vertex ->
                for (axis in 0..2) {
                    val value = positions[vertex * 3 + axis]
                    if (value < low[axis]) low[axis] = value
                    if (value > high[axis]) high[axis] = value
                }
            }
            for (axis in 0..2) spheres[block * 4 + axis] = (low[axis] + high[axis]) * .5f
            var farthest = 0f
            eachVertex(block) { vertex ->
                val x = positions[vertex * 3] - spheres[block * 4]
                val y = positions[vertex * 3 + 1] - spheres[block * 4 + 1]
                val z = positions[vertex * 3 + 2] - spheres[block * 4 + 2]
                val squared = x * x + y * y + z * z
                if (squared > farthest) farthest = squared
            }
            val radius = sqrt(farthest) * BlockMargin
            spheres[block * 4 + 3] = radius * radius
        }
    }

    fun firstRow(block: Int) = block / across * BlockCells

    fun lastRow(block: Int) = minOf(firstRow(block) + BlockCells, rows) - 1

    fun firstColumn(block: Int) = block % across * BlockCells

    fun lastColumn(block: Int) = minOf(firstColumn(block) + BlockCells, columns) - 1

    private inline fun eachVertex(block: Int, use: (Int) -> Unit) {
        for (row in firstRow(block)..lastRow(block) + 1) for (column in
            firstColumn(block)..lastColumn(block) + 1) use(row * (columns + 1) + column)
    }

    /** Whether the line along a ray passes the sphere of [block]. Unusable rays always do. */
    fun mayHit(block: Int, origin: FloatArray, direction: FloatArray): Boolean {
        val x = spheres[block * 4] - origin[0]
        val y = spheres[block * 4 + 1] - origin[1]
        val z = spheres[block * 4 + 2] - origin[2]
        val dx = direction[0]
        val dy = direction[1]
        val dz = direction[2]
        val cx = y * dz - z * dy
        val cy = z * dx - x * dz
        val cz = x * dy - y * dx
        val beside = cx * cx + cy * cy + cz * cz
        return !(beside > spheres[block * 4 + 3] * (dx * dx + dy * dy + dz * dz))
    }
}
