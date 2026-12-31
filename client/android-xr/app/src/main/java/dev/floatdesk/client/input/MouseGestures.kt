package dev.floatdesk.client.input

import kotlin.math.hypot

/**
 * A pinch this many ms after a click still belongs to it, as in a double click. Desktop toolkits
 * allow the same time between two presses.
 */
internal const val RepeatClickMs = 400L

/**
 * The fingers of one hand in one sample: the distances from the thumb tip to the index and to the
 * middle finger tip, and the palm [position]. [right] and [up] are the axes of the head, in which
 * scrolling is measured. [ringMetres] is the distance to the ring finger tip, infinite if that is
 * not tracked.
 */
internal data class FingerPinch(
    val indexMetres: Float,
    val middleMetres: Float,
    val position: FloatArray? = null,
    val right: FloatArray = floatArrayOf(1f, 0f, 0f),
    val up: FloatArray = floatArrayOf(0f, 1f, 0f),
    val ringMetres: Float = Float.POSITIVE_INFINITY,
)

/**
 * Contacts on the virtual touchpad. [x] and [y] are their place on it from 0 to 1, starting in the
 * middle. A frame with no [fingers] ends the scroll.
 */
internal data class TouchpadFrame(val fingers: Int, val x: Float, val y: Float)

/** A completed click with the X11 [button] number. */
internal data class MouseClick(val target: PointerTarget, val button: Int)

/**
 * What one step of the gestures asks for. [dragging] means that the button is held at [target].
 * [clicked] is set when a left click ended there, whether sent as [click] or as a press and
 * release.
 */
internal data class MouseGestureOutput(
    val target: PointerTarget?,
    val dragging: Boolean = false,
    val click: MouseClick? = null,
    val scroll: TouchpadFrame? = null,
    val clicked: PointerTarget? = null,
)

internal fun lockedMouseContact(held: PointerTarget?, candidate: PointerTarget?): PointerTarget? =
    candidate?.takeIf {
        held != null && it.spaceKey == held.spaceKey && it.monitor == held.monitor
    }

/**
 * Raw finger gestures are independent of which hand supplies the aiming ray.
 *
 * A pinch becomes a click when it opens. Another index pinch at the same point within
 * [RepeatClickMs] presses the button as soon as it closes, because the host measures a double click
 * from press to press. How long that pinch is held then does not matter.
 */
