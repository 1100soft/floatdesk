package dev.floatdesk.client.geometry

/**
 * A rectangle in the combined desktop image, from 0 to 1 from its left and top edges. It does not
 * depend on stream downscaling or on the visual spacing between screens.
 */
internal data class FocusRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val centerU
        get() = (left + right) * .5f

    val centerV
        get() = (top + bottom) * .5f

    fun contains(u: Float, v: Float) = u >= left && u <= right && v >= top && v <= bottom

    /** The common part, or null when there is none. */
    fun intersect(other: FocusRect): FocusRect? {
        val r =
            FocusRect(
                maxOf(left, other.left),
                maxOf(top, other.top),
                minOf(right, other.right),
                minOf(bottom, other.bottom),
            )
        return r.takeIf { it.right > it.left && it.bottom > it.top }
    }
}
