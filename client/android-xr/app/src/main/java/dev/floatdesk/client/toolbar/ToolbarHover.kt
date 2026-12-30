package dev.floatdesk.client.toolbar

import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.pane.PaneKeys

/**
 * The [hover] of the panes by hands and by gaze, without hands that [looksAt] refuses because they
 * aim away from the gaze. [paneOf] names the pane under each hand. A pane whose hand is not known
 * keeps its hover.
 */
internal fun paneHoverNearGaze(
    hover: Map<String, Pair<Boolean, Boolean>>,
    paneOf: Map<String, String?>,
    looksAt: (String) -> Boolean,
): Map<String, Pair<Boolean, Boolean>> = hover.mapValues { (key, pointing) ->
    val hands = paneOf.filterValues { it == key }.keys
    (pointing.first && (hands.isEmpty() || hands.any(looksAt))) to pointing.second
}

/** Gaze highlights only under system eye-and-hand aiming; hand-only aiming requires hover. */
internal fun toolbarHoverTarget(
    eyeAiming: Boolean,
    paneGazeKey: String?,
    panelHands: Map<String, PointerTarget>,
    hoverHands: Map<String, PointerTarget>,
    magnifierPointerHover: Map<String, Pair<Boolean, Boolean>>,
    systemGaze: PointerTarget?,
    rawDesktopGazeTarget: PointerTarget?,
    isMagnifier: (String) -> Boolean,
    isDesktopHand: (String) -> Boolean,
    isWindow: (Long) -> Boolean,
    windowAt: (PointerTarget) -> Long?,
): ToolbarTarget? {
    val magnifierHover =
        (if (eyeAiming) paneGazeKey?.takeIf(isMagnifier) else null)
            ?: magnifierPointerHover.entries
                .firstOrNull { (key, hover) ->
                    isMagnifier(key) && (hover.first || eyeAiming && hover.second)
                }
                ?.key
    val childPaneKey =
        paneGazeKey?.takeIf(PaneKeys::isMenu)
            ?: panelHands.values.firstNotNullOfOrNull {
                it.spaceKey.takeIf(PaneKeys::isMenu)
            }
    val childHover = childPaneKey?.let(PaneKeys::menuChild)
    val windowHover =
        childHover?.takeIf(isWindow)
            ?: (if (!eyeAiming || paneGazeKey != null) null
            else systemGaze?.let(windowAt) ?: rawDesktopGazeTarget?.let(windowAt))
            ?: hoverHands.entries.firstNotNullOfOrNull { (side, hit) ->
                if (isDesktopHand(side)) windowAt(hit) else null
            }
    return windowHover?.takeIf { it == childHover }?.let { ToolbarTarget.Window(it, childPaneKey) }
        ?: magnifierHover?.let { ToolbarTarget.Magnifier(it) }
        ?: windowHover?.let { ToolbarTarget.Window(it) }
}
