package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.surfaceInputHit
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.magnifierContentPoint
import dev.floatdesk.client.surface.distance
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
 * Chooses the hand that moves the mouse and the point it aims at.
 *
 * Before a pinch the native hover contact counts. During a pinch the contact of the ray jumps, so
 * the point follows the movement of the wrist from an anchor instead. Large steps are spread over
 * several frames, also after the release.
 */
internal class HandMouseAim {
    private data class Anchor(
        val target: PointerTarget,
        val hand: FloatArray,
        val eye: FloatArray,
        val contact: FloatArray,
    )

    private var anchor: Anchor? = null
    private var anchorAt = 0L
    private var releasedAt: Long? = null
    private var releasedTarget: PointerTarget? = null
    private var accepted: PointerTarget? = null
    private var acceptedAt = 0L
    private var activeHold: PointerTarget? = null
    private var wristMissing = false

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
     * are the hover contacts by side, [eye] and [wrist] are in the space of the workspace root, and
     * [units] is scene units per meter.
     */
    fun resolve(
        enabled: Boolean,
        engaged: Boolean,
        mode: PointerMode,
        held: PointerTarget?,
        hands: Map<String, PointerTarget>,
        now: Long,
        units: Float,
        eye: FloatArray?,
        wrist: (String?) -> FloatArray?,
        surface: (PointerTarget) -> MouseAimSurface?,
        worldContact: (String, PointerTarget) -> FloatArray?,
        eventTime: (String?, PointerTarget?) -> Long?,
        magnifiedTarget: (Pair<Float, Float>, Long?, String) -> PointerTarget?,
    ): MouseAimResult {
        if (!enabled) {
            anchor = null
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
            if (now - anchorAt > 180L) anchor = null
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
            val hand = wrist(selected.key)
            side = selected.key
            val contact = worldContact(selected.key, target)
            if (hand != null && eye != null) {
                contact?.let {
                    anchor = Anchor(target, hand.copyOf(), eye.copyOf(), it)
                    anchorAt = now
                }
            }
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
            wristMissing = false
            releasedAt = null
            releasedTarget = null
            if (anchor?.target !== held) {
                val hand = wrist(side)
                val contact = side?.let { worldContact(it, held) }
                anchor =
                    if (hand != null && eye != null && contact != null)
                        Anchor(held, hand.copyOf(), eye.copyOf(), contact)
                    else null
            }
        }
        fun accept(candidate: PointerTarget, path: String): MouseAimResult {
            val target = bounded(accepted ?: held, candidate)
            accepted = target
            acceptedAt = now
            return MouseAimResult(target, side?.let { worldContact(it, target) }, path)
        }
        val locked = anchor?.takeIf { it.target === held }
        if (locked == null) {
            val native = lockedMouseContact(held, hands[side])
            val at = eventTime(side, native)
            val fresh = native?.takeIf { at != null && now - at <= 85L }
            return if (fresh != null) accept(fresh, "native")
            else MouseAimResult(null, path = "native")
        }
        val hand = wrist(side)
        val active = surface(locked.target)
        if (hand == null || active == null) {
            wristMissing = true
            return MouseAimResult(null, path = "wrist")
        }
        if (wristMissing) {
            val previous = accepted ?: held
            val contact = side?.let { worldContact(it, previous) }
            if (contact != null) {
                anchor = Anchor(held, hand.copyOf(), locked.eye, contact)
                wristMissing = false
            }
            return accept(previous, "wrist")
        }
        val gain =
            distance(locked.eye, locked.contact) /
                distance(locked.eye, locked.hand).coerceAtLeast(.1f * units)
        val contact = heldWristContact(locked.contact, locked.hand, hand, gain)
        val point =
            surfaceInputHit(
                locked.eye to subtract(contact, locked.eye),
                active.pose,
                active.width,
                active.height,
                active.mesh,
            )
                ?: run {
                    wristMissing = true
                    return MouseAimResult(null, path = "wrist")
                }
        val flat =
            if (active.mesh == null) point
            else active.mesh.unproject(point) ?: return MouseAimResult(null, path = "wrist")
        val u = flat[0] / active.width + .5f
        val v = .5f - flat[1] / active.height
        val window = active.window
        val target =
            if (window == null) locked.target.copy(u = u, v = v, local = point)
            else
                magnifiedTarget(
                    magnifierContentPoint(window, u to v),
                    window.id,
                    locked.target.spaceKey,
                )
        return if (target != null) accept(target, "wrist") else MouseAimResult(null, path = "wrist")
    }
}
