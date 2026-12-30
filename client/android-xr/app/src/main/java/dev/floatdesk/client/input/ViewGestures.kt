// Recognizes the pinches that pan and zoom the view while Hand Mouse is off.
package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.cross3
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.wideDot
import kotlin.math.abs
import kotlin.math.acos

/** Hand movement that turns a pinch into a gesture, in meters. The mouse and grabs use the same. */
private const val ViewMoveStartM = .008f

/**
 * The same in meters for an index pinch that can pan or zoom. It takes longer, because the first
 * millimeters of a movement do not show its direction yet.
 */
private const val ChoiceMoveStartM = .014f

/**
 * Largest angle in degrees between the movement and the direction of the head at which such a pinch
 * zooms. It is less than half a right angle, because a hand moves in arcs: a pan also comes a
 * little closer, and a pan that turns into a zoom is worse than the reverse.
 */
private const val ZoomConeDegrees = 35f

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
}

/** The finger that meets the thumb, and what its pinch does unless the movement decides. */
internal enum class ViewFinger(val kind: ViewGestureKind) {
    INDEX(ViewGestureKind.PAN),
    MIDDLE(ViewGestureKind.ZOOM),
}

/**
 * The pinch that owns the view. [moving] says that it has moved far enough to be a gesture. From
 * then on [kind] is final. [slantDegrees] is the angle between that movement and the direction of
 * the head if it has decided the kind.
 */
internal data class ViewHold(
    val side: String,
    val finger: ViewFinger,
    val beganAt: Long,
    val kind: ViewGestureKind = finger.kind,
    val moving: Boolean = false,
    val slantDegrees: Float? = null,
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

    private val armed = mutableSetOf<Pair<String, ViewFinger>>()
    private var start: FloatArray? = null
    private var openSince: Long? = null

    /** Whether [sample] still closes the pinch of [held]. */
    fun closes(held: ViewHold, sample: FingerPinch?): Boolean =
        sample != null && held.finger in closed(held.side, sample)

    private fun closed(side: String, sample: FingerPinch): Set<ViewFinger> {
        val policy = thresholds()
        return buildSet {
            if (policy.indexClosed(side, sample.indexMetres)) add(ViewFinger.INDEX)
            if (policy.middleClosed(side, sample.middleMetres)) add(ViewFinger.MIDDLE)
        }
    }

    /**
     * Process one sample of the hands. While not [enabled] a held gesture ends. [mayStart] decides
     * for each side whether its pinch may take hold now. With [indexZooms] an index pinch pans or
     * zooms, whichever its first movement looks like.
     */
    fun update(
        nowMs: Long,
        enabled: Boolean,
        samples: Map<String, FingerPinch>,
        indexZooms: Boolean = false,
        mayStart: (String) -> Boolean,
    ): ViewGestureEvent {
        val contacts = samples.mapValues { (side, sample) -> closed(side, sample) }
        armed.removeAll { it.first !in samples }
        for ((side, fingers) in contacts) for (finger in ViewFinger.entries) if (finger !in fingers)
            armed.add(side to finger)
        val held = hold
        if (held != null) {
            // Another pinch during a gesture means nothing, also after the gesture has ended.
            for ((side, fingers) in contacts) if (side != held.side)
                fingers.forEach { armed.remove(side to it) }
            return if (enabled) advance(held, nowMs, samples[held.side], indexZooms) else end()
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
        hold?.let { armed.remove(it.side to it.finger) }
        end()
    }

    private fun advance(
        held: ViewHold,
        nowMs: Long,
        sample: FingerPinch?,
        indexZooms: Boolean,
    ): ViewGestureEvent {
        if (!closes(held, sample)) {
            if (!held.moving) {
                val tapped =
                    sample != null &&
                        held.finger == ViewFinger.MIDDLE &&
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
        else if (!held.moving && position != null)
            hold =
                moved(held, sample, from, position, indexZooms && held.finger == ViewFinger.INDEX)
        return ViewGestureEvent.NONE
    }

    /** [held] after the hand has gone from [from] to [to]. [chooses] lets that decide the kind. */
    private fun moved(
        held: ViewHold,
        sample: FingerPinch,
        from: FloatArray,
        to: FloatArray,
        chooses: Boolean,
    ): ViewHold {
        if (distance(to, from) < if (chooses) ChoiceMoveStartM else ViewMoveStartM) return held
        if (!chooses) return held.copy(moving = true)
        // Toward and away from the wearer count the same.
        val along =
            wideDot(normalize3(subtract(to, from)), normalize3(cross3(sample.up, sample.right)))
        val slant = Math.toDegrees(acos(abs(along).coerceAtMost(1f)).toDouble()).toFloat()
        val kind = if (slant <= ZoomConeDegrees) ViewGestureKind.ZOOM else ViewGestureKind.PAN
        return held.copy(kind = kind, moving = true, slantDegrees = slant)
    }

    private fun end(): ViewGestureEvent {
        hold = null
        start = null
        openSince = null
        return ViewGestureEvent.ENDED
    }
}
