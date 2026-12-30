package dev.floatdesk.client.pane

import android.os.SystemClock
import android.util.Log
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.eventMatrixHit
import dev.floatdesk.client.geometry.surfaceInputHit
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.input.HandRecording
import dev.floatdesk.client.surface.pointerEventContinues
import dev.floatdesk.client.surface.surfaceInputRay
import dev.floatdesk.client.surface.traceNativeHand
import dev.floatdesk.client.surface.tracedShape
import dev.floatdesk.client.surface.updateSurfaceAimingIcon
import kotlin.math.abs

/** An image UV change between two hover samples that is traced sooner than ordinary movement. */
private const val HoverJump = .15f

/** One native pointer event, resolved against the pane as it is presented. */
private class PaneContact(
    val event: InputEvent,
    val active: MagnifiedWindow,
    /** The entity that carries the collider. */
    val expected: Entity?,
    val hit: InputEvent.HitInfo?,
    /** The origin and direction of the event in desk space. */
    val ray: Lazy<Pair<FloatArray, FloatArray>>,
    /** The presentation scale of the surface when the event was resolved. */
    val factor: Float,
    val mesh: MonitorMesh?,
    /** The unscaled sphere of a retained canvas, or null. */
    val sphere: MonitorMesh?,
    /** The contact in pane-local scene units. */
    val local: FloatArray?,
    /** The contact in pane UV, or null outside the pane. */
    val uv: Pair<Float, Float>?,
    /**
     * `LEFT`, `RIGHT` or `DEFAULT`. A captured pinch keeps its hand when the platform stops naming
     * it.
     */
    val side: String,
) {
    val action = event.action
    val hands = event.source == InputEvent.Source.HANDS
    val gaze = event.source == InputEvent.Source.GAZE_AND_GESTURE
    val namesHand = side == "LEFT" || side == "RIGHT"

    /** The pointer is gone from the pane. */
    val leaves = action == InputEvent.Action.HOVER_EXIT || action == InputEvent.Action.CANCEL

    /** The pinch has ended. */
    val ends = action == InputEvent.Action.UP || action == InputEvent.Action.CANCEL

    /** A pinch released off the pane keeps the last hover until the next sample. */
    val keepsHover = hands && action == InputEvent.Action.UP && uv == null
}

/**
 * Handles all pointer input on one pane surface: hover, contacts for a two-hand grab, and the
 * one-hand move in Layout mode. It lives as long as the surface and keeps the [request] that
 * created it.
 */
