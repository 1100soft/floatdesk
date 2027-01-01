// The places for magnifiers. Each has its surfaces, whether or not a magnifier uses it.
package dev.floatdesk.client.pane

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * One place for a magnifier, with a surface for its window and one for its menus. Main thread only.
 *
 * The renderer has rejected new touch layers only while the workspace was in use
 * (`docs/xr-crash-routes.md`). So the surfaces are created soon after the start, and stay when the
 * magnifier is removed.
 */
internal class MagnifierSlot(index: Int) {
    private val emptyKey = PaneKeys.slot(index)

    /** The record of the magnifier in this place, or null. */
    var record: String? = null
        private set

    /** The pane's key, or a name for logs while the place is empty. */
    val key
        get() = record ?: emptyKey

    /** Set once the surface may be created without a magnifier. */
    var prepare by mutableStateOf(false)

    /** Whether that has been done. The surface for menus then follows. */
    var prepared = false

    val sheet = PopupSheetState(emptyKey)

    fun use(next: String?) {
        if (next == record) return
        record = next
        sheet.moveTo(key)
    }

    /** The composition that owned the surfaces is gone, and they with it. */
    fun release() {
        prepare = false
        prepared = false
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
