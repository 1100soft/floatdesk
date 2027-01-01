// Makes sure that the desktop's video is really drawn at the size that was asked for.
package dev.floatdesk.client.desktop

/**
 * How long the desktop keeps its full size after the last sharper window, in ms. When the gaze goes
 * from one window to the next there is a gap of up to 1.5 seconds without one.
 */
private const val DetailHoldMs = 3_000L

/** Time in ms for a frame to be drawn before its size is compared. */
private const val CompareMs = 250L

/** If the size is still another one after this many repeats, the system does not allow it. */
private const val MaxRepeats = 12

/**
 * The size of one desktop's video output, from the request to the picture.
 *
 * Android XR can lose a request without an error, and then the desktop stays at the old size, where
 * a sharper window cannot be seen. So this compares the drawn size with the requested one and has
 * the request repeated until they agree. See "The desktop is resized without a producer" in the
 * architecture guide.
 *
 * Used from the frame loop on main. All times are uptime in ms.
 */
internal class VideoOutputRequest(private val report: (String) -> Unit) {
    private var detail: Pair<Int, Int>? = null
    private var detailAt = 0L

    /** The size that is waited for, or null once it was seen or given up. */
    private var awaited: Pair<Int, Int>? = null
    private var requestedAt = 0L
    private var repeats = 0

    /** The size to ask for. [wanted] is the one for a sharper window, or null without one. */
    fun size(wanted: Pair<Int, Int>?, now: Long): Pair<Int, Int>? {
        if (wanted != null) {
            detail = wanted
            detailAt = now
        } else if (now - detailAt >= DetailHoldMs) detail = null
        return detail
    }

    /** The size [pixels] was requested, for the first time or again. */
    fun requested(pixels: Pair<Int, Int>?, now: Long) {
        if (awaited != pixels) repeats = 0
        awaited = pixels
        requestedAt = now
    }

    /** Whether to ask again, because the last frame was [drawn] at another size. Null: no frame. */
    fun repeat(drawn: Pair<Int, Int>?, now: Long): Boolean {
        val size = awaited ?: return false
        if (drawn == null || now - requestedAt < CompareMs) return false
        if (drawn == size || repeats == MaxRepeats) {
            val result = if (drawn == size) "reached" else "not reached, drawn=$drawn"
            if (repeats > 0) report("desktop output size $size $result after $repeats repeats")
            awaited = null
            return false
        }
        requestedAt = now
        repeats++
        return true
    }
}
