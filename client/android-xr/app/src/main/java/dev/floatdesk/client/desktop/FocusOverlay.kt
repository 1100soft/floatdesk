package dev.floatdesk.client.desktop

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.input.FocusTarget
import dev.floatdesk.client.input.WindowMove
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.net.DesktopWindow

internal fun focusOutlines(targets: List<FocusTarget>, mapping: ScreenPresentation): VideoAim =
    outlineInk(
        targets.flatMap { target ->
            mapping.displayPieces(target.rect).map { it to (target.windowId != null) }
        }
    )

internal fun referenceDragOutlines(
    source: DesktopWindow,
    target: WindowMove?,
    mapping: ScreenPresentation,
): VideoAim {
    fun pixels(x: Int, y: Int, w: Int, h: Int) =
        FocusRect(
            x.toFloat(),
            y.toFloat(),
            x.toFloat() + w,
            y.toFloat() + h,
        )
    val sourceRects =
        mapping.displayPixelPieces(pixels(source.x, source.y, source.width, source.height))
    val targetRects =
        target
            ?.let {
                mapping.displayPixelPieces(
                    pixels(it.x, it.y, it.width ?: source.width, it.height ?: source.height)
                )
            }
            .orEmpty()
    return outlineInk(sourceRects.map { it to true } + targetRects.map { it to false })
}

private fun outlineInk(rects: List<Pair<FocusRect, Boolean>>): VideoAim {
    val segments = ArrayList<Float>()
    val colors = ArrayList<Float>()
    for ((rect, window) in rects) {
        val rgb = if (window) listOf(.757f, .502f, 1f) else listOf(.4236f, .9777f, 1f)
        segments.addAll(
            listOf(
                rect.left,
                rect.top,
                rect.right,
                rect.top,
                rect.right,
                rect.top,
                rect.right,
                rect.bottom,
                rect.right,
                rect.bottom,
                rect.left,
                rect.bottom,
                rect.left,
                rect.bottom,
                rect.left,
                rect.top,
            )
        )
        repeat(4) { colors.addAll(rgb) }
    }
    return VideoAim(segments.toFloatArray(), colors = colors.toFloatArray())
}
