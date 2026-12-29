package dev.floatdesk.client.toolbar

import dev.floatdesk.client.input.PointerTarget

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
        paneGazeKey?.takeIf { it.startsWith("menu:") }
            ?: panelHands.values.firstNotNullOfOrNull {
                it.spaceKey.takeIf { key -> key.startsWith("menu:") }
            }
    val childHover = childPaneKey?.removePrefix("menu:")?.substringBefore(':')?.toLongOrNull()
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
