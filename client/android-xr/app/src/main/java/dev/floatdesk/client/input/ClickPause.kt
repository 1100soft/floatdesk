// The short rest of the pointer after a click, so that a second or third click hits the same point.
package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.distance
import kotlin.math.hypot

/**
 * How far the aim must move before a second pinch that is held for long becomes a drag, in radians
 * as seen from the hand.
 */
private const val DragReach = .045f

/**
 * Keeps the pointer on the point of the last click while the hand opens and closes for another one,
 * because that movement also moves the ray. Toolkits end a double click when the pointer moves by a
 * few pixels in between. For [RepeatClickMs] after the click, and again from the start of the next
 * pinch, no movement of the hand counts, however large.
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

    /** The point to rest on while no pinch is held, or null. It has to be shown still. */
    fun resting(now: Long, surface: (PointerTarget) -> MouseAimSurface?): PointerTarget? {
        val stays = now - since <= RepeatClickMs && clicked?.let(surface) != null
        if (!stays) clicked = null
        return clicked
    }

    /** Whether a pinch holds the clicked point again and has not become a drag. */
    fun restsOn(held: PointerTarget): Boolean = clicked === held

    /**
     * Whether that pinch goes on resting although it is held for longer than [RepeatClickMs]. Its
     * aim moved over the image [from] one place [to] another since then.
     */
    fun holds(
        from: Pair<Float, Float>,
        to: Pair<Float, Float>,
        ray: HandRay,
        surface: MouseAimSurface,
    ): Boolean {
        val moved =
            hypot(
                (to.first - from.first) * surface.width,
                (to.second - from.second) * surface.height,
            )
        val stays = moved <= distance(ray.origin, surface.pose.position) * DragReach
        if (!stays) clicked = null
        return stays
    }
}

/** The place of a contact on the image of its pane or desktop, from 0 to 1. */
internal fun imagePlace(target: PointerTarget): Pair<Float, Float> =
    target.paneUv ?: (target.u to target.v)
