// The check that a hand is meant for what the wearer looks at. Hand Mouse, the view gestures, Aim
// to magnify, the marks of the window menus, the palm menu and the fist share it.
package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.wideDot
import kotlin.math.acos

/**
 * How long a contact counts as looked at after gaze has left it, in milliseconds. The eyes often
 * move on just before the fingers close, and blink while they do.
 */
private const val GazeMemoryMs = 300L

/**
 * Where the wearer looks in one frame, in desk space. [eyeRays] are origins and directions, and are
 * empty while the eyes are closed or not tracked. [head] and [headDirection] then stand in for
 * them, with [viewHalfAngle], half the width of the view in radians.
 */
internal class GazeView(
    val eyeRays: List<Pair<FloatArray, FloatArray>>,
    val head: FloatArray?,
    val headDirection: FloatArray?,
    val viewHalfAngle: Float,
)

/**
 * Remembers for each aiming contact whether the wearer has just looked near it.
 *
 * The check is meant to stop hands that clearly aim outside the view, not to select a target. It
 * therefore errs toward allowing: the better eye counts, a glance is remembered, the whole view is
 * enough while the eyes are not tracked, and a contact that could not be measured is allowed.
 */
internal class GazeCheck {
    private class Reading(var seenAt: Long, var insideAt: Long?, var degrees: Float)

    private val readings = mutableMapOf<String, Reading>()

    /** Measure the [contacts] of this frame, which are points in desk space by a stable name. */
    fun update(
        nowMs: Long,
        contacts: Map<String, FloatArray>,
        view: GazeView,
        settings: ViewGestureSettings,
    ) {
        readings.values.removeAll { nowMs - it.seenAt > GazeMemoryMs }
        for ((name, contact) in contacts) {
            val byEyes =
                view.eyeRays.mapNotNull { (origin, direction) ->
                    angleTo(contact, origin, direction)
                }
            val angle =
                byEyes.minOrNull()
                    ?: angleTo(
                        contact,
                        view.head ?: continue,
                        view.headDirection ?: continue,
                    )
                    ?: continue
            val limit = Math.toRadians(settings.gazeCheckDegrees.toDouble()).toFloat()
            val allowed = if (byEyes.isEmpty()) maxOf(limit, view.viewHalfAngle) else limit
            val reading = readings.getOrPut(name) { Reading(nowMs, null, 0f) }
            reading.seenAt = nowMs
            reading.degrees = Math.toDegrees(angle.toDouble()).toFloat()
            if (angle <= allowed) reading.insideAt = nowMs
        }
    }

    /** Whether something may start with this contact now. Always, if the check is not [on]. */
    fun allows(name: String, nowMs: Long, on: Boolean): Boolean {
        if (!on) return true
        val reading = readings[name]?.takeIf { nowMs - it.seenAt <= GazeMemoryMs } ?: return true
        return reading.insideAt?.let { nowMs - it <= GazeMemoryMs } == true
    }

    /** The latest angle between gaze and contact in degrees, for the log. */
    fun degrees(name: String): Float? = readings[name]?.degrees

    private fun angleTo(point: FloatArray, from: FloatArray, direction: FloatArray): Float? =
        acos(wideDot(normalize3(subtract(point, from)), normalize3(direction)).coerceIn(-1f, 1f))
            .takeIf { it.isFinite() }
}
