// Decides when the log records the fingers and the native ray of a hand. Input never depends on it.
package dev.floatdesk.client.input

import java.util.concurrent.ConcurrentHashMap

/** A finger this close to the thumb, in meters, may be about to pinch. */
private const val NearMetres = .035f

/** The recording goes on this long after the fingers parted, to show how a release ends. */
private const val TailMs = 400L

/**
 * Opens the recording of a hand around its pinches, so that an idle hand does not fill the log.
 *
 * The recording is there to compare a ring pinch with the others, and the native ray with the
 * wrist. Samples arrive on the thread that publishes the joints, and the native listeners and the
 * frame loop ask on the main thread. Times are uptime milliseconds.
 */
internal object HandRecording {
    private val nearAt = ConcurrentHashMap<String, Long>()

    /** Take the smallest distance of a finger to the thumb in meters and return [active]. */
    fun sample(side: String, nearest: Float, now: Long): Boolean {
        if (nearest <= NearMetres) nearAt[side] = now
        return active(side, now)
    }

    /** Whether to record the hand on this [side], or any hand if the event does not name one. */
    fun active(side: String, now: Long): Boolean =
        if (side == "DEFAULT") nearAt.values.any { now - it <= TailMs }
        else nearAt[side]?.let { now - it <= TailMs } == true
}
