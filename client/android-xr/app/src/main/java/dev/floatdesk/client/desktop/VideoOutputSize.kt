package dev.floatdesk.client.desktop

/**
 * The size in pixels of a desktop's video texture for a source of [width] by [height]: the same
 * shape, never enlarged, with even sides of at most [maxDimension] and about 16 million pixels.
 */
internal fun qualityOutputSize(width: Int, height: Int, maxDimension: Int = 8192): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return 2 to 2
    val limit = maxDimension.coerceIn(2, 8192).toDouble()
    val scale =
        minOf(
            1.0,
            limit / width,
            limit / height,
            kotlin.math.sqrt(16_777_216.0 / (width.toDouble() * height)),
        )
    return maxOf(2, (width * scale).toInt() / 2 * 2) to maxOf(2, (height * scale).toInt() / 2 * 2)
}
