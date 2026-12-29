package dev.floatdesk.client.layout

import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import kotlin.math.abs

/** An axis-aligned rectangle around [center]. The third coordinate is carried along unchanged. */
internal data class LayoutBox(val center: FloatArray, val width: Float, val height: Float)

/** Seat each rectangle against the desktop or an earlier rectangle in nearest-first order. */
internal fun snapLayoutBoxes(boxes: List<LayoutBox>): List<FloatArray> {
    if (boxes.isEmpty()) return emptyList()
    val anchor = boxes[0].center
    val ordered =
        (1 until boxes.size).sortedBy { i ->
            val dx = boxes[i].center[0] - anchor[0]
            val dy = boxes[i].center[1] - anchor[1]
            dx * dx + dy * dy
        }
    val placed = linkedMapOf(0 to anchor.copyOf())
    val epsilon = .00001f
    for (i in ordered) {
        val box = boxes[i]
        val origin = box.center
        fun clear(x: Float, y: Float) = placed.none { (j, p) ->
            abs(p[0] - x) < (box.width + boxes[j].width) * .5f - epsilon &&
                abs(p[1] - y) < (box.height + boxes[j].height) * .5f - epsilon
        }
        var best: FloatArray? = null
        var bestDistance = Float.POSITIVE_INFINITY
        fun consider(x: Float, y: Float) {
            if (!clear(x, y)) return
            val dx = x - origin[0]
            val dy = y - origin[1]
            val distance = dx * dx + dy * dy
            if (distance < bestDistance) {
                bestDistance = distance
                best = floatArrayOf(x, y, origin[2])
            }
        }
        // Each earlier box contributes four contact segments. On each segment,
        // the closest clear point is the orthogonal projection or a blocker endpoint.
        for ((j, p) in placed) {
            for (axis in 0..1) {
                val along = 1 - axis
                fun halfSpan(index: Int, dimension: Int): Float {
                    val other = boxes[index]
                    return if (dimension == 0) (box.width + other.width) * .5f
                    else (box.height + other.height) * .5f
                }
                val span = halfSpan(j, along)
                val low = p[along] - span + epsilon
                val high = p[along] + span - epsilon
                if (low > high) continue
                for (side in listOf(-1, 1)) {
                    val edge = p[axis] + side * halfSpan(j, axis)
                    fun candidate(value: Float) {
                        if (axis == 0) consider(edge, value.coerceIn(low, high))
                        else consider(value.coerceIn(low, high), edge)
                    }
                    candidate(origin[along])
                    for ((blocker, center) in placed) {
                        if (abs(edge - center[axis]) >= halfSpan(blocker, axis) - epsilon) continue
                        val blocked = halfSpan(blocker, along)
                        candidate(center[along] - blocked)
                        candidate(center[along] + blocked)
                    }
                }
            }
        }
        if (best == null) {
            val (j, p) = placed.maxBy { (index, center) -> center[0] + boxes[index].width * .5f }
            best = floatArrayOf(p[0] + (boxes[j].width + box.width) * .5f, p[1], origin[2])
        }
        placed[i] = requireNotNull(best)
    }
    return boxes.indices.map(placed::getValue)
}

/**
 * Snaps the visible objects of a layout together, as the viewer sees them. Positions are packed on
 * the viewer's tangent plane, and every object keeps its depth.
 *
 * An object's projected outline changes when it moves, so the pack is repeated until it is stable.
 * All arguments are in desk space. [boxes] are in viewer space, one for each screen in [desktop]
 * and then for each of [records], and [visible] lists the indices to pack. Its first entry is the
 * desktop, which stays.
 */
