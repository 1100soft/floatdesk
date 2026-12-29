package dev.floatdesk.client.desktop

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.media.VideoKeyLabel
import dev.floatdesk.client.net.DesktopWindow

/** The [label] for keys typed into [window], on the largest part of it that the frame shows. */
internal fun desktopTypingLabel(
    label: String,
    window: DesktopWindow,
    mapping: ScreenPresentation,
): VideoKeyLabel? {
    val rect =
        FocusRect(
            window.x.toFloat(),
            window.y.toFloat(),
            (window.x + window.width).toFloat(),
            (window.y + window.height).toFloat(),
        )
    val visible =
        mapping.displayPixelPieces(rect).maxByOrNull {
            (it.right - it.left) * (it.bottom - it.top)
        } ?: return null
    return VideoKeyLabel(label, visible)
}
