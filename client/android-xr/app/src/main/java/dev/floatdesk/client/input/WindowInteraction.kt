package dev.floatdesk.client.input

import dev.floatdesk.client.net.DesktopOutput
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import kotlin.math.abs

/**
 * Limits for dragging host windows. Fractions relate to the shorter side of the desktop, of the
 * window when snapping, and of the screen at its edges. Times are in milliseconds.
 */
internal object WindowInteractionPolicy {
    const val SlopFraction = .025f
    const val MotionConfirmMs = 100L
    const val SnapFraction = .0125f
    const val AimAcquireMs = 150L
    const val GridEdgeFraction = .12f
}

/** A new place for a host window in host pixels. Without [width] and [height] it keeps its size. */
internal data class WindowMove(
    val id: Long,
    val x: Int,
    val y: Int,
    val width: Int? = null,
    val height: Int? = null,
)

/**
 * What one step of a window drag asks for: [preview] while it is held and [move] when it is
 * dropped. [suppressFocus] means that the pinch has moved too far to count as a tap, and
 * [raiseWindowId] is set once, when the window starts to move.
 */
internal data class WindowGrabUpdate(
    val move: WindowMove? = null,
    val preview: WindowMove? = null,
    val suppressFocus: Boolean = false,
    val raiseWindowId: Long? = null,
)

/** Keep the full window on the union of screens when possible, including across screen seams. */
internal fun constrainWindowMove(
    move: WindowMove,
    window: DesktopWindow,
    screens: List<DesktopOutput>,
): WindowMove {
    if (screens.isEmpty()) return move
    val width = move.width ?: window.width
    val height = move.height ?: window.height
    if (width <= 0 || height <= 0) return move
    fun covered(x: Int, y: Int): Boolean {
        val right = x.toLong() + width
        val bottom = y.toLong() + height
        val edges =
            (listOf(x.toLong(), right) +
                    screens
                        .flatMap { listOf(it.x.toLong(), it.x.toLong() + it.width) }
                        .filter { it > x && it < right })
                .distinct()
                .sorted()
        return edges.zipWithNext().all { (left, r) ->
            val intervals =
                screens
                    .filter { it.x.toLong() <= left && it.x.toLong() + it.width >= r }
                    .map { it.y.toLong() to it.y.toLong() + it.height }
                    .sortedBy { it.first }
            var end = y.toLong()
            for ((top, b) in intervals) {
                if (top > end) break
                end = maxOf(end, b)
            }
            end >= bottom
        }
    }
    val xs = (listOf(move.x) + screens.flatMap { listOf(it.x, it.x + it.width - width) }).distinct()
    val ys =
        (listOf(move.y) + screens.flatMap { listOf(it.y, it.y + it.height - height) }).distinct()
    fun score(x: Int, y: Int): Double {
        val dx = x.toDouble() - move.x
        val dy = y.toDouble() - move.y
        return dx * dx + dy * dy
    }
    val valid =
        xs.flatMap { x -> ys.map { y -> x to y } }
            .filter { (x, y) -> covered(x, y) }
            .minByOrNull { (x, y) -> score(x, y) }
    // Oversized windows cannot fit: keep a reachable portion of their top edge on one screen.
    val target =
        valid
            ?: screens
                .map { screen ->
                    val visibleWidth = minOf(width, 64, screen.width)
                    val visibleHeight = minOf(height, 32, screen.height)
                    move.x.coerceIn(
                        screen.x - width + visibleWidth,
                        screen.x + screen.width - visibleWidth,
                    ) to move.y.coerceIn(screen.y, screen.y + screen.height - visibleHeight)
                }
                .minBy { (x, y) -> score(x, y) }
    return move.copy(x = target.first, y = target.second)
}

/**
 * Align a window with the edges and centers of screens and with the edges of other windows, if one
 * is near.
 */
internal fun snapWindowMove(
    window: DesktopWindow,
    x: Int,
    y: Int,
    info: WorkspaceInfo,
): WindowMove {
    val tolerance =
        (minOf(window.width, window.height) * WindowInteractionPolicy.SnapFraction).coerceAtLeast(
            1f
        )
    val xs =
        info.screens.flatMap { listOf(it.x, it.x + it.width / 2, it.x + it.width) } +
            info.windows.filter { it.id != window.id }.flatMap { listOf(it.x, it.x + it.width) }
    val ys =
        info.screens.flatMap { listOf(it.y, it.y + it.height / 2, it.y + it.height) } +
            info.windows.filter { it.id != window.id }.flatMap { listOf(it.y, it.y + it.height) }
    fun snap(value: Int, size: Int, edges: List<Int>): Int {
        val change =
            edges.flatMap { listOf(it - value, it - value - size) }.minByOrNull { abs(it) } ?: 0
        return if (abs(change) <= tolerance) value + change else value
    }
    return WindowMove(window.id, snap(x, window.width, xs), snap(y, window.height, ys))
}

