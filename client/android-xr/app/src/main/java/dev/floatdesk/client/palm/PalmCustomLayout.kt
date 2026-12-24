package dev.floatdesk.client.palm

import kotlin.math.abs
import kotlin.math.roundToInt

internal const val PalmGridM = PalmMenuLayout.cellM / 2

internal data class PalmGridPoint(val column: Int, val row: Int) {
    val x
        get() = column * PalmGridM

    val y
        get() = row * PalmGridM
}

internal data class PalmMenuLabel(val point: PalmGridPoint, val text: String)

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

    fun label(point: PalmGridPoint, text: String): PalmCustomLayout {
        val remaining = labels.filterNot { it.point == point }
        return copy(
            labels =
                if (text.isBlank()) remaining
                else remaining + PalmMenuLabel(point, text.trim().take(32))
        )
    }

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

    companion object {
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

internal sealed interface PalmDragItem {
    data class Button(val action: PalmAction) : PalmDragItem

    data class Label(val point: PalmGridPoint) : PalmDragItem
}
