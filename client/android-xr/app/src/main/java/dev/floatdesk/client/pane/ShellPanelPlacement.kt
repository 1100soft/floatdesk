package dev.floatdesk.client.pane

import dev.floatdesk.client.net.DesktopOutput
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.workspace.Pose

/**
 * The shell windows that get a pane, in slot order: panels first and each popup after the one it
 * opened from, because a popup attaches to a pane that is already placed.
 */
internal fun shellPaneRows(windows: List<DesktopWindow>): List<DesktopWindow> {
    val rows = windows.filter { it.drawable }
    val popups = rows.filter { !it.panel }.associateBy { it.id }
    // The limit ends a loop of windows that name each other.
    fun depth(row: DesktopWindow) =
        generateSequence(row) { popups[it.transientFor] }.take(popups.size + 1).count()
    return rows.sortedWith(
        compareBy<DesktopWindow> { !it.panel }
            .thenBy { if (it.panel) 0 else depth(it) }
            .thenBy { it.id }
    )
}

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
 * The same for a submenu that the popup sheet will show as soon as its capture contains it. Only if
 * that never happens, as with an older host, it gets a pane of its own.
 */
private const val SubmenuSettleMs = 1_500L

/**
 * The popup whose chain is shown on the popup sheet: [previous] as long as it is there, or else the
 * first that did not open from another popup. A second chain at the same time gets separate panes.
 */
internal fun popupSheetRoot(previous: Long?, rows: List<DesktopWindow>): Long? {
    val popups = rows.filter { !it.panel }
    val ids = popups.map { it.id }.toSet()
    val roots = popups.filter { it.transientFor !in ids }.map { it.id }
    return previous?.takeIf { it in roots } ?: roots.firstOrNull()
}

/** The popups that opened from [root], directly or through others. */
internal fun popupDescendants(root: Long?, rows: List<DesktopWindow>): Set<Long> {
    val found = linkedSetOf<Long>()
    if (root == null) return found
    do {
        val more = rows.filter {
            !it.panel &&
                it.id != root &&
                it.id !in found &&
                (it.transientFor == root || it.transientFor in found)
        }
        found += more.map { it.id }
    } while (more.isNotEmpty())
    return found
}

/**
 * Holds back popups that have only just appeared.
 *
 * Plasma shows some popups for a moment while it replaces one by another, such as the tooltip of
 * the clock by the calendar. Each pane creates or changes native surfaces, so one that nobody can
 * read would only add risk. Panels are never held back.
 */
internal class ShellPopupSettling {
    private val since = mutableMapOf<Long, Long>()
    private var submenus = emptySet<Long>()

    private fun settleMs(id: Long) = if (id in submenus) SubmenuSettleMs else PopupSettleMs

    /**
     * The [rows] that get a pane at [now], in uptime milliseconds. Those in [submenus] wait longer.
     */
    fun settled(
        rows: List<DesktopWindow>,
        now: Long,
        submenus: Set<Long> = emptySet(),
    ): List<DesktopWindow> {
        this.submenus = submenus
        since.keys.retainAll(rows.filter { !it.panel }.map { it.id }.toSet())
        return rows.filter { row ->
            row.panel || now - since.getOrPut(row.id) { now } >= settleMs(row.id)
        }
    }

    /** Milliseconds until the next popup has settled, or null when none is held back. */
    fun remaining(now: Long): Long? =
        since.map { (id, at) -> settleMs(id) - (now - at) }.filter { it > 0 }.minOrNull()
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

/**
 * The pane that a shell popup belongs to, and the desktop pixel on it that the popup opened from.
 *
 * [shown] are the panes placed so far, each with the part of the desktop that it shows. The window
 * that the host names comes first, so a submenu stays with its menu. For a popup without a name it
 * is the panel under the cursor, or else the nearest panel.
 */
internal fun shellPopupAnchor(
    source: DesktopWindow,
    shown: List<Pair<MagnifiedWindow, DesktopWindow>>,
    cursorPoint: Pair<Float, Float>?,
): Pair<Long, Pair<Float, Float>>? {
    fun DesktopWindow.holdsCursor() =
        cursorPoint != null &&
            cursorPoint.first >= x &&
            cursorPoint.first < x + width &&
            cursorPoint.second >= y &&
            cursorPoint.second < y + height
    val panels = shown.filter { (_, window) -> window.panel }
    val (pane, owner) =
        shown.firstOrNull { (pane, _) -> pane.id == source.transientFor }
            ?: panels.firstOrNull { (_, bar) -> bar.holdsCursor() }
            ?: panels.minByOrNull { (_, bar) ->
                val dx = maxOf(bar.x - source.x - source.width, source.x - bar.x - bar.width, 0)
                val dy = maxOf(bar.y - source.y - source.height, source.y - bar.y - bar.height, 0)
                dx.toLong() * dx + dy.toLong() * dy
            }
            ?: return null
    val anchor =
        cursorPoint.takeIf { owner.holdsCursor() }
            ?: ((source.x + source.width * .5f).coerceIn(
                owner.x.toFloat(),
                (owner.x + owner.width).toFloat(),
            ) to
                (source.y + source.height * .5f).coerceIn(
                    owner.y.toFloat(),
                    (owner.y + owner.height).toFloat(),
                ))
    return pane.id to anchor
}

/**
 * Place a shell popup on [owner], which shows [ownerSource]. A popup of a panel is made smaller if
 * it exceeds the view. A submenu always has the scale of its menu, so that their entries line up.
 */
internal fun shellPopupPane(
    owner: MagnifiedWindow,
    ownerSource: DesktopWindow,
    popup: DesktopWindow,
    openedFrom: Pair<Float, Float>,
    viewer: Pose,
    viewHalfAngles: FloatArray,
): MagnifiedWindow =
    stickyMagnifier(
        owner,
        ownerSource,
        popup,
        viewer,
        viewHalfAngles = viewHalfAngles.takeIf { ownerSource.panel },
        openedFrom = openedFrom,
    )
