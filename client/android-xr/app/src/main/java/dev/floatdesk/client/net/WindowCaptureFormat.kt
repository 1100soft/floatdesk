package dev.floatdesk.client.net

import dev.floatdesk.client.surface.RenderPolicy

/** Shared bounded window-stream contract, used by allocation and decoder validation. */
internal object WindowCaptureFormat {
    const val MaxDimension = 4096
    const val MaxPixels = 4_194_304L
    const val MinDimension = 128
    /** Frames consist of whole H.264 blocks. Android blurs a picture that it has to crop. */
    const val Block = 16

    /**
     * Size of the frames that the host sends for a window: whole blocks around it, or the window
     * scaled down to the limits. The host has the same rule in `session/window/atlas.rs`. It uses
     * the size that the first request names, unless the window does not fit, and the compositor is
     * replaced when a frame has another size.
     */
    fun size(width: Int, height: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val whole = wholeBlocks(width) to wholeBlocks(height)
        if (
            maxOf(whole.first, whole.second) <= RenderPolicy.WindowDimension &&
                whole.first * whole.second <= RenderPolicy.WindowPixels
        )
            return whole.first.toInt() to whole.second.toInt()
        return fitted(width, height, RenderPolicy.WindowDimension, RenderPolicy.WindowPixels, Block)
    }

    /**
     * Size of the frames for a menu whose submenus will lie in them too. The host sends a larger
     * frame when one gets too small, but that takes a moment, in which the menus are blurred.
     */
    fun menuSize(width: Int, height: Int): Pair<Int, Int> =
        size(maxOf(width, MenuWidth), maxOf(height, MenuHeight))

    private const val MenuWidth = 1600
    private const val MenuHeight = 1200

    private fun wholeBlocks(side: Int): Long =
        (maxOf(side, MinDimension).toLong() + Block - 1) / Block * Block

    private fun fitted(
        width: Int,
        height: Int,
        side: Int,
        pixels: Long,
        step: Int,
    ): Pair<Int, Int> {
        val scale =
            minOf(
                1.0,
                side.toDouble() / width,
                side.toDouble() / height,
                kotlin.math.sqrt(pixels.toDouble() / (width.toDouble() * height)),
            )
        return ((width * scale).toInt() / step * step).coerceAtLeast(MinDimension) to
            ((height * scale).toInt() / step * step).coerceAtLeast(MinDimension)
    }

    /**
     * Immutable native canvas: bounded headroom avoids replacing borrowed textures on menu changes.
     */
    fun canvasSize(width: Int, height: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val shown =
            fitted(width, height, RenderPolicy.CanvasDimension, RenderPolicy.CanvasPixels, 2)
        val minimum = kotlin.math.sqrt(RenderPolicy.CanvasPixels / 2.0).toInt()
        return maxOf(minimum, shown.first) to maxOf(minimum, shown.second)
    }

    fun valid(width: Int, height: Int) =
        width in MinDimension..MaxDimension &&
            height in MinDimension..MaxDimension &&
            width.toLong() * height <= MaxPixels

    /**
     * The decoder writes coded frames into the compositor buffer; a size change must replace that
     * buffer.
     */
    fun compositorNeedsRebuild(
        compositorWidth: Int,
        compositorHeight: Int,
        codedWidth: Int,
        codedHeight: Int,
    ) = compositorWidth != codedWidth || compositorHeight != codedHeight
}
