package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.quaternionBetween
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.workspace.Pose
import kotlin.math.sqrt

/** One-handed placement changes direction on the object's configured radial layer. */
internal fun oneHandLayerPosition(
    position: FloatArray,
    viewer: Pose,
    depthM: Float,
    units: Float,
): FloatArray {
    val ray = subtract(position, viewer.position)
    val range = distance(position, viewer.position)
    if (!range.isFinite() || range < .0001f) return position
    return FloatArray(3) { viewer.position[it] + ray[it] * (depthM * units / range) }
}

/**
 * Move a pane to the direction of [position], at its current distance from [origin]. The origin is
 * the seat of a saved layout, or the viewer.
 */
internal fun angularMagnifierPlacement(
    window: MagnifiedWindow,
    viewer: Pose,
    units: Float,
    position: FloatArray,
    updateMesh: Boolean = true,
    origin: Pose = viewer,
): MagnifiedWindow {
    val depth = distance(window.pose.position, origin.position) / units.coerceAtLeast(.0001f)
    val atLayer = oneHandLayerPosition(position, origin, depth, units)
    val rotation =
        facingMagnifierRotation(atLayer, origin, window.desktopRotation ?: origin.rotation)
    val next =
        window.copy(
            pose = Pose(atLayer, rotation),
            requestedPosition = atLayer,
            layerDistanceM = depth,
        )
    return if (window.fixed || window.freePose)
        magnifierFrame(next, window, viewer, units, updateMesh)
    else magnifierGeometry(next, viewer, units, atLayer, updateMesh)
}

/**
 * Hand motion across the line of sight. Amplified motion along it would carry a held point through
 * the viewer.
 */
internal fun lateralHandDelta(delta: FloatArray, sight: FloatArray): FloatArray {
    val along = (0..2).sumOf { (delta[it] * sight[it]).toDouble() }.toFloat()
    return FloatArray(3) { delta[it] - sight[it] * along }
}

/** Movement that turns a pinch into a drag, in metres at the hand or on the magnifier layer. */
private const val DragStartM = .008f

/**
 * Turns the rays or hand positions of one captured pinch into positions for the dragged pane,
 * without a platform `MovableComponent`. The pane rotates around the viewer and keeps its distance.
 * All positions are in desk space.
 */
internal class MagnifierRayDrag {
    private var start: MagnifiedWindow? = null
    private var from = floatArrayOf()
    private var offset = floatArrayOf()
    private var rayDistance = 0f
    private var dragging = false
    private var handStart: FloatArray? = null
    private var contactStart = floatArrayOf()

    /** How much farther the pane is than the hand. Hand movement is scaled by it. */
    var gain = 1f
        private set

    fun clear() {
        start = null
        handStart = null
        dragging = false
    }

    /**
     * Start at [contact], the point held on the pane. With a [hand] position the pane follows the
     * hand, otherwise it follows the ray.
     */
    fun begin(
        window: MagnifiedWindow,
        viewer: Pose,
        origin: FloatArray,
        direction: FloatArray,
        contact: FloatArray,
        hand: FloatArray? = null,
    ) {
        start = window
        dragging = false
        offset = FloatArray(3) { window.pose.position[it] - viewer.position[it] }
        val d = normalize3(direction)
        rayDistance =
            (0..2)
                .sumOf { ((contact[it] - origin[it]) * d[it]).toDouble() }
                .toFloat()
                .coerceAtLeast(.001f)
        // Establish identity from the captured ray itself. Native hit positions and ray origins
        // can have different offsets/scales; comparing a hit-based DOWN with a ray-based MOVE
        // turns a stationary pinch into an immediate drag.
        from = normalize3(FloatArray(3) { origin[it] + d[it] * rayDistance - viewer.position[it] })
        handStart = null
        gain = 1f
        if (hand != null && hand.all { it.isFinite() }) {
            val handRange =
                sqrt(
                        (0..2).sumOf {
                            val x = hand[it] - viewer.position[it]
                            (x * x).toDouble()
                        }
                    )
                    .toFloat()
            val targetRange =
                sqrt(
                        (0..2).sumOf {
                            val x = contact[it] - viewer.position[it]
                            (x * x).toDouble()
                        }
                    )
                    .toFloat()
            if (handRange > .00001f && targetRange > .00001f) {
                handStart = hand.copyOf()
                contactStart = contact.copyOf()
                gain = targetRange / handRange
                from = normalize3(FloatArray(3) { contact[it] - viewer.position[it] })
            }
        }
    }

    /** The pane's new position for a ray, or null until the ray has moved far enough. */
    fun move(viewer: Pose, origin: FloatArray, direction: FloatArray): FloatArray? {
        if (start == null) return null
        val d = normalize3(direction)
        val to =
            normalize3(FloatArray(3) { origin[it] + d[it] * rayDistance - viewer.position[it] })
        return rotateTo(viewer, to)
    }

    /** The pane's new position for a hand, or null until the hand has moved far enough. */
    fun moveHand(viewer: Pose, hand: FloatArray): FloatArray? {
        val window = start ?: return null
        val first = handStart ?: return null
        if (!hand.all { it.isFinite() }) return null
        val delta = FloatArray(3) { hand[it] - first[it] }
        val movement = sqrt(delta.sumOf { (it * it).toDouble() }).toFloat()
        // Intent is measured at the hand, so increased gain cannot turn pinch jitter into a drag.
        if (!dragging && movement < DragStartM * window.units) return null
        dragging = true
        val lateral = lateralHandDelta(delta, from)
        val to =
            normalize3(
                FloatArray(3) { contactStart[it] + lateral[it] * gain - viewer.position[it] }
            )
        return rotateTo(viewer, to)
    }

    private fun rotateTo(viewer: Pose, to: FloatArray): FloatArray? {
        val window = start ?: return null
        val dot = (0..2).sumOf { (from[it] * to[it]).toDouble() }.toFloat().coerceIn(-1f, 1f)
        if (!dragging && sqrt(maxOf(0f, 2f - 2f * dot)) * MagnifierDistanceM < DragStartM)
            return null
        dragging = true
        val q = quaternionBetween(from, to)
        val moved = rotateVector(q, offset[0], offset[1], offset[2])
        return FloatArray(3) { viewer.position[it] + moved[it] }
            .takeIf { it.all { v -> v.isFinite() } && window.units > 0f }
    }
}
