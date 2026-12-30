package dev.floatdesk.client.desktop

import android.os.SystemClock
import android.util.Log
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.PixelDensity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.eventMatrixHit
import dev.floatdesk.client.geometry.surfaceInputHit
import dev.floatdesk.client.input.HandRecording
import dev.floatdesk.client.surface.pointerEventContinues
import dev.floatdesk.client.surface.surfaceInputRay
import dev.floatdesk.client.surface.toWorkspacePose
import dev.floatdesk.client.surface.traceNativeHand
import dev.floatdesk.client.surface.tracedShape
import dev.floatdesk.client.surface.updateSurfaceAimingIcon

/**
 * The desktop image that input currently lands on. [entity] owns the collider; it is null while a
 * curved collider is still loading. [width] and [height] are the flat size in scene units.
 */
internal class MonitorInputImage(
    val entity: Entity?,
    val width: Float,
    val height: Float,
    val mesh: MonitorMesh?,
) {
    /** The flat point showing the monitor-local surface point [hit]. */
    fun flat(hit: FloatArray) = mesh?.unproject(hit) ?: hit
}

/**
 * Receives a hovered place on the desktop: the pointer ("LEFT", "RIGHT" or "GAZE"), the surface
 * point and the flat point, both monitor-local or null when nothing is hovered, and the image's
 * flat size. Lengths are scene units.
 */
internal typealias MonitorHover = (String, FloatArray?, FloatArray?, Float, Float) -> Unit

/** Counts native hover events and writes a summary to the log every five seconds. */
internal class HoverStatistics {
    private var windowStart = 0L
    private var longestGap = 0L
    private val counts = mutableMapOf<String, Int>()
    private val actions = mutableMapOf<String, Int>()
    private val lastAt = mutableMapOf<String, Long>()

    fun event(side: String, action: String, curved: Boolean) {
        val now = android.os.SystemClock.uptimeMillis()
        if (windowStart == 0L) windowStart = now
        lastAt.put(side, now)?.let { longestGap = maxOf(longestGap, now - it) }
        counts[side] = (counts[side] ?: 0) + 1
        actions[action] = (actions[action] ?: 0) + 1
        if (now - windowStart >= 5000) {
            Log.i(
                "Floatdesk",
                "native hover counts=$counts windowMs=${now-windowStart} maxGapMs=$longestGap actions=$actions curved=$curved",
            )
            windowStart = now
            counts.clear()
            actions.clear()
            longestGap = 0
        }
    }

    fun result(name: String) {
        actions[name] = (actions[name] ?: 0) + 1
    }
}

/**
 * Turns native input on one attached desktop into hover positions and contact events.
 *
 * The same listener serves the flat surface [target] and the curved collider. A contact runs from
 * DOWN to UP or CANCEL and is followed for each hand separately, also when later events miss the
 * desktop. Every call arrives on the main thread.
 *
 * [image] gives what is shown now, or null after the desktop was detached. [onEvent] receives
 * contacts in pixels of [density]. Gaze contacts reach it only while [forwardGaze] allows.
 */
