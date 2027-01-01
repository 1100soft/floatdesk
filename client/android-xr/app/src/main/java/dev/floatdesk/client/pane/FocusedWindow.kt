package dev.floatdesk.client.pane

import dev.floatdesk.client.net.WorkspaceInfo

/**
 * Tells when the focus of the host has moved to another window, so that the magnifiers without a
 * pin show it. Between two moves it says nothing, so a window chosen by gaze or aim stays.
 */
internal class FocusedWindow {
    /** The focused window that was handled last, and whether a magnifier was pinned to it. */
    private var handled: Pair<Long, Boolean>? = null

    /**
     * The window to magnify now, or null to change nothing. It is the owner of the focused one.
     *
     * A window in [pinned] already has a magnifier and is not shown in a second one, until its pin
     * is removed. Panels and the desktop are not magnified. During a [hold] the move waits.
     */
    fun update(info: WorkspaceInfo?, pinned: Collection<Long>, hold: Boolean): Long? {
        val focused = info?.activeWindow ?: return null
        if (hold || info.windows.none { it.id == focused }) return null
        val owner = info.magnificationOwner(focused)
        val now = owner to pinned.any { info.magnificationOwner(it) == owner }
        if (now == handled) return null
        handled = now
        return owner.takeUnless { now.second }
    }

    /** Choose the focused window again: the magnified one is gone, or following is switched off. */
    fun forget() {
        handled = null
    }
}
