// The fist that lets the layout follow the head: the shape of a hand, and when it counts as held.
package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.distance

/** How long a fist must stay closed before it counts as deliberate, in milliseconds. */
private const val HoldMs = 200L

/** How long a hand must read as open before its fist ends. Single frames are often misread. */
private const val OpenMs = 50L

/**
 * How long a fist outlasts a hand that is not seen, in milliseconds. A hand that moves fast is
 * rejected for 200 ms at a time.
 */
private const val AwayMs = 400L

/** How much farther the fingertips of a fist may go once it is closed, as a factor. */
private const val LooseFactor = 1.15f

/** How far a hand is closed. Only a [FIRM] one starts a fist, and a [LOOSE] one keeps it. */
internal enum class FistShape {
    FIRM,
    LOOSE,
    OPEN,
}

/** Whether all fingertips are close to both the [wrist] and the [palm] center. */
internal fun firmFist(
    wrist: FloatArray,
    palm: FloatArray,
    tips: List<FloatArray>,
    span: Float,
): Boolean =
    tips.size == 4 &&
        tips.all { distance(it, wrist) < span * 1.05f && distance(it, palm) < span * 0.70f }

/** The shape of a hand with these joints. [span] is the distance from wrist to middle knuckle. */
internal fun fistShape(
    wrist: FloatArray,
    palm: FloatArray,
    tips: List<FloatArray>,
    span: Float,
): FistShape =
    when {
        firmFist(wrist, palm, tips, span) -> FistShape.FIRM
        firmFist(wrist, palm, tips, span * LooseFactor) -> FistShape.LOOSE
        else -> FistShape.OPEN
    }

/**
 * Tells whether a fist is held, from the shape of both hands in each frame.
 *
 * Starting one can depend on a check, but keeping it never does. A refused fist is asked again in
 * every frame, so looking at it is enough. All times are uptime milliseconds.
 */
internal class FistGesture {
    private class Closed(val since: Long) {
        var seenAt = since
        var openSince: Long? = null
        var spent = false
    }

    private val closed = mutableMapOf<String, Closed>()

    /** The side of the fist that is held, or null. */
    var side: String? = null
        private set

    /** The side of a fist that was closed for long enough, but may not start. For the log. */
    var refused: String? = null
        private set

    /** Whether a fist that no longer counts is still closed. */
    val spent
        get() = closed.values.any { it.spent }

    /** Fists that are closed now do not count until they have opened. New ones do. */
    fun spend() {
        closed.values.forEach { it.spent = true }
        side = null
    }

    /**
     * Advance to [now] and return whether a fist is held. [shapes] has the hands that could be read
     * in this frame, by side. [mayStart] is only asked about a fist that would start now.
     */
    fun update(
        now: Long,
        shapes: Map<String, FistShape>,
        mayStart: (String) -> Boolean,
    ): Boolean {
        for ((hand, shape) in shapes) {
            val fist =
                closed[hand]
                    ?: if (shape == FistShape.FIRM) Closed(now).also { closed[hand] = it }
                    else continue
            fist.seenAt = now
            if (shape != FistShape.OPEN) fist.openSince = null
            else if (fist.openSince == null) fist.openSince = now
        }
        closed.values.removeAll { fist ->
            now - fist.seenAt > AwayMs || fist.openSince?.let { now - it >= OpenMs } == true
        }
        if (side !in closed) side = null
        refused = null
        if (side == null)
            for ((hand, fist) in closed) {
                val ready = now - fist.since >= HoldMs && shapes[hand] == FistShape.FIRM
                if (!ready || fist.spent) continue
                if (mayStart(hand)) {
                    side = hand
                    break
                }
                refused = hand
            }
        return side != null
    }
}
