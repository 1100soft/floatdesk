// The short rest of the pointer after a click, so that a second or third click hits the same point.
package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.distance
import kotlin.math.hypot

/** How far the aim may wander from the clicked point, in radians as seen from the hand. */
private const val PauseReach = .045f

/**
 * Keeps the pointer on the point of the last click while the hand opens and closes for another one,
 * because that movement also moves the ray. Toolkits end a double click when the pointer moves by a
 * few pixels in between. A clear movement ends the rest at once, so the pointer never feels stuck.
 */
internal class ClickPause {
    private var clicked: PointerTarget? = null
    private var since = 0L

    fun begin(now: Long, target: PointerTarget) {
        clicked = target
        since = now
    }

    fun clear() {
        clicked = null
    }

    /**
     * The point to rest on while no pinch is held, or null. [contact] is where the hand hovers now,
     * or null while the system reports nothing.
     */
    fun resting(
        now: Long,
        contact: PointerTarget?,
        ray: HandRay?,
        surface: (PointerTarget) -> MouseAimSurface?,
    ): PointerTarget? {
        val rest = clicked ?: return null
        val on = surface(rest)
        val stays =
            now - since <= RepeatClickMs &&
                on != null &&
                (contact == null ||
                    lockedMouseContact(rest, contact) != null &&
                        near(on, imagePlace(rest), imagePlace(contact), ray))
        if (!stays) clicked = null
        return rest.takeIf { stays }
    }

    /** Whether a pinch holds the clicked point again and has not left it yet. */
    fun restsOn(held: PointerTarget): Boolean = clicked === held

    /**
     * Whether that pinch goes on resting. Its aim moved over the image [from] one place [to]
     * another. Once it has left, the pinch drags.
     */
    fun holds(
        from: Pair<Float, Float>,
        to: Pair<Float, Float>,
        ray: HandRay,
        surface: MouseAimSurface,
    ): Boolean {
        val stays = near(surface, from, to, ray)
        if (!stays) clicked = null
        return stays
    }

    private fun near(
        surface: MouseAimSurface,
        from: Pair<Float, Float>,
        to: Pair<Float, Float>,
        ray: HandRay?,
    ): Boolean {
        val range = distance((ray ?: return true).origin, surface.pose.position)
        val moved =
            hypot(
                (to.first - from.first) * surface.width,
                (to.second - from.second) * surface.height,
            )
        return moved <= range * PauseReach
    }
}

/** The place of a contact on the image of its pane or desktop, from 0 to 1. */
internal fun imagePlace(target: PointerTarget): Pair<Float, Float> =
    target.paneUv ?: (target.u to target.v)
