// One of several parts of a video that are drawn side by side into the same output.
package dev.floatdesk.client.media

import dev.floatdesk.client.geometry.FocusRect
import kotlin.math.roundToInt

/** Draws [crop] of the video into [output], a share of the picture area from its top left. */
internal data class VideoTile(val output: FocusRect, val crop: VideoCrop)

/**
 * The OpenGL viewport of a tile, as left, bottom, width and height in pixels. The picture area is
 * centered in an output of [width] by [height] and takes the share [aperture] of it.
 */
internal fun tileViewport(
    output: FocusRect,
    aperture: Pair<Float, Float>?,
    width: Int,
    height: Int,
): IntArray {
    val (shareX, shareY) = aperture ?: (1f to 1f)
    fun place(value: Float, share: Float, side: Int) =
        ((.5f + (value - .5f) * share) * side).roundToInt()
    val left = place(output.left, shareX, width)
    val right = place(output.right, shareX, width)
    val top = place(output.top, shareY, height)
    val bottom = place(output.bottom, shareY, height)
    return intArrayOf(left, height - bottom, maxOf(1, right - left), maxOf(1, bottom - top))
}
