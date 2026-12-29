package dev.floatdesk.client.toolbar

/**
 * What a toolbar belongs to: a window on the desktop or in the pane [Window.paneKey], or a
 * magnifier.
 */
internal sealed interface ToolbarTarget {
    data class Window(val id: Long, val paneKey: String? = null) : ToolbarTarget

    data class Magnifier(val key: String) : ToolbarTarget
}

/**
 * Hovering a target highlights the strip above it; the toolbar opens only once the eyes dwell on
 * that strip, and stays while they remain there or the pointer is on the toolbar. Times are in
 * milliseconds.
 */
internal class HoverToolbarState(
    private val highlightMs: Long = 120,
    private val lingerMs: Long = 900,
    private val openMs: Long = 200,
    private val closeMs: Long = 600,
) {
    var highlight: ToolbarTarget? = null
        private set

    var open: ToolbarTarget? = null
        private set

    private var candidate: ToolbarTarget? = null
    private var candidateSince = 0L
    private var hoverSeen = 0L
    private var stripSince = -1L
    private var openSeen = 0L

    fun clear() {
        highlight = null
        open = null
        candidate = null
        stripSince = -1
    }

    /** [gazeStrip] is the highlighted or open target whose strip the eyes are on. */
    fun update(
        now: Long,
        hovered: ToolbarTarget?,
        gazeStrip: ToolbarTarget?,
        toolbarHovered: Boolean,
        blocked: Boolean,
    ) {
        if (blocked && !toolbarHovered) {
            clear()
            return
        }
        open?.let {
            if (toolbarHovered || gazeStrip == it) openSeen = now
            else if (now - openSeen > closeMs) open = null
        }
        if (gazeStrip != null && gazeStrip == highlight) {
            hoverSeen = now
            candidate = null
            if (stripSince < 0) stripSince = now
            if (open != gazeStrip && now - stripSince >= openMs) {
                open = gazeStrip
                openSeen = now
            }
            return
        }
        stripSince = -1
        if (toolbarHovered && open != null) return
        if (hovered != null && hovered == highlight) {
            hoverSeen = now
            candidate = null
        } else if (hovered != null) {
            if (hovered != candidate) {
                candidate = hovered
                candidateSince = now
            }
            if (now - candidateSince >= highlightMs) {
                highlight = hovered
                hoverSeen = now
                candidate = null
            }
        } else candidate = null
        if (highlight != null && now - hoverSeen > lingerMs) highlight = null
    }
}