internal class LayoutPacker(
    private val workspace: WorkspaceFile,
    private val viewer: Pose,
    private val units: Float,
    private val desktop: List<MonitorPlacement>,
    private val records: List<FixedMagnifierPlacement>,
    private val boxes: List<LayoutBox>,
    private val visible: List<Int>,
) {
    private val originQ =
        requireNotNull(workspace.layoutOrigin ?: desktop.firstOrNull()?.pose).rotation

    /** Tangents of the viewing angles, with the depth as the third coordinate. */
    private val angular = visible.map { i ->
        val box = boxes[i]
        val depth = -box.center[2]
        LayoutBox(
            floatArrayOf(box.center[0] / depth, box.center[1] / depth, box.center[2]),
            box.width / depth,
            box.height / depth,
        )
    }

    private val anchors = angular.map { it.center }
    /** The last footprint of each slot. */
    private val cached = mutableMapOf<Int, Pair<FloatArray, LayoutBox>>()

    /** The new desk-space position of each visible object. */
    fun pack(): List<FloatArray> = separate(settle()).map(::worldAt)

    private fun worldAt(point: FloatArray): FloatArray {
        val depth = -point[2]
        return transformPoint(
            viewer,
            floatArrayOf(point[0] * depth, point[1] * depth, point[2]),
        )
    }

    /** The outline of one object at [point], measured with the bounds that the cursor map uses. */
    private fun footprint(slot: Int, point: FloatArray): LayoutBox {
        cached[slot]
            ?.takeIf { it.first.contentEquals(point) }
            ?.let {
                return it.second
            }
        val index = visible[slot]
        val record = records.getOrNull(index - desktop.size)
        val box = boxes[index]
        val pose =
            Pose(
                worldAt(point),
                if (record == null) desktop[index].pose.rotation
                else multiplyQuaternion(originQ, record.pose.rotation),
            )
        val bounds =
            projectedBounds(
                record?.id ?: "desktop",
                viewer,
                pose,
                box.width,
                box.height,
                workspace.sphericalWarp,
                units,
                if (record == null) desktop[index] else null,
            ) ?: return angular[slot].copy(center = point)
        val footprint =
            LayoutBox(
                floatArrayOf(
                    (bounds.left + bounds.right) * .5f,
                    -(bounds.top + bounds.bottom) * .5f,
                    point[2],
                ),
                bounds.right - bounds.left,
                bounds.bottom - bounds.top,
            )
        cached[slot] = point to footprint
        return footprint
    }

    /** Pack by the real outlines until no object moves. */
    private fun settle(): List<FloatArray> {
        var points = anchors
        for (iteration in 0 until 12) {
            val actual = points.mapIndexed(::footprint)
            val packed =
                snapLayoutBoxes(
                    actual.mapIndexed { i, box ->
                        box.copy(
                            center =
                                FloatArray(3) { axis ->
                                    anchors[i][axis] + box.center[axis] - points[i][axis]
                                }
                        )
                    }
                )
            val moved = packed.mapIndexed { i, point ->
                FloatArray(3) { axis -> point[axis] + points[i][axis] - actual[i].center[axis] }
            }
            val settled = moved.indices.all { i -> distance(moved[i], points[i]) < .00001f }
            points = moved
            if (settled) break
        }
        return points
    }

    /**
     * Resolve overlaps that remain when the nearest edge changes between two iterations, against
     * the actual footprints and from the desktop outwards.
     */
    private fun separate(points: List<FloatArray>): List<FloatArray> {
        val settled = points.toMutableList()
        val occupied = mutableListOf(footprint(0, settled[0]))
        val order =
            (1 until anchors.size).sortedBy { i ->
                val x = anchors[i][0] - anchors[0][0]
                val y = anchors[i][1] - anchors[0][1]
                x * x + y * y
            }
        for (i in order) {
            if (overlaps(occupied, footprint(i, settled[i])))
                settled[i] = nearestFree(i, settled[i], occupied)
            occupied += footprint(i, settled[i])
        }
        return settled
    }

    private fun overlaps(occupied: List<LayoutBox>, box: LayoutBox) = occupied.any {
        abs(it.center[0] - box.center[0]) < (it.width + box.width) * .5f - .00001f &&
            abs(it.center[1] - box.center[1]) < (it.height + box.height) * .5f - .00001f
    }

    /**
     * The nearest position along either axis that is free. Found by doubling, then by bisection.
     */
    private fun nearestFree(slot: Int, start: FloatArray, occupied: List<LayoutBox>): FloatArray {
        var result = start
        var best = Float.POSITIVE_INFINITY
        for (axis in 0..1) for (sign in listOf(-1, 1)) {
            fun at(delta: Float) = start.copyOf().also { it[axis] += sign * delta }
            var low = 0f
            var high = .001f
            while (high < best && overlaps(occupied, footprint(slot, at(high)))) {
                low = high
                high *= 2f
            }
            if (!high.isFinite() || high >= best) continue
            repeat(18) {
                val mid = (low + high) * .5f
                if (overlaps(occupied, footprint(slot, at(mid)))) low = mid else high = mid
            }
            if (high < best) {
                best = high
                result = at(high)
            }
        }
        return result
    }
}
