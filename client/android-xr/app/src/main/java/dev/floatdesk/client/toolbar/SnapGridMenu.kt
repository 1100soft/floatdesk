package dev.floatdesk.client.toolbar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp

/** Every destination cell is selectable directly; the current placement is shown filled. */
@Composable
internal fun SnapGridMenu(
    window: Long?,
    current: SnapCell?,
    cell: Dp,
    gap: Dp,
    onHover: (Boolean) -> Unit,
    onDrag: (Boolean) -> Unit,
    wholeGrid: Boolean = false,
    onSnap: (SnapCell) -> Unit,
) {
    Column(
        Modifier.background(ToolbarSurface).trackMenuHover { onHover(it != null) }.padding(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        for (row in WindowMenuLayout.grids.chunked(WindowMenuLayout.columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                for ((columns, rows) in row) {
                    val selected = current?.takeIf { it.columns == columns && it.rows == rows }
                    GridChoice(
                        columns,
                        rows,
                        cell,
                        window != null,
                        selected,
                        onDrag,
                        wholeGrid,
                        onSnap,
                    )
                }
            }
        }
    }
}

/**
 * One grid. A click selects a cell and a drag selects a block. With [wholeGrid] only the grid
 * itself is chosen, so it is highlighted as a whole.
 */
@Composable
private fun GridChoice(
    columns: Int,
    rows: Int,
    cell: Dp,
    enabled: Boolean,
    selected: SnapCell?,
    onDragging: (Boolean) -> Unit,
    wholeGrid: Boolean,
    onChoose: (SnapCell) -> Unit,
) {
    var hovered by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var selection by remember { mutableStateOf<SnapCell?>(null) }
    val choose by rememberUpdatedState(onChoose)
    val dragging by rememberUpdatedState(onDragging)
    fun target(x: Float, y: Float): Pair<Int, Int> {
        fun axis(value: Float, count: Int) =
            ((value - .12f) / .76f * count).toInt().coerceIn(0, count - 1)
        return axis(x, columns) to axis(y, rows)
    }
    Canvas(
        Modifier.size(cell)
            .trackMenuHover { point ->
                hovered = point?.takeIf { enabled }?.let { target(it.x, it.y) }
            }
            .background(Color(0xFF243544))
            .border(cell * .015f, Color(0xFF708EA4))
            .semantics { contentDescription = "$columns by $rows snap grid" }
            .pointerInput(columns, rows, enabled) {
                if (enabled)
                    awaitEachGesture {
                        fun at(point: Offset) = target(point.x / size.width, point.y / size.height)
                        val down = awaitFirstDown()
                        val (col, row) = at(down.position)
                        down.consume()
                        try {
                            dragging(true)
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val (endCol, endRow) = at(change.position)
                                val range =
                                    SnapCell(
                                        columns,
                                        rows,
                                        minOf(col, endCol),
                                        minOf(row, endRow),
                                        maxOf(col, endCol),
                                        maxOf(row, endRow),
                                    )
                                selection = range
                                change.consume()
                                if (!change.pressed) {
                                    choose(range)
                                    break
                                }
                            }
                        } finally {
                            selection = null
                            dragging(false)
                        }
                    }
            }
    ) {
        val pad = size.minDimension * .12f
        val width = size.width - 2 * pad
        val height = size.height - 2 * pad
        val ink = Color(0xFFB6D6E8)
        fun highlight(range: SnapCell, color: Color) {
            drawRect(
                color,
                Offset(pad + width * range.col / columns, pad + height * range.row / rows),
                Size(
                    width * (range.endCol - range.col + 1) / columns,
                    height * (range.endRow - range.row + 1) / rows,
                ),
            )
        }
        if (wholeGrid && selected != null)
            drawRect(SelectedCell.copy(alpha = .55f), Offset(pad, pad), Size(width, height))
        else selected?.let { highlight(it, SelectedCell.copy(alpha = .55f)) }
        val preview = selection ?: hovered?.let { (col, row) -> SnapCell(columns, rows, col, row) }
        if (wholeGrid && preview != null)
            drawRect(Color(0xFF3988AA), Offset(pad, pad), Size(width, height))
        else preview?.let { highlight(it, Color(0xFF3988AA)) }
        drawRect(
            ink,
            Offset(pad, pad),
            Size(width, height),
            style = Stroke(size.minDimension * .025f),
        )
        for (col in 1 until columns) drawLine(
            ink,
            Offset(pad + width * col / columns, pad),
            Offset(pad + width * col / columns, pad + height),
            size.minDimension * .02f,
        )
        for (row in 1 until rows) drawLine(
            ink,
            Offset(pad, pad + height * row / rows),
            Offset(pad + width, pad + height * row / rows),
            size.minDimension * .02f,
        )
    }
}
