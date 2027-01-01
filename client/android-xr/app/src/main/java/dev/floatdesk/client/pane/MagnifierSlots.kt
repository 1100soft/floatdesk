// The places for magnifiers. Each keeps its surfaces when its magnifier is removed.
package dev.floatdesk.client.pane

/**
 * One place for a magnifier, with a surface for its window and one for its menus. Main thread only.
 *
 * The surfaces are created for the first magnifier in this place, and stay when it is removed.
 * Creating them for empty places at the start made the renderer reject nearly every start
 * (`docs/xr-crash-routes.md`).
 */
internal class MagnifierSlot(index: Int) {
    private val emptyKey = PaneKeys.slot(index)

    /** The record of the magnifier in this place, or null. */
    var record: String? = null
        private set

    /** The pane's key, or a name for logs while the place is empty. */
    val key
        get() = record ?: emptyKey

    val sheet = PopupSheetState(emptyKey)

    fun use(next: String?) {
        if (next == record) return
        record = next
        sheet.moveTo(key)
    }

    /** The composition that owned the surfaces is gone, and they with it. */
    fun release() {
        sheet.prepare = false
    }
}

/** All places. There are [ready] of them, or more if a saved layout has more magnifiers. */
internal class MagnifierSlots(private val ready: Int) {
    var all: List<MagnifierSlot> = List(ready, ::MagnifierSlot)
        private set

    /**
     * Give each magnifier in [records] a place. One that has a place keeps it, so that adding or
     * removing a magnifier never touches the surfaces of the others.
     */
    fun assign(records: List<String>): List<MagnifierSlot> {
        val places = retainedChildSlots(all.map { it.record }, records)
        all = all + List(places.size - all.size) { MagnifierSlot(all.size + it) }
        all.forEachIndexed { index, slot -> slot.use(places[index]) }
        return all
    }
}
