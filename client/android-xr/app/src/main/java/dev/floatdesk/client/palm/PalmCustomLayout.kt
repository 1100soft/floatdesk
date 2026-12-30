package dev.floatdesk.client.palm

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** Spacing of the grid that a custom palm menu snaps to, in metres. */
internal const val PalmGridM = PalmMenuLayout.cellM / 2

/** A place on that grid, counted from the top left. [x] and [y] are metres from the same corner. */
internal data class PalmGridPoint(val column: Int, val row: Int) {
    val x
        get() = column * PalmGridM

    val y
        get() = row * PalmGridM
}

/** A heading placed freely on the menu. */
internal data class PalmMenuLabel(val point: PalmGridPoint, val text: String)

/**
 * The wearer's own arrangement of a palm page. Buttons without an entry in [positions] keep their
 * default place. Positions are button centres.
 */
internal data class PalmCustomLayout(
    val positions: Map<PalmAction, PalmGridPoint>,
    val labels: List<PalmMenuLabel>,
) {
    fun buttons(page: PalmPage) =
        PalmMenuLayout.buttons(page).map { button ->
            val point = positions[button.action]
            if (point == null) button
            else
                button.copy(
                    x = point.x / PalmMenuLayout.widthM - button.w / 2,
                    y = point.y / PalmMenuLayout.heightM(page) - button.h / 2,
                )
        }

    /** Move a button. An occupied place leaves the layout unchanged. */
    fun move(page: PalmPage, action: PalmAction, point: PalmGridPoint): PalmCustomLayout {
        val occupied =
            buttons(page).any { other ->
                other.action != action &&
                    abs((other.x + other.w / 2) * PalmMenuLayout.widthM - point.x) <
                        PalmMenuLayout.buttonM - .00001f &&
                    abs((other.y + other.h / 2) * PalmMenuLayout.heightM(page) - point.y) <
                        PalmMenuLayout.buttonM - .00001f
            }
        return if (occupied) this else copy(positions = positions + (action to point))
    }

    /** Set the label at [point], or remove it if [text] is blank. */
    fun label(point: PalmGridPoint, text: String): PalmCustomLayout {
        val remaining = labels.filterNot { it.point == point }
        return copy(
            labels =
                if (text.isBlank()) remaining
                else remaining + PalmMenuLabel(point, text.trim().take(32))
        )
    }

    /** What can be dragged at [u], [v], as fractions of the panel. Buttons win over labels. */
    fun itemAt(page: PalmPage, u: Float, v: Float): PalmDragItem? {
        buttons(page)
            .firstOrNull { u in it.x..it.x + it.w && v in it.y..it.y + it.h }
            ?.let {
                return PalmDragItem.Button(it.action)
            }
        return labels
            .asReversed()
            .firstOrNull {
                val dx = (u * PalmMenuLayout.widthM - it.point.x) / PalmGridM
                val dy = (v * PalmMenuLayout.heightM(page) - it.point.y) / PalmGridM
                dx >= -.35f && dx <= maxOf(1f, it.text.length * .40f) && dy >= 0f && dy < 1f
            }
            ?.let { PalmDragItem.Label(it.point) }
    }

    /**
     * This layout after [item] was dropped [dx], [dy] metres from its place. [button] is the button
     * of a dragged [PalmDragItem.Button] as it was before the drag. Null if a label cannot go
     * there.
     */
    fun dropped(
        page: PalmPage,
        item: PalmDragItem,
        button: PalmButton?,
        dx: Float,
        dy: Float,
    ): PalmCustomLayout? {
        val heightM = PalmMenuLayout.heightM(page)
        when (item) {
            is PalmDragItem.Button -> {
                button ?: return null
                val x = (button.x + button.w / 2) * PalmMenuLayout.widthM + dx
                val y = (button.y + button.h / 2) * heightM + dy
                return move(page, item.action, nearestPoint(page, x, y, 1))
            }
            is PalmDragItem.Label -> {
                val target = nearestPoint(page, item.point.x + dx, item.point.y + dy, 0)
                val text = labels.firstOrNull { it.point == item.point }?.text ?: return null
                if (labels.any { it.point == target }) return null
                return label(item.point, "").label(target, text)
            }
        }
    }

    /** The first point, row by row, that no label or button covers. */
    fun freePoint(page: PalmPage): PalmGridPoint? {
        val heightM = PalmMenuLayout.heightM(page)
        val buttons = buttons(page)
        for (row in 1 until rows(page)) for (column in 1 until columns) {
            val point = PalmGridPoint(column, row)
            val u = point.x / PalmMenuLayout.widthM
            val v = point.y / heightM
            if (
                labels.none { it.point == point } &&
                    buttons.none { u in it.x..it.x + it.w && v in it.y..it.y + it.h }
            )
                return point
        }
        return null
    }

    companion object {
        /** Whole grid cells across a page. */
        val columns = floor(PalmMenuLayout.widthM / PalmGridM).toInt()

        /** Whole grid cells down a page. */
        fun rows(page: PalmPage) = floor(PalmMenuLayout.heightM(page) / PalmGridM).toInt()

        private fun nearestPoint(page: PalmPage, x: Float, y: Float, first: Int) =
            PalmGridPoint(
                (x / PalmGridM).roundToInt().coerceIn(first, columns - 1),
                (y / PalmGridM).roundToInt().coerceIn(first, rows(page) - 1),
            )

        /** The built-in arrangement, with its headings as labels. */
        fun defaults(page: PalmPage) =
            PalmCustomLayout(
                emptyMap(),
                PalmMenuLayout.clusters(page).mapNotNull {
                    it.label.takeIf(String::isNotEmpty)?.let { text ->
                        PalmMenuLabel(
                            PalmGridPoint(
                                (it.x * PalmMenuLayout.circleM / PalmGridM).roundToInt(),
                                (it.y * PalmMenuLayout.circleM / PalmGridM).roundToInt(),
                            ),
                            text,
                        )
                    }
                },
            )
    }
}

/** What the menu editor can drag. */
internal sealed interface PalmDragItem {
    data class Button(val action: PalmAction) : PalmDragItem

    data class Label(val point: PalmGridPoint) : PalmDragItem
}
