// The parts of a video that an output shows: where each is drawn, and how large its pixels are.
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

/**
 * The size of a pixel of a video of [width] by [height], as a share of the part [crop] of it.
 * Sharpening compares neighboring pixels. With shares of the whole video they would lie closer
 * together than pixels, and a small part of a large video would hardly be sharpened.
 */
internal fun videoTexel(crop: VideoCrop?, width: Int, height: Int): Pair<Float, Float> {
    val shareX = crop?.takeUnless { it.empty }?.let { it.right - it.left } ?: 1f
    val shareY = crop?.takeUnless { it.empty }?.let { it.bottom - it.top } ?: 1f
    return 1f / (width * shareX) to 1f / (height * shareY)
}