internal class MonitorInputListener(
    private val session: Session,
    private val target: SurfaceEntity,
    private val journalKey: String,
    private val density: PixelDensity,
    private val statistics: HoverStatistics,
    private val image: () -> MonitorInputImage?,
    private val onEvent: (SpatialInputEvent) -> Unit,
    private val onHover: MonitorHover?,
    private val forwardGaze: () -> Boolean,
    private val hideHandMarker: () -> Boolean,
) : (InputEvent) -> Unit {
    /** Pointers with an open contact that started on the desktop. */
    private val sequences = mutableSetOf<String>()

    override fun invoke(event: InputEvent) {
        val image = image() ?: return // Ignore callbacks queued before detach/reconnect.
        // Decorative surfaces can appear before the actual monitor in the hit stack.
        // Keep the native monitor hit and its matrix together instead of using the front hit.
        val info =
            event.hitInfoList.firstOrNull { it.inputEntity === image.entity }
                ?: event.hitInfoList.firstOrNull()
        val gaze = event.source == InputEvent.Source.GAZE_AND_GESTURE
        val hand = event.source == InputEvent.Source.HANDS
        if (info?.inputEntity === image.entity)
            updateSurfaceAimingIcon(image.entity, gaze || hideHandMarker() && hand)
        val side = side(event, gaze)
        if (gaze && event.action == InputEvent.Action.CANCEL) {
            onHover?.invoke(side, null, null, image.width, image.height)
            sequences.remove(side)
            return
        }
        when (event.action) {
            InputEvent.Action.HOVER_ENTER,
            InputEvent.Action.HOVER_MOVE,
            InputEvent.Action.HOVER_EXIT -> if (hand || gaze) hover(event, info, side, image)
            else -> contact(event, info, side, image, gaze, hand)
        }
    }

    /** A continuing event that does not name its hand belongs to the only open contact. */
    private fun side(event: InputEvent, gaze: Boolean): String {
        val side = event.pointerType.toString()
        return when {
            gaze -> "GAZE"
            side == "DEFAULT" && pointerEventContinues(event.action) ->
                sequences.singleOrNull() ?: side
            else -> side
        }
    }

    private fun hover(
        event: InputEvent,
        info: InputEvent.HitInfo?,
        side: String,
        image: MonitorInputImage,
    ) {
        statistics.event(side, event.action.toString(), image.mesh != null)
        val leaving = event.action == InputEvent.Action.HOVER_EXIT
        val onDesktop = info?.inputEntity === image.entity
        if (leaving && info != null && !onDesktop) return
        val hit = info?.hitPosition
        val point =
            if (!leaving && onDesktop && info != null && hit != null)
                exactHit(event, info, hit, image, target.getScale(Space.ACTIVITY))
            else null
        if (!leaving)
            statistics.result(
                if (point != null) "RESOLVED" else if (onDesktop) "UNRESOLVED" else "OTHER_TARGET"
            )
        val flat = point?.let(image::flat)
        if (
            event.source == InputEvent.Source.HANDS &&
                HandRecording.active(side, SystemClock.uptimeMillis())
        )
            trace(event, info?.takeIf { onDesktop }, side, image, flat)
        onHover?.invoke(side, point, flat, image.width, image.height)
    }

    /** Record an event of a hand with its contact at the [flat] point, or null for none. */
    private fun trace(
        event: InputEvent,
        info: InputEvent.HitInfo?,
        side: String,
        image: MonitorInputImage,
        flat: FloatArray?,
    ) {
        val pose = target.getPose().toWorkspacePose()
        traceNativeHand(
            journalKey,
            side,
            event,
            info,
            flat?.let { it[0] / image.width + .5f },
            flat?.let { .5f - it[1] / image.height },
            target.parent?.let { surfaceInputRay(session, it, event) },
            tracedShape(pose.position, pose.rotation, image.width, image.height, image.mesh),
        )
    }

    private fun contact(
        event: InputEvent,
        info: InputEvent.HitInfo?,
        side: String,
        image: MonitorInputImage,
        gaze: Boolean,
        hand: Boolean,
    ) {
        val down = event.action == InputEvent.Action.DOWN
        val ends = event.action == InputEvent.Action.UP || event.action == InputEvent.Action.CANCEL
        val expected = image.entity
        if (down) {
            if (info?.inputEntity !== expected || expected == null) {
                Log.i(
                    "Floatdesk",
                    "monitor rejected DOWN side=$side hits=${event.hitInfoList.size} expected=${expected?.javaClass?.simpleName} entities=${event.hitInfoList.map { it.inputEntity.javaClass.simpleName }}",
                )
                return
            }
            sequences.add(side)
        }
        if (side !in sequences && (side != "DEFAULT" || sequences.isEmpty())) return
        val hit = info?.hitPosition
        // Hit position includes the activity root's scale; HitInfo.transform does not.
        val inputScale = target.getScale(Space.ACTIVITY)
        val local =
            (if (info != null && hit != null) exactHit(event, info, hit, image, inputScale)
            else null)
                ?: if (
                    event.action == InputEvent.Action.MOVE || event.action == InputEvent.Action.UP
                )
                    rayHit(event, image)
                else null
        if (down)
            Log.i(
                "Floatdesk",
                "native event contact=${local?.contentToString()} inputScale=$inputScale hit=$hit matrix=${info?.transform?.data?.contentToString()}",
            )
        if (hand || gaze) {
            val point = if (event.action == InputEvent.Action.CANCEL) null else local
            val flat = point?.let(image::flat)
            if (hand && (down || pointerEventContinues(event.action)))
                trace(event, info, side, image, flat)
            // A release can omit HitInfo; keep a still-hovered gaze target for repeated taps.
            if (!gaze || point != null)
                onHover?.invoke(side, point, flat, image.width, image.height)
        }
        if (gaze && !forwardGaze()) {
            if (ends) sequences.remove(side)
            return
        }
        onEvent(
            SpatialInputEvent(
                source = event.source,
                pointerType = event.pointerType,
                action = event.action,
                timestamp = event.timestamp,
                hitPosition = local?.let { pixels(Vector3(it[0], it[1], it[2])) },
                origin = pixels(event.origin),
                direction = pixels(event.direction),
            )
        )
        if (ends) {
            if (side == "DEFAULT") sequences.clear() else sequences.remove(side)
        }
    }

    /** The touched point from the event's own hit, monitor-local in scene units. */
    private fun exactHit(
        event: InputEvent,
        info: InputEvent.HitInfo,
        hit: Vector3,
        image: MonitorInputImage,
        inputScale: Float,
    ) =
        eventMatrixHit(
            floatArrayOf(hit.x, hit.y, hit.z),
            info.transform.data,
            image.width,
            image.height,
            image.mesh,
            inputScale,
            rayDirection =
                if (image.mesh != null)
                    floatArrayOf(event.direction.x, event.direction.y, event.direction.z)
                else null,
            rayOrigin = floatArrayOf(event.origin.x, event.origin.y, event.origin.z),
        )

    /** The point on the desktop under the event's ray, for an event without a usable hit. */
    private fun rayHit(event: InputEvent, image: MonitorInputImage) =
        target.parent?.let { parent ->
            surfaceInputHit(
                surfaceInputRay(session, parent, event),
                target.getPose().toWorkspacePose(),
                image.width,
                image.height,
                image.mesh,
            )
        }

    private fun pixels(meters: Vector3) =
        Vector3(
            density.convertMetersToPixels(meters.x),
            density.convertMetersToPixels(meters.y),
            density.convertMetersToPixels(meters.z),
        )
}
