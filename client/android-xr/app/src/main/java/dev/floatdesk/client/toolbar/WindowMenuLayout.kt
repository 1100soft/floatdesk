package dev.floatdesk.client.toolbar

/** Sizes of the window toolbar and its snap grid. The constants are metres at arm's length. */
internal object WindowMenuLayout {
    val grids = listOf(1 to 1, 2 to 1, 1 to 2, 2 to 2, 3 to 1, 1 to 3, 3 to 2, 2 to 3, 3 to 3)
    const val columns = 3
    const val cellM = .055f
    const val gapM = .006f
    val gridRows
        get() = (grids.size + columns - 1) / columns

    fun toolbarButtons(magnifier: Boolean) = if (magnifier) 7 else 4

    /** Sizes in units of one button cell, for a gap of [gap] cells. */
    fun toolbarWidth(magnifier: Boolean, gap: Float): Float {
        val buttons = toolbarButtons(magnifier)
        val separator = if (magnifier) 2 * gap else 0f
        return buttons + (buttons + 1) * gap + separator
    }

    /** The centre of a button from the middle of the toolbar, in cells. */
    fun buttonCenter(index: Int, magnifier: Boolean, gap: Float): Float {
        val separator = if (magnifier && index >= 3) 2 * gap else 0f
        return gap + .5f + index * (1 + gap) + separator - toolbarWidth(magnifier, gap) * .5f
    }

    fun toolbarHeight(gap: Float) = 1 + 2 * gap

    fun gridWidth(gap: Float) = columns + (columns + 1) * gap

    fun gridHeight(gap: Float) = gridRows + (gridRows + 1) * gap
}
