package dev.floatdesk.client.pane

/** How long an opened pane may take to become visible before it is dismissed. */
private const val ReadyTimeoutMs = 4000L

/** How long gaze must stay away from an open pane before it is dismissed. */
private const val DepartureMs = 1000L

/**
 * Decides which window is enlarged in place, from gaze alone. Only valid, sustained gaze can switch
 * or dismiss it. A blink never starts a departure.
 *
 * All times are uptime milliseconds from the caller. After a pane becomes ready, it stays for
 * [travelMs], so that the eyes can travel to it.
 */
internal class WindowMagnification(
    private val dwellMs: Long = 600,
    private val travelMs: Long = 900,
) {
    var active: Long? = null
        private set

    private var candidate: Long? = null
    private var since = 0L
    private var entered = 0L

    // Zero means not yet ready, and gaze not away.
    private var readyAt = 0L
    private var departed = 0L

    fun dismiss(now: Long) {
        active = null
        candidate = null
        readyAt = 0
        departed = 0
    }

    /**
     * Advance to [now] and return the window to show.
     *
     * [target] is the window under gaze, and [inside] tells whether the wearer aims at the open
     * pane. [ready] is true once the open pane shows a frame. [hold] pauses switching and departure
     * during an interaction, and [retain] permits switching but not departure.
     */
    fun update(
        now: Long,
        enabled: Boolean,
        blocked: Boolean,
        target: Long?,
        inside: Boolean,
        ready: Boolean,
        hold: Boolean = false,
        validGaze: Boolean = true,
        retain: Boolean = false,
    ): Long? {
        if (!enabled || blocked) {
            dismiss(now)
            return null
        }
        if (active != null && !ready) {
            if (now - entered > ReadyTimeoutMs) dismiss(now)
            return active
        }
        if (active != null && readyAt == 0L) readyAt = now
        if (hold || !validGaze || active != null && now - readyAt < travelMs) {
            departed = 0
            candidate = null
            return active
        }
        if (active != null && inside && (target == null || target == active)) {
            departed = 0
            candidate = null
            return active
        }
        if (target != null && target != active) {
            if (candidate != target) {
                candidate = target
                since = now
            }
            if (now - since >= dwellMs) {
                active = target
                entered = now
                readyAt = 0
                departed = 0
                candidate = null
                return active
            }
        } else candidate = null
        if (active != null) {
            if (departed == 0L) departed = now
            if (!retain && now - departed >= DepartureMs) dismiss(now)
        }
        return active
    }
}
