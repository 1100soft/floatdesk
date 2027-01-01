// What one popup sheet shows, shared by its composition and its native surface.
package dev.floatdesk.client.pane

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.floatdesk.client.net.PopupSheetArea
import dev.floatdesk.client.surface.SubmittedPane

/**
 * The state of the popup sheet of [ownerKey], a magnifier, or of all panels if it is null. Main
 * thread only.
 */
internal class PopupSheetState(private var ownerKey: String?) {
    /** The surface's name in logs. No pane is published under it. */
    val key
        get() = PaneKeys.sheet(ownerKey)

    /** Whether the captured window is a popup on the sheet itself. */
    val withOwner = ownerKey == null

    /**
     * Set once the surface may be created without a menu, so that the first menu finds it ready.
     */
    var prepare by mutableStateOf(false)

    /** The area of the newest composition, and the menu that it was laid out for. */
    var area: PopupSheetArea? = null
        private set

    private var first: Long? = null

    /** The menus that are visible on the sheet now, the lowest first. */
    var presented: List<SubmittedPane> = emptyList()

    /** The area that [presented] belongs to. */
    var presentedArea: PopupSheetArea? = null

    private val contacts = mutableMapOf<String, String>()

    /** Serve another magnifier from now on, which has no menu open yet. */
    fun moveTo(magnifierKey: String) {
        ownerKey = magnifierKey
        area = null
        first = null
    }

    /** The area to keep if possible while [firstPopup] comes first. */
    fun areaFor(firstPopup: Long) = area?.takeIf { first == firstPopup }

    fun layOut(sheet: PopupSheet?, firstPopup: Long?) {
        area = sheet?.area
        first = firstPopup
    }

    /** The key of the menu [id] of the capture [captureId]. */
    fun popupKey(captureId: Long, id: Long): String {
        val owner = ownerKey
        return when {
            owner != null -> PaneKeys.menu(id, owner)
            id == captureId -> PaneKeys.shell(id)
            else -> PaneKeys.menu(id, PaneKeys.system(captureId))
        }
    }

    /**
     * The key of the pane whose picture the menu [id] extends, or null for the popup that the
     * capture [captureId] belongs to. That one lies beside its panel, where the desktop may not
     * have it.
     */
    fun continuedKey(captureId: Long, id: Long): String? =
        ownerKey ?: PaneKeys.shell(captureId).takeIf { id != captureId }

    fun holds(key: String?) = key != null && presented.any { it.key == key }

    /** Pass a contact on the sheet to the menu below it, and take it from the one it has left. */
    fun contact(
        hands: MagnifierContacts,
        side: String,
        uv: Pair<Float, Float>?,
        beam: FloatArray?,
        now: Long,
    ) {
        val hit = uv?.let { point -> presentedArea?.let { popupAt(presented, it, point) } }
        val owner =
            hit?.first?.let {
                if (PaneKeys.isShell(it.key)) PaneKeys.system(it.ownerId) else it.key
            }
        val left = if (owner == null) contacts.remove(side) else contacts.put(side, owner)
        if (left != null && left != owner) hands.update(left, side, null, null)
        if (owner != null) hands.update(owner, side, hit.second, hit.first.geometry.id, now, beam)
    }

    fun releaseContacts(hands: MagnifierContacts) {
        contacts.forEach { (side, owner) -> hands.update(owner, side, null, null) }
        contacts.clear()
    }
}