/** Reserve the X11 panel on the edge it occupies, in desktop pixels. */
internal fun windowWorkArea(screen: DesktopOutput, panels: List<DesktopWindow>): IntArray {
    val right = screen.x + screen.width
    val bottom = screen.y + screen.height
    var leftInset = screen.x
    var topInset = screen.y
    var rightInset = right
    var bottomInset = bottom
    for (panel in panels.filter { it.panel }) {
        val x = maxOf(screen.x, panel.x)
        val y = maxOf(screen.y, panel.y)
        val r = minOf(right, panel.x + panel.width)
        val d = minOf(bottom, panel.y + panel.height)
        if (r <= x || d <= y) continue
        if (panel.width >= panel.height) {
            val top = y - screen.y
            val below = bottom - d
            if (minOf(top, below) > panel.height) continue
            if (top <= below) topInset = maxOf(topInset, d) else bottomInset = minOf(bottomInset, y)
        } else {
            val left = x - screen.x
            val after = right - r
            if (minOf(left, after) > panel.width) continue
            if (left <= after) leftInset = maxOf(leftInset, r)
            else rightInset = minOf(rightInset, x)
        }
    }
    return if (leftInset < rightInset && topInset < bottomInset)
        intArrayOf(leftInset, topInset, rightInset - leftInset, bottomInset - topInset)
    else intArrayOf(screen.x, screen.y, screen.width, screen.height)
}

/** Edge regions select the same half/quarter cells exposed by the visual grid menu. */
internal fun snapWindowDrop(
    window: DesktopWindow,
    x: Int,
    y: Int,
    u: Float,
    v: Float,
    info: WorkspaceInfo,
    grid: Pair<Int, Int> = 0 to 0,
): WindowMove {
    val bounds = info.bounds() ?: return WindowMove(window.id, x, y)
    val px = bounds[0] + u * bounds[2]
    val py = bounds[1] + v * bounds[3]
    val screen =
        info.screens.firstOrNull {
            px >= it.x && px < it.x + it.width && py >= it.y && py < it.y + it.height
        } ?: return snapWindowMove(window, x, y, info)
    val (gridColumns, gridRows) = grid
    if (gridColumns in 1..3 && gridRows in 1..3) {
        val work = windowWorkArea(screen, info.systemWindows)
        val col = (((px - work[0]) / work[2]) * gridColumns).toInt().coerceIn(0, gridColumns - 1)
        val row = (((py - work[1]) / work[3]) * gridRows).toInt().coerceIn(0, gridRows - 1)
        return windowGridCell(
            window.id,
            work[0],
            work[1],
            work[2],
            work[3],
            gridColumns,
            gridRows,
            col,
            row,
        )
    }
    val sx = (px - screen.x) / screen.width
    val sy = (py - screen.y) / screen.height
    val edge = WindowInteractionPolicy.GridEdgeFraction
    val corner = (sx < .25f || sx > .75f) && (sy < .25f || sy > .75f)
    val col = if (sx < edge || corner && sx < .5f) 0 else if (sx > 1 - edge || corner) 1 else -1
    val row = if (sy < edge || corner && sy < .5f) 0 else if (sy > 1 - edge || corner) 1 else -1
    if (col < 0 && row < 0) return snapWindowMove(window, x, y, info)
    val columns = if (col < 0) 1 else 2
    val rows = if (row < 0) 1 else 2
    val work = windowWorkArea(screen, info.systemWindows)
    return windowGridCell(
        window.id,
        work[0],
        work[1],
        work[2],
        work[3],
        columns,
        rows,
        maxOf(0, col),
        maxOf(0, row),
    )
}

/**
 * The place of a window that fills the cells from [col], [row] to [endCol], [endRow] of a grid over
 * an area. Neighboring cells meet without a gap.
 */
internal fun windowGridCell(
    id: Long,
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    columns: Int,
    rows: Int,
    col: Int,
    row: Int,
    endCol: Int = col,
    endRow: Int = row,
): WindowMove {
    val left = x + width * col / columns
    val top = y + height * row / rows
    return WindowMove(
        id,
        left,
        top,
        x + width * (endCol + 1) / columns - left,
        y + height * (endRow + 1) / rows - top,
    )
}
