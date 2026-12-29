package dev.floatdesk.client.toolbar

import dev.floatdesk.client.input.windowGridCell
import dev.floatdesk.client.input.windowWorkArea
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import kotlin.math.abs

/**
 * A block of cells in a grid of [columns] by [rows]. Indices start at 0, and the end cell is
 * included.
 */
internal data class SnapCell(
    val columns: Int,
    val rows: Int,
    val col: Int,
    val row: Int,
    val endCol: Int = col,
    val endRow: Int = row,
)

/**
 * The menu grid cell this window currently fills on its screen, or null when it is freely placed.
 */
internal fun currentSnapCell(
    window: DesktopWindow,
    info: WorkspaceInfo,
    grids: List<Pair<Int, Int>> = WindowMenuLayout.grids,
    toleranceFraction: Float = .03f,
): SnapCell? {
    val cx = window.x + window.width / 2
    val cy = window.y + window.height / 2
    val screen =
        info.screens.firstOrNull {
            cx >= it.x && cx < it.x + it.width && cy >= it.y && cy < it.y + it.height
        } ?: return null
    val work = windowWorkArea(screen, info.systemWindows)
    val tolerance = minOf(work[2], work[3]) * toleranceFraction
    var best: SnapCell? = null
    var bestError = Float.POSITIVE_INFINITY
    for ((columns, rows) in grids) for (row in 0 until rows) for (col in
        0 until columns) for (endRow in row until rows) for (endCol in col until columns) {
        val cell =
            windowGridCell(
                window.id,
                work[0],
                work[1],
                work[2],
                work[3],
                columns,
                rows,
                col,
                row,
                endCol,
                endRow,
            )
        val error =
            maxOf(
                    abs(cell.x - window.x),
                    abs(cell.y - window.y),
                    abs(cell.width!! - window.width),
                    abs(cell.height!! - window.height),
                )
                .toFloat()
        if (error < bestError) {
            bestError = error
            best = SnapCell(columns, rows, col, row, endCol, endRow)
        }
    }
    return best.takeIf { bestError <= tolerance }
}

/** Closes the snap grid when nothing has pointed at it for [graceMs] milliseconds. */
internal class SnapGridPresence(private val graceMs: Long = 700L) {
    private var lastPresent: Long? = null

    fun update(now: Long, present: Boolean) {
        if (present || lastPresent == null) lastPresent = now
    }

    fun expired(now: Long) = lastPresent?.let { now - it >= graceMs } ?: false

    fun clear() {
        lastPresent = null
    }
}