internal class MouseGestures(
    private val thresholds: () -> PinchThresholds = { PinchThresholds.Default },
    private val diagnostic: (String) -> Unit = {},
) {
    private data class Hold(
        val side: String,
        val button: Int,
        val began: Long,
        val target: PointerTarget,
        val repeat: Boolean = false,
    )

    private val indexClosed = mutableSetOf<String>()
    private val middleClosed = mutableSetOf<String>()
    private val chordClosed = mutableSetOf<String>()
    private val armed = mutableMapOf<String, MutableSet<Int>>()
    private var hold: Hold? = null
    val heldTarget: PointerTarget?
        get() = hold?.target

    val engaged: Boolean
        get() = hold != null || dragging || scrolling

    private var scrolling = false
    private var scrollOrigin: FloatArray? = null
    private val scrollFiltered = FloatArray(2)
    private val scrollEmitted = FloatArray(2)
    private var scrollAt = 0L
    private var scrollPrevious: FloatArray? = null
    private var scrollRight = floatArrayOf(1f, 0f, 0f)
    private var scrollUp = floatArrayOf(0f, 1f, 0f)
    private var dragging = false
    private var dragTarget: PointerTarget? = null
    private var lastTarget: PointerTarget? = null
    private var lastTargetAt = 0L
    private var lastClick: MouseClick? = null
    private var lastClickAt = 0L

    private fun endScroll(): TouchpadFrame? {
        val end = if (scrolling) TouchpadFrame(0, .5f, .5f) else null
        scrolling = false
        scrollOrigin = null
        scrollFiltered.fill(0f)
        scrollEmitted.fill(0f)
        scrollAt = 0
        scrollPrevious = null
        return end
    }

    private fun armOpenContacts(sides: Set<String>) {
        for (side in sides) {
            val ready = armed.getOrPut(side) { mutableSetOf() }
            if (side !in indexClosed) ready.add(1)
            if (side !in middleClosed) ready.add(3)
            if (side !in chordClosed) ready.add(2)
        }
    }

    /**
     * Process one sampled frame, retaining the held target and emitting at most one gesture edge.
     * [mayStart] is asked once per pinch. A refused pinch has no effect until it opens.
     */
    fun update(
        nowMs: Long,
        enabled: Boolean,
        blocked: Boolean,
        samples: Map<String, FingerPinch>,
        target: PointerTarget?,
        aimSamples: Map<String, FingerPinch> = samples,
        mayStart: () -> Boolean = { true },
    ): MouseGestureOutput {
        val policy = updateContacts(samples)
        if (!enabled || blocked) return cancelBlocked(enabled, samples.keys)
        // A buffered closed sample can be older than the latest aim's release pose.
        val aimingHold = hold?.takeIf { it.button == 1 }
        val currentAim = target.takeIf {
            aimingHold == null ||
                aimSamples[aimingHold.side]?.let { sample ->
                    policy.indexClosed(aimingHold.side, sample.indexMetres)
                } == true
        }
        if (currentAim != null) {
            lastTarget = currentAim
            lastTargetAt = nowMs
        }
        armOpenContacts(samples.keys)
        hold?.let {
            return updateHold(it, nowMs, samples, target, currentAim)
        }
        return acquireHold(nowMs, samples, target, mayStart)
    }

    private fun updateContacts(samples: Map<String, FingerPinch>): PinchThresholds {
        indexClosed.retainAll(samples.keys)
        middleClosed.retainAll(samples.keys)
        chordClosed.retainAll(samples.keys)
        armed.keys.retainAll(samples.keys)
        val policy = thresholds()
        for ((side, sample) in samples) {
            if (policy.indexClosed(side, sample.indexMetres)) indexClosed.add(side)
            else indexClosed.remove(side)
            if (policy.middleClosed(side, sample.middleMetres)) middleClosed.add(side)
            else middleClosed.remove(side)
            if (side in indexClosed && side in middleClosed) chordClosed.add(side)
            else chordClosed.remove(side)
        }
        return policy
    }

    private fun cancelBlocked(enabled: Boolean, sides: Set<String>): MouseGestureOutput {
        val release = if (dragging) dragTarget else null
        lastTarget = null
        hold?.let {
            diagnostic("mouse gesture cancelled side=${it.side} reason=disabled-or-blocked")
        }
        hold = null
        dragging = false
        armed.clear()
        lastClick = null
        if (enabled) armOpenContacts(sides)
        return MouseGestureOutput(release, scroll = endScroll())
    }

    private fun updateHold(
        initial: Hold,
        nowMs: Long,
        samples: Map<String, FingerPinch>,
        target: PointerTarget?,
        currentAim: PointerTarget?,
    ): MouseGestureOutput {
        var current = initial
        for (side in samples.keys) if (
            side != current.side && (side in indexClosed || side in middleClosed)
        )
            armed.remove(side)
        if (current.side !in samples) {
            diagnostic(
                "mouse gesture cancelled side=${current.side} reason=missing-or-rejected-sample"
            )
            val release = if (dragging) dragTarget else target
            hold = null
            dragging = false
            armed.remove(current.side)
            return MouseGestureOutput(release, scroll = endScroll())
        }
        if (
            current.button != 2 &&
                !dragging &&
                !scrolling &&
                nowMs - current.began <= 150 &&
                current.side in chordClosed
        ) {
            current = current.copy(button = 2)
            hold = current
        }
        val closed =
            current.side in
                (when (current.button) {
                    1 -> indexClosed
                    2 -> chordClosed
                    else -> middleClosed
                })
        return if (closed) advanceHold(current, nowMs, samples.getValue(current.side), currentAim)
        else releaseHold(current, nowMs)
    }

    private fun advanceHold(
        current: Hold,
        nowMs: Long,
        sample: FingerPinch,
        currentAim: PointerTarget?,
    ): MouseGestureOutput {
        if (current.button == 3 && !scrolling && sample.position != null && scrollOrigin != null) {
            val delta = FloatArray(3) { sample.position[it] - scrollOrigin!![it] }
            val dx = (0..2).sumOf { (delta[it] * scrollRight[it]).toDouble() }.toFloat()
            val dy = (0..2).sumOf { (delta[it] * scrollUp[it]).toDouble() }.toFloat()
            // Movement, rather than a hold timer, distinguishes scrolling from a click.
            if (hypot(dx, dy) >= .008f) {
                scrolling = true
                diagnostic(
                    "mouse gesture scroll started side=${current.side} palmMovementMm=${hypot(dx,dy)*1000}"
                )
            }
        }
        if (scrolling) return advanceScroll(current, sample, nowMs)
        val contact = lockedMouseContact(current.target, currentAim)
        val moved =
            contact != null &&
                hypot(contact.u - current.target.u, contact.v - current.target.v) > .004f
        if (current.button == 1 && !dragging && (moved || nowMs - current.began >= 350)) {
            dragging = true
            dragTarget = current.target
            return MouseGestureOutput(current.target, true)
        }
        if (dragging && contact != null) dragTarget = contact
        return MouseGestureOutput(if (dragging) dragTarget else current.target, dragging)
    }

    private fun advanceScroll(current: Hold, sample: FingerPinch, nowMs: Long): MouseGestureOutput {
        val position = sample.position
        val before = scrollPrevious
        if (
            position == null ||
                before == null ||
                scrollOrigin == null ||
                kotlin.math.sqrt(
                    (0..2).sumOf {
                        val d = position[it] - before[it]
                        (d * d).toDouble()
                    }
                ) > .15
        ) {
            hold = null
            armed.remove(current.side)
            return MouseGestureOutput(current.target, scroll = endScroll())
        }
        scrollPrevious = position.copyOf()
        val delta = FloatArray(3) { position[it] - scrollOrigin!![it] }
        val dx = (0..2).sumOf { (delta[it] * scrollRight[it]).toDouble() }.toFloat()
        val dy = (0..2).sumOf { (delta[it] * scrollUp[it]).toDouble() }.toFloat()
        val elapsed = (nowMs - scrollAt).coerceIn(1L, 50L)
        val alpha = elapsed / (elapsed + 32f)
        val input = floatArrayOf(dx, dy)
        for (axis in input.indices) {
            scrollFiltered[axis] += alpha * (input[axis] - scrollFiltered[axis])
            val movement = scrollFiltered[axis] - scrollEmitted[axis]
            val deadband = .0015f
            scrollEmitted[axis] +=
                kotlin.math.sign(movement) *
                    (kotlin.math.abs(movement) - deadband).coerceAtLeast(0f)
        }
        scrollAt = nowMs
        return MouseGestureOutput(
            current.target,
            scroll =
                TouchpadFrame(
                    2,
                    (.5f + scrollEmitted[0] / .25f).coerceIn(.15f, .85f),
                    (.5f - scrollEmitted[1] / .15f).coerceIn(.1f, .9f),
                ),
        )
    }

    private fun releaseHold(current: Hold, nowMs: Long): MouseGestureOutput {
        diagnostic(
            "mouse gesture released side=${current.side} button=${current.button} heldMs=${nowMs-current.began} scrolling=$scrolling dragging=$dragging"
        )
        hold = null
        if (scrolling) return MouseGestureOutput(current.target, scroll = endScroll())
        if (dragging) {
            dragging = false
            val end = dragTarget ?: current.target
            val again = current.repeat && end.u == current.target.u && end.v == current.target.v
            if (again) lastClickAt = nowMs else lastClick = null
            return MouseGestureOutput(end, clicked = current.target.takeIf { again })
        }
        // A sampled contact followed by release is a click, even within one frame.
        val click = MouseClick(current.target, current.button)
        lastClick = click
        lastClickAt = nowMs
        return MouseGestureOutput(
            current.target,
            click = click,
            clicked = current.target.takeIf { current.button == 1 },
        )
    }

    /** The point of the last left click, if a pinch at [target] now is another click there. */
    private fun repeatedClick(target: PointerTarget, nowMs: Long): PointerTarget? =
        lastClick
            ?.takeIf { it.button == 1 && nowMs - lastClickAt <= RepeatClickMs }
            ?.target
            ?.takeIf {
                lockedMouseContact(it, target) != null &&
                    hypot(it.u - target.u, it.v - target.v) < .015f
            }

    private fun acquireHold(
        nowMs: Long,
        samples: Map<String, FingerPinch>,
        target: PointerTarget?,
        mayStart: () -> Boolean,
    ): MouseGestureOutput {
        val startTarget = target ?: lastTarget?.takeIf { nowMs - lastTargetAt <= 120 }
        for (side in samples.keys.sorted()) {
            val ready = armed[side] ?: continue
            val button =
                when {
                    side in chordClosed && 2 in ready -> 2
                    side in indexClosed && side !in middleClosed && 1 in ready -> 1
                    side in middleClosed && side !in indexClosed && 3 in ready -> 3
                    else -> continue
                }
            ready.clear()
            if (startTarget == null) {
                diagnostic("mouse gesture ignored side=$side reason=no-target")
                continue
            }
            val again = if (button == 1) repeatedClick(startTarget, nowMs) else null
            if (again == null && !mayStart()) {
                diagnostic("mouse gesture ignored side=$side reason=gaze-elsewhere")
                continue
            }
            diagnostic("mouse gesture started side=$side button=$button repeat=${again != null}")
            if (again != null) {
                hold = Hold(side, button, nowMs, again, repeat = true)
                dragging = true
                dragTarget = again
                return MouseGestureOutput(again, dragging = true)
            }
            hold = Hold(side, button, nowMs, startTarget)
            if (button == 3) {
                val sample = samples.getValue(side)
                scrollOrigin = sample.position?.copyOf()
                scrollPrevious = scrollOrigin
                scrollAt = nowMs
                scrollRight = sample.right.copyOf()
                scrollUp = sample.up.copyOf()
            }
            return MouseGestureOutput(startTarget)
        }
        return MouseGestureOutput(target)
    }
}
