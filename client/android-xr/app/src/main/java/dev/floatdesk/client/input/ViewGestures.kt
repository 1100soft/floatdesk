// Recognizes the pinches that pan and zoom the view.
package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.distance

/** Hand movement that turns a pinch into a gesture, in meters. The mouse and grabs use the same. */
private const val ViewMoveStartM = .008f

/**
 * Time in milliseconds in which a second finger still counts as pinched together with the first.
 */
private const val ChordMs = 150L

/** Longest still pinch in milliseconds that counts as quick. */
private const val QuickPinchMs = 350L

/**
 * How long the pinch of a moving gesture may be open or untracked, in milliseconds. Fingers that
 * rest at the contact distance open for single samples. Grabs with both hands allow the same.
 */
private const val ViewReleaseGraceMs = 120L

/** What a held pinch does to the view. */
internal enum class ViewGestureKind {
    PAN,
    ZOOM,
    PAN_AND_ZOOM,
}

/** The pinch that owns the view. [moving] says that it has moved far enough to be a gesture. */
internal data class ViewHold(
    val side: String,
    val finger: ViewFinger,
    val kind: ViewGestureKind,
    val beganAt: Long,
    val moving: Boolean = false,
)

/** What one sample changed. A quick middle or ring pinch without movement is [TAPPED]. */
internal enum class ViewGestureEvent {
    NONE,
    STARTED,
    ENDED,
    TAPPED,
}

/**
 * Turns pinch samples into at most one held view gesture. It knows nothing about the desktop: who
 * holds it decides what the movement means.
 *
 * A finger must have been seen open before its pinch can start anything. A refused pinch therefore
 * stays without effect until it opens. This also keeps the ring finger quiet while a fist opens.
 */
internal class ViewGestures(
    private val thresholds: () -> PinchThresholds = { PinchThresholds.Default }
) {
    var hold: ViewHold? = null
        private set

    private val armed = mutableSetOf<Pair<String, ViewFinger>>()
    private var start: FloatArray? = null
    private var openSince: Long? = null

    /** Whether [sample] still closes the pinch of [held]. */
    fun closes(held: ViewHold, sample: FingerPinch?): Boolean =
        sample != null && held.finger in near(held.side, sample)

    /** The fingers within their contact distance, whatever that means. */
    private fun near(side: String, sample: FingerPinch): Set<ViewFinger> {
        val policy = thresholds()
        return buildSet {
            if (policy.indexClosed(side, sample.indexMetres)) add(ViewFinger.INDEX)
            if (policy.middleClosed(side, sample.middleMetres)) add(ViewFinger.MIDDLE)
            if (policy.ringClosed(side, sample.ringMetres)) add(ViewFinger.RING)
        }
    }

    /** The one finger that pinches, or null for none and for several together. */
    private fun pinching(near: Set<ViewFinger>, sample: FingerPinch): ViewFinger? {
        // The ring finger comes along with the others and only counts alone.
        val finger = (near - ViewFinger.RING).ifEmpty { near }.singleOrNull()
        return finger.takeIf { it != ViewFinger.RING || isRingAlone(sample) }
    }

    private fun isRingAlone(sample: FingerPinch) =
        thresholds().ringAlone(sample.indexMetres, sample.middleMetres)

    /**
     * Process one sample of the hands. Only the [allowed] fingers can hold the view, and a held
     * gesture ends when its finger no longer is. [mayStart] decides for each side whether its pinch
     * may take hold now. A ring pinch pans and zooms at once, and so does an index pinch with
     * [indexZooms].
     */
    fun update(
        nowMs: Long,
        allowed: Set<ViewFinger>,
        samples: Map<String, FingerPinch>,
        indexZooms: Boolean = false,
        mayStart: (String) -> Boolean,
    ): ViewGestureEvent {
        val contacts = samples.mapValues { (side, sample) -> near(side, sample) }
        armed.removeAll { it.first !in samples }
        for ((side, fingers) in contacts) for (finger in ViewFinger.entries) if (finger !in fingers)
            armed.add(side to finger)
        val held = hold
        if (held != null) {
            // Another pinch during a gesture means nothing, also after the gesture has ended.
            for ((side, fingers) in contacts) if (side != held.side)
                fingers.forEach { armed.remove(side to it) }
            return if (held.finger in allowed) advance(held, nowMs, samples[held.side]) else end()
        }
        for ((side, fingers) in contacts.toSortedMap()) {
            val fresh = fingers.filter { (side to it) in armed }
            if (fresh.isEmpty()) continue
            fingers.forEach { armed.remove(side to it) }
            // Index and middle together are the middle click of the mouse, and no view gesture.
            val finger = pinching(fingers, samples.getValue(side))
            if (finger == null || finger !in fresh || finger !in allowed || !mayStart(side))
                continue
            val kind =
                when {
                    finger == ViewFinger.MIDDLE -> ViewGestureKind.ZOOM
                    finger == ViewFinger.RING || indexZooms -> ViewGestureKind.PAN_AND_ZOOM
                    else -> ViewGestureKind.PAN
                }
            hold = ViewHold(side, finger, kind, nowMs)
            start = samples.getValue(side).position?.copyOf()
            openSince = null
            return ViewGestureEvent.STARTED
        }
        return ViewGestureEvent.NONE
    }

    /** Drop the held gesture. Its pinch must open before the next one. */
    fun cancel() {
        hold?.let { armed.remove(it.side to it.finger) }
        end()
    }

    private fun advance(held: ViewHold, nowMs: Long, sample: FingerPinch?): ViewGestureEvent {
        if (!closes(held, sample)) {
            if (!held.moving) {
                val tapped =
                    sample != null &&
                        held.finger != ViewFinger.INDEX &&
                        nowMs - held.beganAt <= QuickPinchMs
                end()
                return if (tapped) ViewGestureEvent.TAPPED else ViewGestureEvent.ENDED
            }
            val since = openSince ?: nowMs.also { openSince = it }
            return if (nowMs - since >= ViewReleaseGraceMs) end() else ViewGestureEvent.NONE
        }
        openSince = null
        if (
            !held.moving &&
                nowMs - held.beganAt <= ChordMs &&
                sample != null &&
                (near(held.side, sample) - ViewFinger.RING - held.finger).isNotEmpty()
        ) {
            armed.removeAll { it.first == held.side }
            return end()
        }
        val position = sample?.position
        val from = start
        if (from == null) start = position?.copyOf()
        else if (!held.moving && position != null && distance(position, from) >= ViewMoveStartM)
            hold = held.copy(moving = true)
        return ViewGestureEvent.NONE
    }

    private fun end(): ViewGestureEvent {
        hold = null
        start = null
        openSince = null
        return ViewGestureEvent.ENDED
    }
}
