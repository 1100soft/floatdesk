package dev.floatdesk.client.palm

import dev.floatdesk.client.geometry.add

/**
 * The buttons of the palm menu. Saved layouts store the names, and load and save slots are read
 * from the order, so neither may change.
 */
internal enum class PalmAction {
    FOLLOW,
    RESET,
    SEARCH,
    SETTINGS,
    WARP,
    HAND_MOUSE,
    REFERENCE,
    PANELS,
    RESET_SUPPORT,
    TAP_TO_FOCUS,
    DRAG_TO_MOVE,
    HANDS_OFF,
    DIAGNOSTICS,
    GAZE_FOCUS,
    MAGNIFIER,
    MOUSE_SPACES,
    LAYOUT,
    ALIGN_AXES,
    SNAP_OBJECTS,
    FACE_USER,
    AUTO_ADJUST,
    RESET_ORIGIN,
    UNDO,
    REDO,
    LOAD_1,
    LOAD_2,
    LOAD_3,
    SAVE_1,
    SAVE_2,
    SAVE_3,
    DONE,
    EDIT,
    AIM_MAGNIFY,
    MAGNIFY_FOCUSED,
}

/** The two pages of the palm menu. LAYOUT is shown in layout mode. */
internal enum class PalmPage {
    MAIN,
    LAYOUT;

    val isLayout
        get() = this == LAYOUT
}

/** A button rectangle from its top left, in fractions of the panel. */
internal data class PalmButton(
    val action: PalmAction,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
)

/** Same cell metrics as [WindowMenuLayout]; button rectangles are normalized to the panel. */
internal object PalmMenuLayout {
    const val cellM = .041f
    const val buttonM = .037f
    const val circleM = .36f
    const val modesHeight = .057f
    const val widthM = circleM
    const val tooltipHeightM = .038f

    internal data class Item(val action: PalmAction, val x: Float, val y: Float)

    internal data class Cluster(
        val label: String,
        val x: Float,
        val y: Float,
        val items: List<Item>,
    )

    /** One step of the menu grid, half a cell, as a fraction of the circle. */
    private const val grid = cellM / (2 * circleM)

    private fun item(action: PalmAction, column: Int, row: Int) =
        Item(action, column * grid, row * grid)

    private fun cluster(label: String, column: Int, row: Int, vararg items: Item) =
        Cluster(label, column * grid, row * grid, items.toList())

    private val main =
        listOf(
            cluster(
                "Support objects",
                1,
                3,
                item(PalmAction.MAGNIFIER, 2, 5),
                item(PalmAction.REFERENCE, 4, 5),
                item(PalmAction.DIAGNOSTICS, 6, 5),
                item(PalmAction.PANELS, 4, 7),
                item(PalmAction.RESET_SUPPORT, 6, 7),
            ),
            cluster(
                "Mode switches",
                11,
                3,
                item(PalmAction.MAGNIFY_FOCUSED, 11, 5),
                item(PalmAction.GAZE_FOCUS, 13, 5),
                item(PalmAction.MOUSE_SPACES, 15, 5),
                item(PalmAction.FOLLOW, 13, 7),
                item(PalmAction.WARP, 15, 7),
                item(PalmAction.AIM_MAGNIFY, 15, 9),
            ),
            cluster(
                "",
                8,
                8,
                item(PalmAction.RESET, 9, 8),
                item(PalmAction.SETTINGS, 8, 10),
                item(PalmAction.LAYOUT, 10, 10),
                item(PalmAction.SEARCH, 13, 10),
            ),
            cluster(
                "Aim interaction",
                6,
                12,
                item(PalmAction.HANDS_OFF, 9, 14),
                item(PalmAction.HAND_MOUSE, 7, 16),
                item(PalmAction.TAP_TO_FOCUS, 9, 16),
                item(PalmAction.DRAG_TO_MOVE, 11, 16),
            ),
        )
    private val layout =
        listOf(
            cluster(
                "Adjustment",
                2,
                6,
                item(PalmAction.ALIGN_AXES, 2, 5),
                item(PalmAction.FACE_USER, 4, 5),
                item(PalmAction.SNAP_OBJECTS, 6, 5),
                item(PalmAction.AUTO_ADJUST, 4, 8),
                item(PalmAction.RESET_SUPPORT, 6, 8),
            ),
            cluster(
                "",
                8,
                8,
                item(PalmAction.DONE, 9, 8),
                item(PalmAction.RESET, 8, 10),
                item(PalmAction.RESET_ORIGIN, 10, 10),
                item(PalmAction.UNDO, 12, 8),
                item(PalmAction.REDO, 14, 8),
            ),
            cluster(
                "Saved layouts",
                6,
                12,
                item(PalmAction.LOAD_1, 7, 14),
                item(PalmAction.LOAD_2, 9, 14),
                item(PalmAction.LOAD_3, 11, 14),
                item(PalmAction.SAVE_1, 7, 16),
                item(PalmAction.SAVE_2, 9, 16),
                item(PalmAction.SAVE_3, 11, 16),
            ),
        )

    fun clusters(page: PalmPage) = if (page.isLayout) layout else main

    val layoutActions = layout.flatMap { group -> group.items.map { it.action } }
    /** Actions that are on both pages. */
    val sharedActions =
        main.flatMap { group -> group.items.map { it.action } }.filter { it in layoutActions }

    fun heightM(page: PalmPage) = circleM + (if (page.isLayout) 0f else modesHeight)

    /** The part of the panel height above the row of mode buttons. */
    fun circleFraction(page: PalmPage) = circleM / heightM(page)

    fun buttons(page: PalmPage): List<PalmButton> = buildList {
        val height = heightM(page)
        fun button(action: PalmAction, x: Float, y: Float) {
            add(
                PalmButton(
                    action,
                    (x - buttonM * .5f) / widthM,
                    (y - buttonM * .5f) / height,
                    buttonM / widthM,
                    buttonM / height,
                )
            )
        }
        for (group in clusters(page)) for (item in group.items) button(
            item.action,
            item.x * circleM,
            item.y * circleM,
        )
        button(
            PalmAction.EDIT,
            15 * cellM / 2,
            if (page.isLayout) 16 * cellM / 2 else circleM + modesHeight / 2,
        )
    }
}
