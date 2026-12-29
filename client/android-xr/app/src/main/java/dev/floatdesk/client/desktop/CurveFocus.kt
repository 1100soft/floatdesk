package dev.floatdesk.client.desktop

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.sphericalViewFocus
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.workspace.MonitorPlacement
import kotlin.math.abs

/** Shortest time in milliseconds between two moves of the focus. */
private const val FOCUS_INTERVAL_MS = 50

/** Share of the remaining distance that the focus moves toward the view direction each time. */
private const val FOCUS_APPROACH = .35f

/**
 * What the wearer looks at, for choosing the focus. [eye] and [viewDirection] are in desk space, in
 * scene units. [viewFocus] is a gaze target in image coordinates that has been filtered already; it
 * wins over the direction.
 */
internal class DesktopGaze(
    val eye: FloatArray?,
    val viewDirection: FloatArray?,
    val viewFocus: FloatArray?,
) {
    /** Whether there is anything to look at. */
    val known
        get() = viewFocus != null || eye != null && viewDirection != null
}

/**
 * The point of the desktop around which its curve is centered.
 *
 * It follows the wearer's view. The view is measured on a [reference] sphere that depends only on
 * the viewer and the desktop, never on the focus, so the curve's own deformation cannot feed back
 * into it. Points are monitor-local, in scene units, on the flat image.
 */
internal class CurveFocus {
    private var point: FloatArray? = null
    private var movedAt = 0L

    /** The sphere on which gaze is measured, or null before the first curve. */
    var reference: MonitorMesh? = null
        private set

    /** Forget the focus, but keep the sphere for the next curve. */
    fun clear() {
        point = null
    }

    fun reset() {
        point = null
        reference = null
        movedAt = 0L
    }

    /**
     * Rebuild the reference sphere if the desktop or the viewer changed. [viewer] and [center], the
     * flat point on the sphere, are monitor-local. A resize keeps the focus on the same pixel.
     */
    fun follow(placement: MonitorPlacement, viewer: FloatArray, center: FloatArray) {
        val width = placement.physicalWidthM
        val height = placement.physicalHeightM
        val prior = reference
        if (
            prior != null &&
                prior.width == width &&
                prior.height == height &&
                prior.center.contentEquals(center) &&
                viewer.indices.none { abs(viewer[it] - prior.eye[it]) > .01f }
        )
            return
        val sameAnchor =
            prior != null &&
                abs(prior.center[0] / prior.width - center[0] / width) < .000001f &&
                abs(prior.center[1] / prior.height - center[1] / height) < .000001f
        val old = point
        point =
            if (sameAnchor && old != null)
                floatArrayOf(old[0] * width / prior.width, old[1] * height / prior.height)
            else center.copyOf(2)
        reference = MonitorMesh(width, height, viewer, focus = center.copyOf(2), center = center)
    }

    /** Move toward what the wearer looks at. [follow] must have been called for this [viewer]. */
    fun move(gaze: DesktopGaze, placement: MonitorPlacement, viewer: FloatArray, now: Long) {
        val sphere = checkNotNull(reference)
        val target = gaze.viewFocus
        if (target != null && target.size == 2 && target.all { it.isFinite() }) {
            // The shared gaze target was already filtered against the stable reference sphere.
            point =
                sphere.onImage(
                    (target[0] - .5f) * placement.physicalWidthM,
                    (.5f - target[1]) * placement.physicalHeightM,
                )
        } else if (gaze.eye != null && gaze.viewDirection != null) {
            val endpoint =
                viewerInMonitor(
                    FloatArray(3) { gaze.eye[it] + gaze.viewDirection[it] },
                    placement.pose.position,
                    placement.pose.rotation,
                )
            sphericalViewFocus(sphere, FloatArray(3) { endpoint[it] - viewer[it] })?.let { desired
                ->
                val next = sphere.onImage(desired[0], desired[1])
                val old = point
                point =
                    if (old == null) next
                    else FloatArray(2) { old[it] + FOCUS_APPROACH * (next[it] - old[it]) }
            }
        }
        movedAt = now
    }

    /** Whether enough time has passed at [now], in uptime milliseconds, for another [move]. */
    fun mayMove(now: Long) = now - movedAt >= FOCUS_INTERVAL_MS

    /** The focus to use for the next mesh, or [center] before there is one. */
    fun selected(center: FloatArray): FloatArray {
        val sphere = checkNotNull(reference)
        return point?.let { sphere.onImage(it[0], it[1]) } ?: center.copyOf(2)
    }

    private fun MonitorMesh.onImage(x: Float, y: Float) =
        floatArrayOf(
            x.coerceIn(-width * .5f, width * .5f),
            y.coerceIn(-height * .5f, height * .5f),
        )
}
