package dev.floatdesk.client.toolbar

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.input.FocusTarget
import dev.floatdesk.client.input.WindowMove
import dev.floatdesk.client.input.windowGridCell
import dev.floatdesk.client.input.windowWorkArea
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo

/** The part of the desktop to focus on for [source], as fractions of the desktop. */
internal fun toolbarFocusTarget(source: DesktopWindow?, info: WorkspaceInfo?): FocusTarget? {
    source ?: return null
    val bounds = info?.bounds() ?: return null
    val rect =
        FocusRect(
            (source.x - bounds[0]).toFloat() / bounds[2],
            (source.y - bounds[1]).toFloat() / bounds[3],
            (source.x + source.width - bounds[0]).toFloat() / bounds[2],
            (source.y + source.height - bounds[1]).toFloat() / bounds[3],
        )
    return FocusTarget(rect, "", source.id)
}

/**
 * The move that puts [window] into the cells of [range] on the work area of its screen, or of the
 * primary one if it is on none.
 */
internal fun toolbarSnapMove(
    window: Long?,
    source: DesktopWindow?,
    info: WorkspaceInfo?,
    range: SnapCell,
): WindowMove? {
    window ?: return null
    info ?: return null
    val screen =
        info.screens.firstOrNull { r ->
            source != null &&
                source.x + source.width / 2 in r.x until r.x + r.width &&
                source.y + source.height / 2 in r.y until r.y + r.height
        } ?: info.screens.firstOrNull { it.primary } ?: return null
    val work = windowWorkArea(screen, info.systemWindows)
    return windowGridCell(
        window,
        work[0],
        work[1],
        work[2],
        work[3],
        range.columns,
        range.rows,
        range.col,
        range.row,
        range.endCol,
        range.endRow,
    )
}
