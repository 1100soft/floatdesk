package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.MagnifierRayDrag
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import kotlin.math.abs

/** A temporary window pane uses the same distance-scaled drag as magnifiers. */
internal class WindowDragRay {
    private data class Anchor(
        val side: String,
        val aimSide: String,
        val desktop: MonitorPlacement,
        val viewer: Pose,
        val u: Float,
        val v: Float,
        val initial: FloatArray,
        val pane: MagnifiedWindow,
        val spaceKey: String,
    )

    private var anchor: Anchor? = null
    private val drag = MagnifierRayDrag()
    var pane: MagnifiedWindow? = null
        private set

    private var pointAt: Long? = null
    private var acceptedContact: PointerTarget? = null

    private data class Release(val side: String, val aimSide: String, val target: PointerTarget)

    private var release: Release? = null
    private var releaseAt = 0L

    fun clear() {
        anchor = null
        pane = null
        drag.clear()
        pointAt = null
        release = null
        acceptedContact = null
    }

    fun begin(
        side: String,
        hand: HandAimPose,
        hit: PointerTarget,
        desktop: MonitorPlacement,
        mesh: MonitorMesh?,
        viewer: Pose,
        source: DesktopWindow,
        bounds: IntArray,
        units: Float,
        aimSide: String = side,
    ) {
        if (anchor != null) return
        release = null
        pointAt = null
        val u = (source.x + source.width * .5f - bounds[0]) / bounds[2]
        val v = (source.y + source.height * .5f - bounds[1]) / bounds[3]
        val center =
            transformPoint(
                desktop.pose,
                floatArrayOf(
                    (u - .5f) * desktop.physicalWidthM,
                    (.5f - v) * desktop.physicalHeightM,
                    .02f * units,
                ),
            )
        val width = source.width.toFloat() / bounds[2] * desktop.physicalWidthM
        val height = source.height.toFloat() / bounds[3] * desktop.physicalHeightM
        val pane =
            MagnifiedWindow(
                source.id,
                desktop.pose.copy(position = center),
                width,
                height,
                source.width,
                source.height,
                false,
                units = units,
                fixed = true,
                requestedPosition = center,
            )
        val contact =
            transformPoint(
                desktop.pose,
                pointerSurfacePoint(hit, desktop.physicalWidthM, desktop.physicalHeightM, mesh),
            )
        val direction = FloatArray(3) { contact[it] - hand.position[it] }
        drag.begin(pane, viewer, hand.position, direction, contact, hand.position)
        anchor =
            Anchor(
                side,
                aimSide,
                desktop,
                viewer,
                hit.u,
                hit.v,
                project(center, desktop, viewer),
                pane,
                hit.spaceKey,
            )
        this.pane = pane
    }

    private fun project(point: FloatArray, desktop: MonitorPlacement, viewer: Pose): FloatArray {
        val p = viewerInMonitor(point, desktop.pose.position, desktop.pose.rotation)
        val eye = viewerInMonitor(viewer.position, desktop.pose.position, desktop.pose.rotation)
        val denominator = p[2] - eye[2]
        val t = if (kotlin.math.abs(denominator) > .00001f) -eye[2] / denominator else 1f
        return floatArrayOf(eye[0] + (p[0] - eye[0]) * t, eye[1] + (p[1] - eye[1]) * t, 0f)
    }

    fun point(poses: Map<String, HandAimPose>, now: Long? = null): Pair<String, PointerTarget>? {
        val a = anchor ?: return null
        val hand = poses[a.side] ?: return null
        val requested = drag.moveHand(a.viewer, hand.position) ?: a.pane.pose.position
        val previous = pane?.pose?.position ?: a.pane.pose.position
        fun uv(position: FloatArray): Pair<Float, Float> {
            val p = project(position, a.desktop, a.viewer)
            return (a.u + (p[0] - a.initial[0]) / a.desktop.physicalWidthM) to
                (a.v - (p[1] - a.initial[1]) / a.desktop.physicalHeightM)
        }
        val fraction =
            if (now == null) 1f
            else dragStepFraction(uv(previous), uv(requested), now - (pointAt ?: now))
        pointAt = now
        val moved = FloatArray(3) { previous[it] + (requested[it] - previous[it]) * fraction }
        pane = a.pane.copy(pose = a.pane.pose.copy(position = moved), requestedPosition = moved)
        val (u, v) = uv(moved)
        return a.aimSide to
            PointerTarget(
                0,
                u,
                v,
                floatArrayOf(
                    (u - .5f) * a.desktop.physicalWidthM,
                    (.5f - v) * a.desktop.physicalHeightM,
                    0f,
                ),
                a.spaceKey,
            )
    }

    fun acceptContact(contact: PointerTarget?) {
        if (contact != null) acceptedContact = contact
    }

    fun beamContact() = acceptedContact

    fun finish(now: Long) {
        val held = anchor
        val contact = acceptedContact
        clear()
        if (held != null && contact != null) {
            release =
                Release(
                    held.side,
                    held.aimSide,
                    contact.copy(u = contact.u.coerceIn(0f, 1f), v = contact.v.coerceIn(0f, 1f)),
                )
            releaseAt = now
        }
    }

    fun releasePoint(
        contacts: Map<String, PointerTarget>,
        now: Long,
    ): Pair<String, PointerTarget>? {
        val current = release ?: return null
        val last = current.target
        val next = contacts[current.aimSide]?.takeIf { it.spaceKey == last.spaceKey }
        if (next == null) {
            release = null
            return null
        }
        val fraction = dragStepFraction(last.u to last.v, next.u to next.v, now - releaseAt)
        if (fraction >= 1f) {
            release = null
            return null
        }
        val point =
            last.copy(
                u = last.u + (next.u - last.u) * fraction,
                v = last.v + (next.v - last.v) * fraction,
            )
        release = current.copy(target = point)
        releaseAt = now
        return current.side to point
    }
}
