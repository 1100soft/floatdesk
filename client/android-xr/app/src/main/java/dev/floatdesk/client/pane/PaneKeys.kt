package dev.floatdesk.client.pane

/**
 * The keys that name one presented pane. Submitted geometry, pointer contacts, cursor topology,
 * native journal lines and saved placements all use them, so their text must not change. A
 * magnifier's key is the ID of its saved record and has no prefix.
 */
internal object PaneKeys {
    /** The desktop reference pane. This is also the ID of its saved placement. */
    const val Reference = "reference"

    /** The pane that previews a window while it is dragged. */
    const val DragPreview = "window-drag-preview"

    private const val Menu = "menu:"
    private const val System = "system:"
    private const val Shell = "shell:"
    private const val Detached = "detached:"

    /**
     * A companion window. [rootKey] is the pane it finally belongs to, so that two magnifiers can
     * show the same child.
     */
    fun menu(childId: Long, rootKey: String) = "$Menu$childId:$rootKey"

    fun isMenu(key: String) = key.startsWith(Menu)

    /** The window ID in a companion's key, or null for every other key. */
    fun menuChild(key: String): Long? =
        key.takeIf(::isMenu)?.removePrefix(Menu)?.substringBefore(':')?.toLongOrNull()

    /** The name of the popup sheet of a magnifier, or of the panels. No pane has this key. */
    fun sheet(ownerKey: String?) = "sheet:${ownerKey ?: "panels"}"

    /** The name of a place for a magnifier while it is empty, for logs. No pane has this key. */
    fun slot(index: Int) = "slot:$index"

    /** The hover name of a companion slot that shows no window. */
    fun emptySlot(ownerKey: String, slot: Int) = "popup:$ownerKey:$slot"

    /** A panel or shell popup as an owner of contacts, edits and companions. */
    fun system(windowId: Long) = "$System$windowId"

    fun isSystem(key: String) = key.startsWith(System)

    /** The same panel or shell popup as a presented pane. */
    fun shell(windowId: Long) = "$Shell$windowId"

    fun isShell(key: String) = key.startsWith(Shell)

    /** The presented pane under a contact of [owner]. Only panels and shell popups use two keys. */
    fun presented(owner: String, windowId: Long?): String =
        if (isSystem(owner)) "$Shell$windowId" else owner

    /** A detached companion as the owner of its own companions. */
    fun detached(menuKey: String) = "$Detached$menuKey"

    /** The key under which an owner's pane is submitted. */
    fun submitted(ownerKey: String, windowId: Long): String =
        presented(ownerKey.removePrefix(Detached), windowId)

    /** The name of a pane without a key, for logs and grab targets. */
    fun window(id: Long?) = "window:$id"
}
