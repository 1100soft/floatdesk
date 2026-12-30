// Decides which open palm carries the menu, and whether it may open it.
package dev.floatdesk.client.palm

/**
 * How long after it was last seen a palm may bring the menu back without another gaze check, in
 * milliseconds. The menu hides for single frames in which the hand reads as turned away, and the
 * wearer then looks at the menu and not at the palm.
 */
private const val ReopenMs = 1000L

/**
 * Chooses the hand of the palm menu.
 *
 * Opening the menu can depend on a check, but keeping it open never does. Unlike a refused pinch, a
 * refused palm is asked again in every frame, so looking at it opens the menu.
 */
internal class PalmOpening {
    private var lastSide: String? = null
    private var lastSeenAt = 0L

    /** The palm on [side] carries the menu at [nowMs]. */
    fun shown(side: String, nowMs: Long) {
        lastSide = side
        lastSeenAt = nowMs
    }

    /**
     * The palm among the [candidates], by side, that carries the menu, or null. [hostSide] is the
     * hand that carries it already. [mayOpen] is only asked about a palm that would open it.
     */
    fun <T : Any> choose(
        candidates: Map<String, T>,
        hostSide: String?,
        nowMs: Long,
        mayOpen: (String) -> Boolean,
    ): T? =
        candidates[hostSide]
            ?: candidates.entries
                .firstOrNull { (side, _) -> returns(side, nowMs) || mayOpen(side) }
                ?.value

    private fun returns(side: String, nowMs: Long) =
        side == lastSide && nowMs - lastSeenAt <= ReopenMs
}
