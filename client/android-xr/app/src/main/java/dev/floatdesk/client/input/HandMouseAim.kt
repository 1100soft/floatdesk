package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.surfaceRayFlat
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.magnifierContentUv
import dev.floatdesk.client.workspace.Pose

/** The presented surface the mouse is on. [window] is set for a pane and null for a desktop. */
internal data class MouseAimSurface(
    val pose: Pose,
    val width: Float,
    val height: Float,
    val mesh: MonitorMesh?,
    val window: MagnifiedWindow? = null,
)

/**
 * Where the mouse points. [contact] is the same point in the space of the workspace root and [path]
 * names the rule that chose it, for the log.
 */
internal data class MouseAimResult(
    val target: PointerTarget?,
    val contact: FloatArray? = null,
    val path: String = "hover",
)

/**
 * The system reports its own pinch up to this many ms before or after the joints show it. Until
 * then the ray still moves with the closing fingers.
 */
private const val LandingMs = 120L

/**
 * Chooses the hand that moves the mouse and the point it aims at.
 *
 * The native ray aims all the time. Before a pinch its hover contact counts. During a pinch the
 * pressed point follows the movement of the ray over the surface where the pinch began, whatever
 * else comes in between. Each axis stops at the edge by itself. Large steps are spread over several
 * frames, also after the release.
 */
internal class HandMouseAim {
    private var releasedAt: Long? = null
    private var releasedTarget: PointerTarget? = null
    private var accepted: PointerTarget? = null
    private var acceptedAt = 0L
    private var activeHold: PointerTarget? = null
    private var heldAt = 0L

    /** The image point under the ray when the pinch had landed, or null until then. */
    private var grip: Pair<Float, Float>? = null

    /** The button was released at [target]. The next hover starts from there. */
    fun releaseDrag(now: Long, target: PointerTarget? = null) {
        releasedAt = now
        releasedTarget = target
        acceptedAt = now
    }

    var side: String? = null
        private set

    /**
     * The point for this frame. [held] is where the button was pressed, while [engaged]. [hands]
     * are the hover contacts by side, and [ray] gives the recent native ray of a hand.
     */
    fun resolve(
        enabled: Boolean,
        engaged: Boolean,
        mode: PointerMode,
        held: PointerTarget?,
        hands: Map<String, PointerTarget>,
        now: Long,
        ray: (String) -> HandRay?,
        surface: (PointerTarget) -> MouseAimSurface?,
        worldContact: (String, PointerTarget) -> FloatArray?,
        eventTime: (String?, PointerTarget?) -> Long?,
        magnifiedTarget: (Pair<Float, Float>, Long?, String) -> PointerTarget?,
    ): MouseAimResult {
        if (!enabled) {
            releasedAt = null
            releasedTarget = null
            activeHold = null
            accepted = null
            return MouseAimResult(null)
        }
        fun uv(target: PointerTarget) = target.paneUv ?: (target.u to target.v)
        fun bounded(previous: PointerTarget, next: PointerTarget): PointerTarget {
            val from = uv(previous)
            val to = uv(next)
            val fraction = dragStepFraction(from, to, now - acceptedAt)
            if (fraction >= 1f) return next
            if (fraction <= 0f) return previous
            val u = from.first + (to.first - from.first) * fraction
            val v = from.second + (to.second - from.second) * fraction
            val active = surface(next) ?: return previous
            val window = active.window
            return if (window != null) magnifiedTarget(u to v, window.id, next.spaceKey) ?: previous
            else
                next.copy(
                    u = u,
                    v = v,
                    local =
                        pointerSurfacePoint(
                            next.copy(u = u, v = v),
                            active.width,
                            active.height,
                            active.mesh,
                        ),
                )
        }
        if (!engaged) {
            activeHold = null
            accepted = null
            val release = releasedAt
            val selected =
                hands.entries
                    .takeIf { mode == PointerMode.HAND }
                    ?.filter { (hand, target) ->
                        release == null || hand != side || (eventTime(hand, target) ?: 0L) > release
                    }
                    ?.maxByOrNull { (side, target) -> eventTime(side, target) ?: 0L }
                    ?: return MouseAimResult(null)
            val previous = releasedTarget
            if (release != null && previous != null) acceptedAt = now
            val target =
                if (
                    previous != null &&
                        selected.key == side &&
                        lockedMouseContact(previous, selected.value) != null
                )
                    bounded(previous, selected.value)
                else selected.value
            val transitioning = target !== selected.value
            releasedTarget = target.takeIf { transitioning }
            acceptedAt = now
            releasedAt = null
            side = selected.key
            val contact = worldContact(selected.key, target)
            return MouseAimResult(
                target,
                if (transitioning) contact else null,
                if (transitioning) "release" else "hover",
            )
        }
        if (held == null) return MouseAimResult(null)
        if (activeHold !== held) {
            activeHold = held
            accepted = held
            acceptedAt = now
            heldAt = now
            grip = null
            releasedAt = null
            releasedTarget = null
        }
        fun accept(candidate: PointerTarget, path: String): MouseAimResult {
            val target = bounded(accepted ?: held, candidate)
            accepted = target
            acceptedAt = now
            return MouseAimResult(target, side?.let { worldContact(it, target) }, path)
        }
        // Without a ray or a surface the last point stays, and the drag goes on from there.
        val hand = side?.let(ray) ?: return MouseAimResult(null, path = "ray")
        val active = surface(held) ?: return MouseAimResult(null, path = "ray")
        val landed =
            now - heldAt >= LandingMs || hand.pressedAt?.let { heldAt - it <= LandingMs } == true
        if (grip == null && !landed) return accept(held, "press")
        val at = imagePoint(hand, active) ?: return MouseAimResult(null, path = "ray")
        val from = grip ?: at.also { grip = it }
        val start = uv(held)
        val u = (start.first + (at.first - from.first)).coerceIn(0f, 1f)
        val v = (start.second + (at.second - from.second)).coerceIn(0f, 1f)
        val window = active.window
        val target =
            if (window != null) magnifiedTarget(u to v, window.id, held.spaceKey)
            else {
                val moved = held.copy(u = u, v = v)
                moved.copy(
                    local = pointerSurfacePoint(moved, active.width, active.height, active.mesh)
                )
            }
        return if (target != null) accept(target, "ray") else MouseAimResult(null, path = "ray")
    }

    /** Where the ray aims on the image from 0 to 1, or beyond that outside its edges. */
    private fun imagePoint(ray: HandRay, surface: MouseAimSurface): Pair<Float, Float>? {
        val flat =
            surfaceRayFlat(
                ray.origin to ray.direction,
                surface.pose,
                surface.width,
                surface.height,
                surface.mesh,
            ) ?: return null
        val uv = flat[0] / surface.width + .5f to .5f - flat[1] / surface.height
        return surface.window?.let { magnifierContentUv(it, uv) } ?: uv
    }
}
