package dev.floatdesk.client.pane

import dev.floatdesk.client.net.DesktopOutput
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo

/**
 * The shell windows that get a pane, in slot order: panels first, because popups attach to them.
 */
internal fun shellPaneRows(windows: List<DesktopWindow>): List<DesktopWindow> =
    windows
        .filter { it.drawable }
        .sortedWith(compareBy<DesktopWindow> { !it.panel }.thenBy { it.id })

/**
 * A place for one panel or popup, with a native surface that outlives the window in it. [row] is
 * null while it is empty. Panels and popups never share one, because a panel fills its canvas and a
 * popup is an opening in a larger one.
 */
internal data class ShellSlot(val panel: Boolean, val index: Int, val row: DesktopWindow?)

/**
 * The slots for [ids], as [retainedChildSlots] assigned them to [rows]. Used ones come first, in
 * the order of the rows.
 */
internal fun shellSlots(
    panel: Boolean,
    ids: List<Long?>,
    rows: List<DesktopWindow>,
): List<ShellSlot> =
    rows.map { ShellSlot(panel, ids.indexOf(it.id), it) } +
        ids.indices.filter { ids[it] == null }.map { ShellSlot(panel, it, null) }

/** How long a popup must have been there before it gets a pane, in ms. */
private const val PopupSettleMs = 200L

/**
 * Holds back popups that have only just appeared.
 *
 * Plasma shows some popups for a moment while it replaces one by another, such as the tooltip of
 * the clock by the calendar. Each pane creates or changes native surfaces, so one that nobody can
 * read would only add risk. Panels are never held back.
 */
internal class ShellPopupSettling {
    private val since = mutableMapOf<Long, Long>()

    /** The [rows] that get a pane at [now], in uptime milliseconds. */
    fun settled(rows: List<DesktopWindow>, now: Long): List<DesktopWindow> {
        since.keys.retainAll(rows.filter { !it.panel }.map { it.id }.toSet())
        return rows.filter { row ->
            row.panel || now - since.getOrPut(row.id) { now } >= PopupSettleMs
        }
    }

    /** Milliseconds until the next popup has settled, or null when none is held back. */
    fun remaining(now: Long): Long? =
        since.values.map { PopupSettleMs - (now - it) }.filter { it > 0 }.minOrNull()
}

/** The output that holds the centre of [source]. */
internal fun panelOutput(source: DesktopWindow, info: WorkspaceInfo?) =
    info?.screens?.firstOrNull {
        source.x + source.width / 2 in it.x until it.x + it.width &&
            source.y + source.height / 2 in it.y until it.y + it.height
    }

/**
 * The saved key of a panel: its output and the edge it is on. Window IDs change with every Plasma
 * restart, and this does not.
 */
internal fun panelPlacementKey(source: DesktopWindow, output: DesktopOutput?): String {
    val edge =
        if (source.height > source.width) {
            if (output != null && source.x < output.x + output.width / 2) "left" else "right"
        } else if (output != null && source.y < output.y + output.height / 2) "top" else "bottom"
    return "panel:${output?.name ?: "desktop"}:$edge"
}

/** Anchor a shell popup to the hovered panel, or the nearest panel to its window. */
internal fun shellPopupAnchor(
    source: DesktopWindow,
    panels: List<Pair<MagnifiedWindow, DesktopWindow>>,
    cursorPoint: Pair<Float, Float>?,
): Pair<Long, Pair<Float, Float>>? {
    val hovered = cursorPoint?.let { (x, y) ->
        panels.firstOrNull { (_, bar) ->
            x >= bar.x && x < bar.x + bar.width && y >= bar.y && y < bar.y + bar.height
        }
    }
    val owner =
        hovered
            ?: panels.minByOrNull { (_, bar) ->
                val dx = maxOf(bar.x - source.x - source.width, source.x - bar.x - bar.width, 0)
                val dy = maxOf(bar.y - source.y - source.height, source.y - bar.y - bar.height, 0)
                dx.toLong() * dx + dy.toLong() * dy
            }
    return owner?.let { (pane, bar) ->
        val anchor =
            cursorPoint.takeIf { hovered != null }
                ?: ((source.x + source.width * .5f).coerceIn(
                    bar.x.toFloat(),
                    (bar.x + bar.width).toFloat(),
                ) to
                    (source.y + source.height * .5f).coerceIn(
                        bar.y.toFloat(),
                        (bar.y + bar.height).toFloat(),
                    ))
        pane.id to anchor
    }
}
