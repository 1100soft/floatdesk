package dev.floatdesk.client.manipulation

import dev.floatdesk.client.input.HandRays

/** Shortest time between two corner handle creations. */
private const val CORNER_ALLOCATION_INTERVAL_MS = 120L

/**
 * What the hands are doing in the current frame, shared by everything that can be grabbed.
 *
 * The hand tracking loop writes it and the panes, desktops and gestures read it, all on the main
 * thread. It is a plain class on purpose: it changes every frame, so it must not cause
 * recomposition, and it knows nothing about submitted surfaces.
 */
internal class GrabTracking {
    /**
     * Tracked points in the space of the workspace root, in scene units. `LEFT` and `RIGHT` are the
     * pinch points of the hands, `HEAD` is the reference head pose and `VIEWER` the point between
     * the eyes. `VIEW_DIRECTION` is a unit vector instead of a point. An entry that was not tracked
     * in this frame is absent.
     */
    val points = mutableMapOf<String, FloatArray>()

    /** The sides whose pinch is confirmed by the hand joints. */
    val pinched = mutableSetOf<String>()

    /** The aiming rays that the system reports with its pointer events. */
    val rays = HandRays()

    /** Guides of held panes, by pane key. The desktops publish theirs separately. */
    val paneGuides = mutableMapOf<String, GrabGuide>()

    /**
     * Distance from the viewer to the first desktop, in scene units, that panes and guides have to
     * stay in front of. Null when it is unknown.
     */
    var desktopSphereRadius: Float? = null

    /** True while a hand holds a mouse button or drags a window. */
    var pointerHeld = false

    /** True while a hand pans or zooms the view. */
    var viewHeld = false

    /** Scene units per physical meter. */
    var unitsPerMeter = 1f

    /** Time of the current frame, from `SystemClock.uptimeMillis`. */
    var nowMs = 0L

    private var nextCornerAllocation = 0L

    /** Spreads the creation of native corner handles over several frames. */
    fun tryCornerAllocation(now: Long): Boolean {
        if (now < nextCornerAllocation) return false
        nextCornerAllocation = now + CORNER_ALLOCATION_INTERVAL_MS
        return true
    }
}
