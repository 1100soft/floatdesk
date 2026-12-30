// Recognizes the pinches that pan and zoom the view while Hand Mouse is off.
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

/** Index pinches pan and middle pinches zoom. */
internal enum class ViewGestureKind {
    PAN,
    ZOOM,
}

/** The pinch that owns the view. [moving] says that it has moved far enough to be a gesture. */
internal data class ViewHold(
    val side: String,
    val kind: ViewGestureKind,
    val beganAt: Long,
    val moving: Boolean = false,
)

/** What one sample changed. A quick middle pinch without movement is a [TAPPED_ZOOM]. */
internal enum class ViewGestureEvent {
    NONE,
    STARTED,
    ENDED,
    TAPPED_ZOOM,
}

/**
 * Turns pinch samples into at most one held view gesture. It knows nothing about the desktop: who
 * holds it decides what the movement means.
 *
 * A finger must have been seen open before its pinch can start anything. A refused pinch therefore
 * stays without effect until it opens.
 */
internal class ViewGestures(
    private val thresholds: () -> PinchThresholds = { PinchThresholds.Default }
) {
    var hold: ViewHold? = null
        private set

    private val armed = mutableSetOf<Pair<String, ViewGestureKind>>()
    private var start: FloatArray? = null
    private var openSince: Long? = null

    /** Whether [sample] still closes the pinch of [held]. */
    fun closes(held: ViewHold, sample: FingerPinch?): Boolean =
        sample != null && held.kind in closed(held.side, sample)

    private fun closed(side: String, sample: FingerPinch): Set<ViewGestureKind> {
        val policy = thresholds()
        return buildSet {
            if (policy.indexClosed(side, sample.indexMetres)) add(ViewGestureKind.PAN)
            if (policy.middleClosed(side, sample.middleMetres)) add(ViewGestureKind.ZOOM)
        }
    }

    /**
     * Process one sample of the hands. While not [enabled] a held gesture ends. [mayStart] decides
     * for each side whether its pinch may take hold now.
     */
    fun update(
        nowMs: Long,
        enabled: Boolean,
        samples: Map<String, FingerPinch>,
        mayStart: (String) -> Boolean,
    ): ViewGestureEvent {
        val contacts = samples.mapValues { (side, sample) -> closed(side, sample) }
        armed.removeAll { it.first !in samples }
        for ((side, fingers) in contacts) for (kind in ViewGestureKind.entries) if (
            kind !in fingers
        )
            armed.add(side to kind)
        val held = hold
        if (held != null) {
            // Another pinch during a gesture means nothing, also after the gesture has ended.
            for ((side, fingers) in contacts) if (side != held.side)
                fingers.forEach { armed.remove(side to it) }
            return if (enabled) advance(held, nowMs, samples[held.side]) else end()
        }
        for ((side, fingers) in contacts.toSortedMap()) {
            val fresh = fingers.filter { (side to it) in armed }
            if (fresh.isEmpty()) continue
            fingers.forEach { armed.remove(side to it) }
            // Both fingers together are the middle click of the mouse, and no view gesture.
            if (!enabled || fingers.size != 1 || !mayStart(side)) continue
            hold = ViewHold(side, fresh.single(), nowMs)
            start = samples.getValue(side).position?.copyOf()
            openSince = null
            return ViewGestureEvent.STARTED
        }
        return ViewGestureEvent.NONE
    }

    /** Drop the held gesture. Its pinch must open before the next one. */
    fun cancel() {
        hold?.let { armed.remove(it.side to it.kind) }
        end()
    }

    private fun advance(held: ViewHold, nowMs: Long, sample: FingerPinch?): ViewGestureEvent {
        if (!closes(held, sample)) {
            if (!held.moving) {
                val tapped =
                    sample != null &&
                        held.kind == ViewGestureKind.ZOOM &&
                        nowMs - held.beganAt <= QuickPinchMs
                end()
                return if (tapped) ViewGestureEvent.TAPPED_ZOOM else ViewGestureEvent.ENDED
            }
            val since = openSince ?: nowMs.also { openSince = it }
            return if (nowMs - since >= ViewReleaseGraceMs) end() else ViewGestureEvent.NONE
        }
        openSince = null
        if (
            !held.moving &&
                nowMs - held.beganAt <= ChordMs &&
                sample != null &&
                closed(held.side, sample).size > 1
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
