package dev.floatdesk.client.cursor

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.WorkspaceChart
import dev.floatdesk.client.geometry.desktopSphericalMesh
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.geometry.workspaceChart
import dev.floatdesk.client.workspace.Pose

/**
 * Where a surface lies in the cursor map: the rectangle that takes the mouse, and the outline as it
 * is seen, clockwise from the top left.
 */
internal class SurfaceFootprint(val bounds: FocusRect, val outline: List<Pair<Float, Float>>)

/**
 * The chart for a [desktop] seen from [seat], in the axes of [origin]. Close to a pole of those
 * axes the desktop's own are used. See [workspaceChart] for the other arguments.
 */
internal fun desktopChart(
    seat: FloatArray,
    origin: Pose?,
    desktop: Pose,
    width: Float,
    height: Float,
    curveCenter: FloatArray?,
): WorkspaceChart? =
    origin?.let { workspaceChart(seat, it.rotation, desktop, width, height, curveCenter) }
        ?: workspaceChart(seat, desktop.rotation, desktop, width, height, curveCenter)

/**
 * The place of the visible [region] of a surface on the [chart], or null if the chart has none.
 *
 * The cursor map and the layout commands both use this, so what a command puts side by side is side
 * by side for the mouse. The surface is taken as it curves for a wearer in the seat who looks at
 * its [curveCenter], which is null for a flat one. Like that of the desktop, its presented curve
 * follows the gaze.
 *
 * [desktop] is the rectangle that the desktop image takes in the result, and [toDesktop] is applied
 * to the image coordinates before.
 */
internal fun surfaceFootprint(
    chart: WorkspaceChart,
    pose: Pose,
    width: Float,
    height: Float,
    curveCenter: FloatArray?,
    region: FocusRect,
    desktop: FocusRect,
    toDesktop: (Float, Float) -> Pair<Float, Float>? = { u, v -> u to v },
): SurfaceFootprint? {
    if (!(width > 0f && height > 0f) || !width.isFinite() || !height.isFinite()) return null
    val eye = viewerInMonitor(chart.seat, pose.position, pose.rotation)
    if (!eye.all { it.isFinite() }) return null
    val mesh = curveCenter?.let {
        if (distance(eye, it) <= .0001f) return null
        desktopSphericalMesh(width, height, eye, it, 0f)
    }
    fun world(u: Float, v: Float): FloatArray {
        val flat = floatArrayOf((u - .5f) * width, (.5f - v) * height, 0f)
        return transformPoint(pose, mesh?.project(flat) ?: flat)
    }
    // Top, right, bottom and left, each with both of its corners.
    val boundary =
        (0..3).flatMap { edge ->
            (0..EdgeSteps).map { step ->
                val t = step.toFloat() / EdgeSteps
                val u =
                    region.left +
                        (region.right - region.left) * floatArrayOf(t, 1f, 1 - t, 0f)[edge]
                val v =
                    region.top + (region.bottom - region.top) * floatArrayOf(0f, t, 1f, 1 - t)[edge]
                world(u, v)
            }
        }
    val points =
        chart.footprint(world(region.centerU, region.centerV), boundary)?.map { (u, v) ->
            val (x, y) = toDesktop(u, v) ?: return null
            desktop.left + x * (desktop.right - desktop.left) to
                desktop.top + y * (desktop.bottom - desktop.top)
        } ?: return null
    val edges = points.chunked(EdgeSteps + 1).map(::meanPoint)
    return SurfaceFootprint(
        // An edge bows in the map. Its mean keeps the apparent size, and its outermost point would
        // make a thin panel several times too wide.
        FocusRect(
            edges.minOf { it.first },
            edges.minOf { it.second },
            edges.maxOf { it.first },
            edges.maxOf { it.second },
        ),
        points,
    )
}

private const val EdgeSteps = 8

/** Mean position along evenly sampled [points] of a line. */
private fun meanPoint(points: List<Pair<Float, Float>>): Pair<Float, Float> {
    fun mean(value: (Pair<Float, Float>) -> Float) =
        (points.sumOf { value(it).toDouble() } -
                (value(points.first()) + value(points.last())).toDouble() * .5)
            .toFloat() / (points.size - 1)
    return mean { it.first } to mean { it.second }
}

/**
 * The rectangle in the map for [source], if it continues the picture of a pane that shows
 * [shownSource] in [shown].
 *
 * The cursor then crosses from the pane to its menu at the pixel where the desktop has it. The
 * menu's own footprint is off by up to 85 pixels where panes are turned or far from the middle, and
 * there the cursor would be on the pane while the application has it in the menu.
 */
internal fun continuedBounds(
    shown: FocusRect,
    shownSource: FocusRect,
    source: FocusRect,
): FocusRect? {
    val scaleX = (shown.right - shown.left) / (shownSource.right - shownSource.left)
    val scaleY = (shown.bottom - shown.top) / (shownSource.bottom - shownSource.top)
    if (!(scaleX > 0f && scaleY > 0f) || !scaleX.isFinite() || !scaleY.isFinite()) return null
    return FocusRect(
        shown.left + (source.left - shownSource.left) * scaleX,
        shown.top + (source.top - shownSource.top) * scaleY,
        shown.left + (source.right - shownSource.left) * scaleX,
        shown.top + (source.bottom - shownSource.top) * scaleY,
    )
}

/** The patch of a rectangle [bounds] in the map that shows [source]. */
internal fun cursorPatch(
    key: String,
    bounds: FocusRect,
    source: FocusRect,
    depth: Float,
    front: Boolean,
    outline: List<Pair<Float, Float>>? = null,
): CursorPatch {
    val corners =
        listOf(
            bounds.left to bounds.top,
            bounds.right to bounds.top,
            bounds.right to bounds.bottom,
            bounds.left to bounds.bottom,
        )
    return CursorPatch(key, corners, source, depth, front, outline ?: corners)
}