internal class PaneInputListener(
    private val request: PaneRequest,
    private val live: PaneLive,
    private val sphericalFit: Boolean,
    private val entity: SurfaceEntity,
) : (InputEvent) -> Unit {
    private val resources = request.resources
    private val tracking = request.tracking

    override fun invoke(event: InputEvent) {
        val active = resources.rendered?.takeIf { resources.visible } ?: return
        val contact = resolve(event, active)
        if (contact.hands) updateCapture(contact)
        if (contact.hit != null)
            updateSurfaceAimingIcon(
                contact.expected,
                contact.gaze ||
                    request.connection.cursorLocation?.key == live.topologyKey && contact.hands,
            )
        if (contact.hands && !contact.keepsHover) updateHover(contact)
        if (live.freeManipulation && contact.hands) updateGrabContact(contact)
        updatePointing(contact)
        updateMove(contact)
    }

    /** Find the point on the presented pane that an event refers to. */
    private fun resolve(event: InputEvent, active: MagnifiedWindow): PaneContact {
        val expected = resources.inputEntity
        val hit = event.hitInfoList.firstOrNull { it.inputEntity === expected }
        val mesh = resources.mesh
        val capturedMove =
            event.action == InputEvent.Action.MOVE || event.action == InputEvent.Action.UP
        val ray = lazy { surfaceInputRay(request.session, request.root, event) }
        val retained = resources.retainedFrame
        val sphere = retained?.canvasSphere ?: resources.baseGeometry?.mesh?.takeIf { sphericalFit }
        val inputMesh = sphere ?: mesh
        val factor = retained?.presentationScale ?: resources.presentationScale
        val activeSphere = sphere?.let {
            retained?.presentedSphere ?: resources.presentedSphere ?: it
        }
        // Native hit data is timestamped with the collider. Do not resolve it
        // against the newer request.viewer-relative pose while the pane is moving.
        val eventLocal =
            hit?.hitPosition
                ?.let { point ->
                    eventMatrixHit(
                        floatArrayOf(point.x, point.y, point.z),
                        hit.transform.data,
                        inputMesh?.width ?: active.width / factor,
                        inputMesh?.height ?: active.height / factor,
                        inputMesh,
                        (expected ?: entity).getScale(Space.ACTIVITY),
                        rayDirection =
                            if (inputMesh != null)
                                floatArrayOf(
                                    event.direction.x,
                                    event.direction.y,
                                    event.direction.z,
                                )
                            else null,
                        rayOrigin =
                            if (inputMesh != null)
                                floatArrayOf(
                                    event.origin.x,
                                    event.origin.y,
                                    event.origin.z,
                                )
                            else null,
                    )
                }
                ?.let { point -> FloatArray(3) { point[it] * factor } }
        val aperture =
            if (activeSphere == null) null
            else if (eventLocal != null) sphericalPanePoint(active, activeSphere, eventLocal)
            else if (hit == null && capturedMove)
                sphericalPaneContact(active, activeSphere, ray.value)
            else null
        val local =
            if (sphere != null) aperture?.first
            else
                eventLocal
                    ?: (if (hit != null || capturedMove)
                        surfaceInputHit(
                            ray.value,
                            active.pose,
                            active.width,
                            active.height,
                            active.mesh,
                        )
                    else null)
        val uv =
            if (sphere != null) aperture?.second
            else
                local?.let { point ->
                    val flat = active.mesh?.unproject(point) ?: point
                    val u = flat[0] / active.width + .5f
                    val v = .5f - flat[1] / active.height
                    if (u in -.001f..1.001f && v in -.001f..1.001f)
                        u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f)
                    else null
                }
        val pointerSide = event.pointerType.toString()
        val side =
            if (
                event.source == InputEvent.Source.HANDS &&
                    pointerSide == "DEFAULT" &&
                    pointerEventContinues(event.action)
            )
                resources.capturedHands.singleOrNull() ?: pointerSide
            else pointerSide
        return PaneContact(event, active, expected, hit, ray, factor, mesh, sphere, local, uv, side)
    }

    /** Remember which hands hold a pinch that started on this pane. */
    private fun updateCapture(contact: PaneContact) {
        val event = contact.event
        val side = contact.side
        if (
            contact.action == InputEvent.Action.DOWN ||
                side in resources.capturedHands && pointerEventContinues(contact.action)
        ) {
            trace(contact)
        }
        if (contact.action == InputEvent.Action.DOWN && contact.local != null && contact.namesHand)
            resources.capturedHands.add(side)
        if (contact.ends) resources.capturedHands.remove(side)
    }

    /** Record an event of a hand with the pane it was resolved against. */
    private fun trace(contact: PaneContact) {
        val active = contact.active
        val shape =
            tracedShape(
                active.pose.position,
                active.pose.rotation,
                active.width,
                active.height,
                active.mesh,
            )
        traceNativeHand(
            live.topologyKey ?: "pane:${active.id}",
            contact.side,
            contact.event,
            contact.hit,
            contact.uv?.first,
            contact.uv?.second,
            contact.ray.value,
            "$shape input=${contact.mesh != null} sphere=${contact.sphere != null} factor=${contact.factor}",
        )
    }

    private fun updateHover(contact: PaneContact) {
        val side = contact.side
        val uv = contact.uv
        if (
            !pointerEventContinues(contact.action) &&
                contact.action != InputEvent.Action.DOWN &&
                HandRecording.active(side, SystemClock.uptimeMillis())
        )
            trace(contact)
        if (contact.leaves) {
            live.hover(side, null, null)
            return
        }
        val active = contact.active
        val point = contact.local?.takeIf { uv != null }?.let { transformPoint(active.pose, it) }
        live.hover(side, uv?.let { magnifierContentPoint(active, it) }, point)
        if (contact.action == InputEvent.Action.HOVER_ENTER)
            Log.i(
                "Floatdesk",
                "pane beam enter key=${live.topologyKey} curved=${active.mesh!=null} side=$side uv=$uv contact=${point?.contentToString()}",
            )
        if (
            live.topologyKey != PaneKeys.Reference && contact.action == InputEvent.Action.HOVER_MOVE
        )
            traceHover(contact, point)
    }

    /** Log hover samples at a low rate, and jumps at a higher one. */
    private fun traceHover(contact: PaneContact, point: FloatArray?) {
        val event = contact.event
        val active = contact.active
        val uv = contact.uv
        val previous = resources.hoverTraceUv.put(contact.side, uv)
        val jump =
            previous != null &&
                uv != null &&
                (abs(uv.first - previous.first) > HoverJump ||
                    abs(uv.second - previous.second) > HoverJump)
        val now = SystemClock.uptimeMillis()
        val interval = if (jump) 100L else 500L
        if (now - resources.hoverTraceAt < interval) return
        resources.hoverTraceAt = now
        val frame = resources.stream?.presentedFrame()
        Log.i(
            "Floatdesk",
            "pane beam sample ${resources.tag()} side=${contact.side} event=${event.timestamp} jump=$jump previous=$previous uv=$uv hit=${contact.hit?.hitPosition} local=${contact.local?.contentToString()} contact=${point?.contentToString()} ray=${event.origin}/${event.direction} extent=${active.width}x${active.height} input=${contact.mesh?.width}x${contact.mesh?.height} canvas=${contact.sphere?.width}x${contact.sphere?.height} scale=${contact.factor} source=${frame?.source?.width}x${frame?.source?.height} pts=${frame?.pts}",
        )
    }

    /** Keep the last contact of each hand. A two-hand grab starts from them. */
    private fun updateGrabContact(contact: PaneContact) {
        val side = contact.side
        val uv = contact.uv
        val hadContact = contact.namesHand && side in resources.freeContacts
        if (
            contact.namesHand &&
                contact.local != null &&
                uv != null &&
                uv.first in 0f..1f &&
                uv.second in 0f..1f
        )
            resources.freeContacts[side] = uv
        if (contact.namesHand && contact.leaves) resources.freeContacts.remove(side)
        val hasContact = contact.namesHand && side in resources.freeContacts
        if (
            hadContact != hasContact ||
                contact.action == InputEvent.Action.DOWN ||
                contact.ends ||
                contact.leaves
        ) {
            Log.i(
                "FloatdeskGrab",
                "pane contact key=${request.name(contact.active.id)} " +
                    "side=$side pointerType=${contact.event.pointerType} captured=${resources.capturedHands.sorted()} " +
                    "action=${contact.action} eventTime=${contact.event.timestamp} hit=${contact.hit!=null} " +
                    "uv=$uv local=${contact.local?.contentToString()} stored=${resources.freeContacts[side]} tracked=${side in tracking.points} " +
                    "pinched=${side in tracking.pinched} contacts=${resources.freeContacts.keys.sorted()}",
            )
        }
    }

    /** Report whether hands or gaze point at the pane, when that changes. */
    private fun updatePointing(contact: PaneContact) {
        val pointerKey = (if (contact.gaze) "gaze:" else "hand:") + contact.side
        val pointing = contact.uv != null && !contact.leaves
        if (
            !contact.keepsHover &&
                (if (pointing) resources.hovering.add(pointerKey)
                else resources.hovering.remove(pointerKey))
        )
            live.pointerHover(
                resources.hovering.any { it.startsWith("hand:") },
                resources.hovering.any { it.startsWith("gaze:") },
            )
    }

    /** The one-hand move. A tracked hand takes over from the event ray in [PaneGrab]. */
    private fun updateMove(contact: PaneContact) {
        if (
            live.allowManipulation &&
                contact.action == InputEvent.Action.DOWN &&
                contact.local != null &&
                !resources.resizing &&
                !resources.moving &&
                !resources.free.engaged
        )
            beginMove(contact, contact.local)
        if (
            contact.action == InputEvent.Action.MOVE &&
                resources.moving &&
                contact.side == resources.dragSide &&
                resources.dragHandSide == null &&
                !resources.resizing
        )
            moveWithRay(contact)
        if (contact.ends && contact.side == resources.dragSide) {
            finishPlacement(resources, live)
            resources.endMove()
            live.moving(false)
        }
        if (contact.action == InputEvent.Action.DOWN && !resources.moving) {
            resources.dragged = false
        }
    }

    private fun beginMove(contact: PaneContact, local: FloatArray) {
        val head = request.viewer.get() ?: return
        resources.dragged = false
        val ray = contact.ray.value
        val side = contact.side
        val handSide =
            side.takeIf { contact.namesHand }
                ?: tracking.pinched.filter { it in tracking.points }.singleOrNull()
        val hand = handSide?.let { tracking.points[it] }
        resources.drag.begin(
            contact.active,
            head,
            ray.first,
            ray.second,
            transformPoint(contact.active.pose, local),
            hand,
        )
        resources.dragHandSide = handSide.takeIf { hand != null }
        resources.dragSide = side
        resources.moveContact = contact.uv
        resources.moveStarted = tracking.nowMs
        resources.moving = true
        live.moving(true)
    }

    private fun moveWithRay(contact: PaneContact) {
        val head = request.viewer.get() ?: return
        val ray = contact.ray.value
        val proposed = resources.drag.move(head, ray.first, ray.second) ?: return
        if (!resources.dragged) live.moving(true)
        resources.dragged = true
        resources.freePlaced = true
        resources.pending =
            angularMagnifierPlacement(
                contact.active,
                head,
                request.units(),
                proposed,
                origin = live.placementOrigin ?: head,
            )
    }
}
