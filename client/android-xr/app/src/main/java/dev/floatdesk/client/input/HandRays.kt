// The aiming ray that the system reports for each hand, for as long as an event is recent enough.
package dev.floatdesk.client.input

/** A ray without an event for this long, in ms, no longer counts. */
private const val FreshMs = 85L

/**
 * One reported ray. [origin] and [direction] are in the space of the workspace root. [pressedAt] is
 * when the system last reported that this hand closed a pinch, in uptime milliseconds.
 */
internal class HandRay(val origin: FloatArray, val direction: FloatArray, val pressedAt: Long?)

/**
 * The latest native ray of each hand. The listeners of every desktop and pane write it, because the
 * system sends the events of a held pinch to the surface where it began. Main thread only.
 */
internal class HandRays {
    private class Sample(val ray: HandRay, val at: Long)

    private val samples = mutableMapOf<String, Sample>()

    /** Take the [ray] of an event as origin and direction. [press] marks the start of a pinch. */
    fun update(side: String, ray: Pair<FloatArray, FloatArray>, press: Boolean, now: Long) {
        val pressedAt = if (press) now else samples[side]?.ray?.pressedAt
        samples[side] = Sample(HandRay(ray.first, ray.second, pressedAt), now)
    }

    fun fresh(side: String, now: Long): HandRay? =
        samples[side]?.takeIf { now - it.at <= FreshMs }?.ray
}
