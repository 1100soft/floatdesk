package dev.floatdesk.client

import kotlin.math.hypot

internal data class FingerPinch(
    val indexMetres: Float,
    val middleMetres: Float,
    val position: FloatArray? = null,
    val right: FloatArray = floatArrayOf(1f, 0f, 0f),
    val up: FloatArray = floatArrayOf(0f, 1f, 0f),
)

internal data class TouchpadFrame(val fingers: Int, val x: Float, val y: Float)

internal data class MouseClick(val target: PointerTarget, val button: Int)

internal data class MouseGestureOutput(
    val target: PointerTarget?,
    val dragging: Boolean = false,
    val click: MouseClick? = null,
    val scroll: TouchpadFrame? = null,
)

// Thresholds describe tracked joint separation, not a physical skin gap.
internal fun mouseIndexContactMetres(side: String) = PinchThresholds.Default.indexMetres(side)

internal fun indexPinchClosed(side: String, separationMetres: Float) =
    PinchThresholds.Default.indexClosed(side, separationMetres)

internal fun mouseMiddleContactMetres(side: String) = PinchThresholds.Default.middleMetres(side)

internal fun lockedMouseContact(held: PointerTarget?, candidate: PointerTarget?): PointerTarget? =
    candidate?.takeIf {
        held != null && it.spaceKey == held.spaceKey && it.monitor == held.monitor
    }

/** An anchored hold follows wrist displacement in the same coordinate frame as its press. */
internal fun heldWristContact(
    contact: FloatArray,
    start: FloatArray,
    wrist: FloatArray,
    gain: Float,
): FloatArray = FloatArray(3) { contact[it] + (wrist[it] - start[it]) * gain }

/** Raw finger gestures are independent of which hand supplies the aiming ray. */
internal class MouseGestures(
    private val thresholds: () -> PinchThresholds = { PinchThresholds.Default },
    private val diagnostic: (String) -> Unit = {},
) {
    private data class Hold(
        val side: String,
        val button: Int,
        val began: Long,
        val target: PointerTarget,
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

    fun update(
        nowMs: Long,
        enabled: Boolean,
        blocked: Boolean,
        samples: Map<String, FingerPinch>,
        target: PointerTarget?,
        aimSamples: Map<String, FingerPinch> = samples,
    ): MouseGestureOutput {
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
        if (!enabled || blocked) {
            val release = if (dragging) dragTarget else null
            lastTarget = null
            hold?.let {
                diagnostic("mouse gesture cancelled side=${it.side} reason=disabled-or-blocked")
            }
            hold = null
            dragging = false
            armed.clear()
            lastClick = null
            if (enabled) armOpenContacts(samples.keys)
            return MouseGestureOutput(release, scroll = endScroll())
        }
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
        var current = hold
        if (current != null) {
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
            if (closed) {
                val sample = samples.getValue(current.side)
                if (
                    current.button == 3 &&
                        !scrolling &&
                        sample.position != null &&
                        scrollOrigin != null
                ) {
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
                if (scrolling) {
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
            diagnostic(
                "mouse gesture released side=${current.side} button=${current.button} heldMs=${nowMs-current.began} scrolling=$scrolling dragging=$dragging"
            )
            hold = null
            if (scrolling) return MouseGestureOutput(current.target, scroll = endScroll())
            if (dragging) {
                dragging = false
                return MouseGestureOutput(dragTarget ?: current.target)
            }
            // A sampled contact followed by release is a click, even within one frame.
            var clicked = current.target
            val previous = lastClick
            if (
                current.button == 1 &&
                    previous?.button == 1 &&
                    nowMs - lastClickAt <= 400 &&
                    previous.target.monitor == clicked.monitor &&
                    hypot(previous.target.u - clicked.u, previous.target.v - clicked.v) < .015f
            )
                clicked = previous.target
            val click = MouseClick(clicked, current.button)
            lastClick = click
            lastClickAt = nowMs
            return MouseGestureOutput(clicked, click = click)
        }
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
            diagnostic("mouse gesture started side=$side button=$button")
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

/** Preserve brief contacts while the UI thread is submitting scene updates. */
internal class PinchFrameBuffer {
    data class Frame(
        val at: Long,
        val samples: Map<String, FingerPinch>,
        val sources: Map<String, String> = emptyMap(),
    )

    data class Drain(val frames: List<Frame>, val overwritten: Int, val stale: Int)

    private val frames = java.util.ArrayDeque<Frame>()
    private val latest = mutableMapOf<String, FingerPinch>()
    private val latestSources = mutableMapOf<String, String>()
    private var overwritten = 0

    @Synchronized
    fun offerHand(side: String, sample: FingerPinch?, at: Long, source: String = "unknown") {
        if (sample == null) latest.remove(side) else latest[side] = sample
        latestSources[side] = source
        enqueue(at, latest.toMap(), latestSources.toMap())
    }

    @Synchronized
    fun push(
        at: Long,
        samples: Map<String, FingerPinch>,
        sources: Map<String, String> = emptyMap(),
    ) {
        latest.clear()
        latest.putAll(samples)
        latestSources.clear()
        latestSources.putAll(sources)
        enqueue(at, samples, latestSources.toMap())
    }

    private fun enqueue(at: Long, samples: Map<String, FingerPinch>, sources: Map<String, String>) {
        if (frames.size >= 64) {
            frames.removeFirst()
            overwritten++
        }
        frames.addLast(Frame(at, samples, sources))
    }

    @Synchronized
    fun drainWithStats(now: Long): Drain {
        val result = frames.toList()
        frames.clear()
        // Cancel stale input, but retain fresh edges captured during the same UI stall.
        // Previously one old frame discarded the entire batch, including recent quick taps.
        val fresh = result.dropWhile { now - it.at > 120 }
        val cancel =
            if (fresh.size != result.size) listOf(Frame(fresh.firstOrNull()?.at ?: now, emptyMap()))
            else emptyList()
        val dropped = overwritten
        overwritten = 0
        return Drain(cancel + fresh, dropped, result.size - fresh.size)
    }

    @Synchronized fun drain(now: Long): List<Frame> = drainWithStats(now).frames
}
