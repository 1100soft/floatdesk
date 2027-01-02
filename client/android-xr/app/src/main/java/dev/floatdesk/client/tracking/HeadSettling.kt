// Tells when the head has come to rest after a start or a wake.
package dev.floatdesk.client.tracking

import dev.floatdesk.client.geometry.distance
import kotlin.math.abs
import kotlin.math.acos

/** How long the head must stay within the two distances below to be at rest, in milliseconds. */
private const val RestMs = 500L

/** The longest time that the layout waits for a head that does not rest, in milliseconds. */
private const val LimitMs = 2_500L

private const val RestDistanceM = .03f

/** About 3 degrees, in radians. */
private const val RestAngle = .052f

/**
 * A layout that is seated at one head pose of a wearer who still puts the headset on, or looks up,
 * ends up beside or below the view. So it goes along with the head until the head rests.
 */
internal class HeadSettling {
    private var startedAt: Long? = null
    private var position: FloatArray? = null
    private var rotation: FloatArray? = null
    private var restingSince = 0L

    val active
        get() = startedAt != null

    fun begin(now: Long) {
        startedAt = now
        position = null
        rotation = null
    }

    fun end() {
        startedAt = null
    }

    /**
     * Take the head of this frame, or null while it is not reliable. Ends, and returns why, when
     * the head rests or the time is over. Otherwise returns null.
     */
    fun update(now: Long, p: FloatArray?, q: FloatArray?, unitsPerMeter: Float): String? {
        val started = startedAt ?: return null
        if (p != null && q != null && !near(p, q, unitsPerMeter)) {
            position = p.copyOf()
            rotation = q.copyOf()
            restingSince = now
        }
        val end =
            when {
                p != null && q != null && now - restingSince >= RestMs -> "rest"
                now - started >= LimitMs -> "limit"
                else -> return null
            }
        end()
        return end
    }

    private fun near(p: FloatArray, q: FloatArray, unitsPerMeter: Float): Boolean {
        val from = position ?: return false
        val turned = rotation ?: return false
        val cosine = abs((0..3).sumOf { (q[it] * turned[it]).toDouble() }).coerceAtMost(1.0)
        return distance(p, from) <= RestDistanceM * unitsPerMeter && 2 * acos(cosine) <= RestAngle
    }
}
