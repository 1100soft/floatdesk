// The part of the desktop that a popup sheet stands for, and what a captured frame shows in it.
package dev.floatdesk.client.net

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.media.VideoTile

/**
 * A rectangle of the desktop in host pixels. A popup sheet shows the menus of one capture in it,
 * each where the desktop has it, and nothing between them.
 *
 * [withOwner] tells that the captured window is itself a popup on the sheet. A magnifier already
 * shows its window, so its sheet has the menus only.
 */
internal data class PopupSheetArea(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val withOwner: Boolean,
) {
    /** The windows of a frame that belong on the sheet, the lowest first. Detached ones do not. */
    fun shown(layout: WindowCaptureLayout): List<DesktopWindow> =
        (if (withOwner) listOf(layout.owner) else emptyList()) +
            layout.regions.filter { it.drawable && !it.detached }

    /** Where [window] lies on the sheet, as shares of its width and height. */
    fun place(window: DesktopWindow) =
        FocusRect(
            (window.x - x).toFloat() / width,
            (window.y - y).toFloat() / height,
            (window.x + window.width - x).toFloat() / width,
            (window.y + window.height - y).toFloat() / height,
        )

    fun tiles(windows: List<DesktopWindow>, layout: WindowCaptureLayout): List<VideoTile> =
        windows.map {
            VideoTile(place(it), layout.crop(it))
        }
}
