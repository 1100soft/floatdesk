package dev.floatdesk.client.desktop

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.surface.SubmittedDesktop

/** Map the normalized host reply through the desktop frame visible when it arrives. */
internal fun focusReplyBounds(
    rect: FocusRect,
    submitted: SubmittedDesktop?,
    directMapping: () -> ScreenPresentation?,
): FloatArray? {
    val mapping = submitted?.sourceMapping ?: directMapping()
    val displayed = mapping?.displayBounds(rect) ?: return null
    return floatArrayOf(displayed.left, displayed.top, displayed.right, displayed.bottom)
}
