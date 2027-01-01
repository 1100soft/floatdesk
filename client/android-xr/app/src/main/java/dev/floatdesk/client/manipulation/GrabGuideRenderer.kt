// The guides in the scene while grabbing and aiming: outlines, beams and the layout's origin.
package dev.floatdesk.client.manipulation

import android.os.SystemClock
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeTag

/**
 * Runs an allocation when no other native surface is in transition, and tells whether it ran. The
 * text names the new object in the journal.
 */
internal typealias SurfaceGate = (NativeTag, String, () -> Unit) -> Boolean

/** A point of the app as a SceneCore vector. */
internal fun sceneVector(value: FloatArray) = Vector3(value[0], value[1], value[2])

/**
 * Draws what helps while grabbing: the outline of the held screen between the hands, the beams from
 * the hands, and the layout's origin with its axes.
 *
 * Positions are desk space, in scene units. The guides have no Interactable or Movable components,
 * because they must not capture hand input. Everything is allocated one piece at a time through a
 * [SurfaceGate] and then reused. Call on the main thread.
 */
@android.annotation.SuppressLint("RestrictedApi")
internal class GrabGuideRenderer
private constructor(
    session: Session,
    private val outlines: GrabOutlines,
) : AutoCloseable {
    private val beams = GuideBeams(session)
    private val origin = LayoutOriginMarker(session)
    private var closed = false

    private var tracedRaySides: Set<String>? = null
    private var raysTracedAt = 0L

    /** The beams belong to a grab: they tie the hands to it, or will once everything is ready. */
    private var tethersActive = false
    private var tethersPending = false

    /** See [LayoutOriginMarker.update]. */
    fun updateLayoutOrigin(
        parent: Entity,
        guide: LayoutOriginGuide?,
        units: Float,
        desktopRange: Float? = null,
        submitSurface: SurfaceGate,
        onInput: (InputEvent) -> Unit,
    ) {
        if (!closed) origin.update(parent, guide, units, desktopRange, submitSurface, onInput)
    }

    /**
     * Show an outline for each of [guides], and tie the hands to them once everything has settled.
     * Points stay closer to the viewer than [desktopRange], so the desktop cannot cover them.
     */
    fun update(
        parent: Entity,
        guides: List<GrabGuide>,
        desktopRange: Float? = null,
        submitSurface: SurfaceGate,
        submitModel: SurfaceGate,
    ) {
        if (closed) return
        val tethers = outlines.update(parent, guides, desktopRange, submitModel).orEmpty()
        tethersActive = tethers.isNotEmpty() && beams.ready(SystemClock.uptimeMillis())
        tethersPending = guides.isNotEmpty() && !tethersActive
        if (tethersActive) {
            val unit = guides.first().unitsPerMeter
            beams.update(parent, tethers, .0022f * unit, 1f, submitSurface, allocate = false)
        }
    }

    /**
     * Show where the hands point. [rays] holds the start and end for "LEFT" and "RIGHT". While a
     * grab uses the beams they are left alone.
     */
    fun updateRays(
        parent: Entity,
        rays: Map<String, Pair<FloatArray, FloatArray>>,
        unitsPerMeter: Float,
        dimmed: Boolean,
        submitSurface: SurfaceGate,
    ) {
        if (closed) return
        traceRays(rays)
        beams.prewarm(submitSurface)
        if (tethersActive || tethersPending) return
        beams.update(
            parent,
            listOf(rays["LEFT"], rays["RIGHT"]),
            .0014f * unitsPerMeter,
            if (dimmed) .32f else .70f,
            submitSurface,
        )
    }

    /** Journal the rays when a hand starts or stops pointing, and once per second. */
    private fun traceRays(rays: Map<String, Pair<FloatArray, FloatArray>>) {
        val sides = rays.keys.toSortedSet()
        val now = SystemClock.uptimeMillis()
        if (sides == tracedRaySides && now - raysTracedAt < 1000L) return
        tracedRaySides = sides
        raysTracedAt = now
        val endpoints =
            rays.toSortedMap().entries.joinToString(";") { (side, ray) ->
                "$side:${ray.first.contentToString()}->${ray.second.contentToString()}"
            }
        NativeJournal.record(
            NativeTag("guides"),
            "aim-ray-set",
            "sides=$sides endpoints=$endpoints",
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        NativeJournal.record(
            NativeTag("guides"),
            "dispose",
            "target=all outlines=${outlines.size} beams=${beams.size}",
        )
        origin.close()
        beams.close()
        outlines.close()
    }

    companion object {
        suspend fun create(session: Session) =
            GrabGuideRenderer(session, GrabOutlines.create(session))
    }
}
