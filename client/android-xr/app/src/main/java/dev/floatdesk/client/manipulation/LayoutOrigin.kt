package dev.floatdesk.client.manipulation

import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.dot
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.pane.facingMagnifierRotation
import dev.floatdesk.client.pane.lateralHandDelta
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.surface.dot
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.levelOriginRotation

/**
 * Where the marker of the layout origin and its axes are drawn, in the space of the workspace root.
 *
 * [near] and [far] lie on the line from the [viewer] to the origin, on the nearest and the farthest
 * layer of the workspace. [nearRange] and [farRange] are their distances from the viewer.
 */
internal data class LayoutOriginGuide(
    val viewer: Pose,
    val rotation: FloatArray,
    val near: FloatArray,
    val far: FloatArray,
    val nearRange: Float,
    val farRange: Float,
    val spherical: Boolean,
) {
    val gripRadius
        get() = nearRange * .022f

    /** Preserve all view angles while pulling the visible guides inside the desktop layer. */
    fun foreground(desktopRange: Float?, units: Float): LayoutOriginGuide {
        if (desktopRange == null) return this
        val outerRange = farRange * (if (spherical) 1.03f else 2.03f)
        val factor = ((desktopRange - .018f * units) / outerRange).coerceIn(.05f, 1f)
        if (factor == 1f) return this
        fun scale(point: FloatArray) =
            FloatArray(3) { viewer.position[it] + (point[it] - viewer.position[it]) * factor }
        return copy(
            near = scale(near),
            far = scale(far),
            nearRange = nearRange * factor,
            farRange = farRange * factor,
        )
    }
}

/**
 * The guide for [origin] with layers at the distances [near] and [far] from the [viewer]. Null when
 * the origin is at the viewer or, for flat layers, too far to the side to meet them.
 */
internal fun layoutOriginGuide(
    origin: Pose,
    viewer: Pose,
    near: Float,
    far: Float,
    spherical: Boolean,
): LayoutOriginGuide? {
    val ray = subtract(origin.position, viewer.position)
    if (dot(ray, ray) < 1e-8f) return null
    val direction = normalize3(ray)
    val normal = if (spherical) direction else rotateVector(origin.rotation, 0f, 0f, -1f)
    val alignment = dot(direction, normal)
    if (alignment < .05f) return null
    val nearRange = near / alignment
    val farRange = far / alignment
    fun onRay(range: Float) = FloatArray(3) { viewer.position[it] + direction[it] * range }
    val rotation =
        if (spherical) facingMagnifierRotation(onRay(nearRange), viewer, origin.rotation)
        else origin.rotation
    return LayoutOriginGuide(
        viewer,
        rotation,
        onRay(nearRange),
        onRay(farRange),
        nearRange,
        farRange,
        spherical,
    )
}

/**
 * The grip is projected onto the near layer. Move the actual origin at its original hand-to-eye
 * gain.
 */
internal class LayoutOriginGrab {
    private data class Hold(
        val side: String,
        val time: Long,
        val origin: Pose,
        val hand: FloatArray,
        val gain: Float,
        val sight: FloatArray,
        val viewer: Pose,
        val seat: Pose,
    )

    private var hold: Hold? = null
    val active
        get() = hold != null

    val viewer
        get() = hold?.viewer

    /**
     * Hold the origin with one hand. [hand] and the poses are in scene units, [units] per meter.
     * The origin turns about the [viewer] and stays level for the saved [seat].
     */
    fun begin(
        side: String,
        now: Long,
        origin: Pose,
        viewer: Pose,
        seat: Pose,
        hand: FloatArray,
        units: Float,
    ) {
        if (active) return
        val range = distance(hand, viewer.position)
        val originRange = distance(origin.position, viewer.position)
        if (range < .05f * units || originRange < .0001f) return
        hold =
            Hold(
                side,
                now,
                origin,
                hand.copyOf(),
                originRange / range,
                normalize3(subtract(origin.position, viewer.position)),
                viewer,
                seat,
            )
    }

    /**
     * The origin moved by the hand at its original distance from the viewer, or null when it does
     * not move. An open hand ends the grab.
     */
    fun advance(hands: Map<String, FloatArray>, pinched: Set<String>, now: Long): Pose? {
        val start = hold ?: return null
        if (now - start.time >= 120 && start.side !in pinched) {
            clear()
            return null
        }
        val hand = hands[start.side] ?: return null
        val viewer = start.viewer
        val lateral = lateralHandDelta(subtract(hand, start.hand), start.sight)
        val displaced = FloatArray(3) { start.origin.position[it] + lateral[it] * start.gain }
        val ray = subtract(displaced, viewer.position)
        val range = distance(displaced, viewer.position)
        if (range < .0001f) return null
        val gain = distance(start.origin.position, viewer.position) / range
        val target = FloatArray(3) { viewer.position[it] + ray[it] * gain }
        if (!target.all(Float::isFinite)) return null
        return Pose(target, levelOriginRotation(target, start.seat))
    }

    /** End the grab if this side holds it. */
    fun end(side: String) {
        if (hold?.side == side) clear()
    }

    /** End the grab. */
    fun clear() {
        hold = null
    }
}
