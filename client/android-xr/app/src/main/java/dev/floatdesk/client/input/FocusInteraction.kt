package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.FocusRect

/**
 * What a tap would frame: a screen or a window. [rect] and the contact are in image coordinates
 * from 0 to 1. [resetDesktop] stands for the gesture that shows the whole desktop again.
 */
internal data class FocusTarget(
    val rect: FocusRect,
    val screen: String,
    val windowId: Long? = null,
    val contactU: Float = rect.centerU,
    val contactV: Float = rect.centerV,
    val resetDesktop: Boolean = false,
)

/** The screen under a contact and, if there is one, the window. */
internal data class FocusHover(val screen: FocusTarget, val window: FocusTarget? = null)

/**
 * The answer of the host. [rect] is what became visible, in coordinates of the host desktop from 0
 * to 1.
 */
internal data class FocusResult(
    val requestId: Int,
    val ok: Boolean,
    val rect: FocusRect?,
    val message: String = "",
)

/** One targeting context: hands win, system gaze is the fallback; mouse routing stays separate. */
internal fun focusAimContacts(
    hands: Map<String, PointerTarget>,
    gaze: PointerTarget?,
): Map<String, PointerTarget> =
    if (hands.isNotEmpty()) hands else gaze?.let { mapOf("GAZE" to it) } ?: emptyMap()

/** Resolve hand aim first, with gaze as a separately enabled fallback. */
internal fun magnificationContactWindow(
    hands: Map<String, PointerTarget>,
    gazeWindow: Long?,
    gazeEnabled: Boolean,
    contactTime: (String, PointerTarget) -> Long,
    windowAt: (PointerTarget) -> Long?,
    ownerOf: (Long) -> Long?,
): Long? {
    val handWindow =
        hands.entries.maxByOrNull { (side, hit) -> contactTime(side, hit) }?.value?.let(windowAt)
    val hit = handWindow ?: gazeWindow.takeIf { gazeEnabled } ?: return null
    return ownerOf(hit) ?: hit
}

/** Capture on contact, select on release. A deliberate overlapping two-finger contact wins. */
internal class FocusGestures(
    private val thresholds: () -> PinchThresholds = { PinchThresholds.Default }
) {
    private data class Hold(val side: String, val fingers: Int, val target: FocusTarget)

    private val previous = mutableMapOf<String, Int>()
    private var hold: Hold? = null
    private var chordRelease: String? = null

    fun update(
        enabled: Boolean,
        blocked: Boolean,
        samples: Map<String, FingerPinch>,
        hover: Map<String, FocusHover>,
    ): FocusTarget? {
        previous.keys.retainAll(samples.keys)
        val policy = thresholds()
        val edges = samples.mapValues { (side, sample) ->
            val bits =
                (if (policy.indexClosed(side, sample.indexMetres)) 1 else 0) or
                    (if (policy.middleClosed(side, sample.middleMetres)) 2 else 0)
            val before = previous.put(side, bits) ?: bits
            bits to (bits and before.inv())
        }
        // Observe opens while blocked, rather than clearing a latch that requires another wide
        // opening.
        if (!enabled || blocked) {
            hold = null
            chordRelease = null
            return null
        }
        chordRelease?.let { side ->
            if ((edges[side]?.first ?: 0) == 0) chordRelease = null
            return null
        }
        hold?.let { current ->
            val sample = samples[current.side]
            if (sample == null) {
                hold = null
                return null
            }
            val bits = edges.getValue(current.side).first
            // Upgrade only when the second finger newly closes while the owned finger is closed.
            // A finger already resting closed before this gesture must not turn it into Reset.
            if (
                current.fingers != 3 &&
                    bits == 3 &&
                    edges.getValue(current.side).second and current.fingers.inv() != 0
            ) {
                hold = current.copy(fingers = 3, target = current.target.copy(resetDesktop = true))
                return null
            }
            if (bits and current.fingers == current.fingers) return null
            hold = null
            if (current.fingers == 3) chordRelease = current.side.takeIf { bits != 0 }
            return current.target
        }
        for ((side, state) in edges) {
            val pressed = state.second
            if (pressed == 0) continue
            val target = hover[side] ?: hover.values.singleOrNull() ?: continue
            val index = pressed and 1 != 0
            val fingers = if (pressed == 3) 3 else if (index) 1 else 2
            val captured = if (index) target.window ?: target.screen else target.screen
            hold =
                Hold(
                    side,
                    fingers,
                    if (fingers == 3) captured.copy(resetDesktop = true) else captured,
                )
            break
        }
        return null
    }
}

/** A visible pane reserves gaze even when it has no focusable X11 window. */
internal fun paneAwareFocusWindow(
    handChild: Long?,
    gazePane: Long?,
    isFocusable: (Long) -> Boolean,
    desktopWindow: () -> Long?,
): Long? {
    val pane = handChild ?: gazePane
    return if (pane == null) desktopWindow() else pane.takeIf(isFocusable)
}

/**
 * Dwell on window identity rather than noisy pixel coordinates. No desktop transform side effects.
 */
internal class GazeWindowFocus(private val dwellMs: Long = 250) {
    private var candidate: Long? = null
    private var since = 0L
    private var selected: Long? = null
    private var lastAt = Long.MIN_VALUE

    fun update(now: Long, enabled: Boolean, blocked: Boolean, window: Long?): Long? {
        if (lastAt != Long.MIN_VALUE && (now < lastAt || now - lastAt > 150)) {
            candidate = null
            selected = null
        }
        lastAt = now
        if (!enabled || blocked || window == null) {
            candidate = null
            selected = null
            return null
        }
        if (candidate != window) {
            candidate = window
            since = now
            return null
        }
        if (selected == window || now - since < dwellMs) return null
        selected = window
        return window
    }
}
