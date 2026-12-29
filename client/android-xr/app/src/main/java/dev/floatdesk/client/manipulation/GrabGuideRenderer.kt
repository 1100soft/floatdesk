package dev.floatdesk.client.manipulation

import android.os.SystemClock
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.InputEvent
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeNodeState
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.VideoSurfaceTransactions
import java.nio.file.Paths

/**
 * Runs an allocation when no other native surface is in transition, and tells whether it ran. The
 * text names the new object in the journal.
 */
internal typealias SurfaceGate = (NativeTag, String, () -> Unit) -> Boolean

/** A point of the app as a SceneCore vector. */
internal fun sceneVector(value: FloatArray) = Vector3(value[0], value[1], value[2])

/** Edges of one outline, for flat and curved screens alike. */
private const val EDGES = 24

/** The edges, then a point at each pinch, then one at each held place. */
private const val PARTS = EDGES + 4

/**
 * Draws what helps while grabbing: the outline of the held screen between the hands, the beams from
 * the hands, and the layout's origin with its axes.
 *
 * Positions are desk space, in scene units. The outlines are native meshes without Interactable or
 * Movable components, because guides must not capture hand input. Everything is allocated one piece
 * at a time through a [SurfaceGate] and then reused. Call on the main thread.
 */
@Suppress("DEPRECATION")
@android.annotation.SuppressLint("RestrictedApi")
internal class GrabGuideRenderer
private constructor(
    private val session: Session,
    private val models: List<GltfModel>,
) : AutoCloseable {
    /**
     * One outline. Its parts share the root's visibility, whose journal line stands for them all.
     * [readyAt] is the uptime in milliseconds from which the complete outline may be shown.
     */
    private class Group(
        val root: Entity,
        val state: NativeNodeState,
        val parts: MutableList<GltfModelEntity>,
        var readyAt: Long = Long.MAX_VALUE,
    )

    private val groups = mutableListOf<Group>()
    private val partStates = java.util.IdentityHashMap<Entity, NativeNodeState>()
    private val beams = GuideBeams(session)
    private val origin = LayoutOriginMarker(session)
    private var closed = false

    private var tracedRaySides: Set<String>? = null
    private var raysTracedAt = 0L

    /** The beams belong to a grab: they tie the hands to it, or will once everything is ready. */
    private var tethersActive = false
    private var tethersPending = false

    private fun partState(entity: Entity) = partStates.getOrPut(entity) { NativeNodeState(entity) }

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

    /** The empty root of another outline, or null while the gate is closed. */
    private fun newGroup(submitModel: SurfaceGate): Group? {
        var root: Entity? = null
        if (
            !submitModel(NativeTag("guides"), "guide-group-root") {
                NativeJournal.record(
                    NativeTag("guides"),
                    "create",
                    "target=guide-group parts=$PARTS",
                )
                root =
                    NativeJournal.native(NativeTag("guides"), "create", "target=guide-group-root") {
                        Entity.create(session, name = "Floatdesk grab guide")
                    }
            }
        )
            return null
        return root?.let {
            Group(
                it,
                NativeNodeState(it, NativeTag("guides"), "guide-group-root-${groups.size}"),
                mutableListOf(),
            )
        }
    }

    /** SplitEngine must settle each model material before the next model is submitted. */
    private fun growGroup(
        group: Group,
        submitModel: SurfaceGate,
    ) {
        if (group.parts.size >= PARTS) return
        val index = group.parts.size
        val model = if (index < EDGES) 0 else 2 + (index - EDGES) % 2
        var created: GltfModelEntity? = null
        if (
            !submitModel(NativeTag("guides"), "guide-group-part-$index") {
                created =
                    NativeJournal.native(
                        NativeTag("guides"),
                        "create",
                        "target=guide-group-part index=$index model=$model",
                    ) {
                        GltfModelEntity.create(session, models[model], parent = group.root)
                    }
            }
        )
            return
        created?.let(group.parts::add)
        if (group.parts.size == PARTS) {
            group.readyAt = SystemClock.uptimeMillis() + VideoSurfaceTransactions.SettleMs
        }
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
        val tethers = mutableListOf<Pair<FloatArray, FloatArray>>()
        val now = SystemClock.uptimeMillis()
        var allReady = true
        for ((index, guide) in guides.withIndex()) {
            val group = groups.getOrNull(index) ?: newGroup(submitModel)?.also { groups.add(it) }
            if (group == null) {
                allReady = false
                continue
            }
            group.state.parent(parent)
            growGroup(group, submitModel)
            if (group.parts.size < PARTS || now < group.readyAt) {
                group.state.enabled(false)
                allReady = false
                continue
            }
            group.state.enabled(true)
            tethers += place(group, guide, desktopRange)
        }
        for (index in guides.size until groups.size) groups[index].state.enabled(false)
        tethersActive = tethers.isNotEmpty() && allReady && beams.ready(now)
        tethersPending = guides.isNotEmpty() && !tethersActive
        if (tethersActive) {
            val unit = guides.first().unitsPerMeter
            beams.update(parent, tethers, .0022f * unit, 1f, submitSurface, allocate = false)
        }
    }

    /** Move the parts of [group] to [guide]. Returns each hand's line from the held place to it. */
    private fun place(
        group: Group,
        guide: GrabGuide,
        desktopRange: Float?,
    ): List<Pair<FloatArray, FloatArray>> {
        val unit = guide.unitsPerMeter
        val outline = evenOutline(guide.outline)
        for (edge in 0 until EDGES) beam(
            group.parts[edge],
            outline[edge],
            outline[(edge + 1) % EDGES],
            0.0025f * unit,
        )
        return (0..1).map { hand ->
            val contact =
                foregroundGuidePoint(
                    visibleGrabContact(guide.contacts[hand], guide.eye, unit),
                    guide.eye,
                    unit,
                    desktopRange,
                )
            val pinch = foregroundGuidePoint(guide.pinches[hand], guide.eye, unit, desktopRange)
            point(group.parts[EDGES + hand], pinch, .004f * unit)
            point(group.parts[EDGES + 2 + hand], contact, .006f * unit)
            contact to pinch
        }
    }

    /**
     * [outline] with exactly [EDGES] corners. Flat and curved screens then share one set of parts;
     * replacing it would repeatedly create and dispose material instances.
     */
    private fun evenOutline(outline: List<FloatArray>) =
        List(EDGES) { edge ->
            val fraction = edge.toFloat() * outline.size / EDGES
            val from = fraction.toInt()
            val a = outline[from]
            val b = outline[(from + 1) % outline.size]
            FloatArray(3) { axis -> a[axis] + (b[axis] - a[axis]) * (fraction - from) }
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

    /** Stretch a part between two points. An edge without a length is hidden. */
    private fun beam(entity: GltfModelEntity, from: FloatArray, to: FloatArray, width: Float) {
        val a = sceneVector(from)
        val b = sceneVector(to)
        val delta = b - a
        if (delta.length < 1e-6f) {
            partState(entity).enabled(false)
            return
        }
        partState(entity).enabled(true)
        partState(entity).pose(Pose((a + b) * 0.5f, Quaternion.fromRotation(Vector3.Right, delta)))
        // A glTF node's public localScale supports nonuniform scale without restricted entity APIs.
        val node = entity.nodes.first()
        val scale = Vector3(delta.length, width, width)
        if (node.localScale != scale) node.localScale = scale
    }

    private fun point(entity: GltfModelEntity, position: FloatArray, radius: Float) {
        entity.setPose(Pose(sceneVector(position)))
        entity.setScale(radius)
    }

    override fun close() {
        if (closed) return
        closed = true
        NativeJournal.record(
            NativeTag("guides"),
            "dispose",
            "target=all groups=${groups.size} beams=${beams.size}",
        )
        origin.close()
        partStates.clear()
        groups.forEach { group ->
            if (!group.root.isDisposed)
                NativeJournal.native(NativeTag("guides"), "dispose", "target=guide-group-root") {
                    group.root.dispose()
                }
        }
        beams.close()
        groups.clear()
        if (sessionAlive(session))
            NativeJournal.native(NativeTag("guides"), "gltf-release", "models=${models.size}") {
                models.forEach { it.close() }
            }
    }

    companion object {
        /** A destroyed session has released its models itself. */
        private fun sessionAlive(session: Session) =
            session.lifecycleOwner.lifecycle.currentState !=
                androidx.lifecycle.Lifecycle.State.DESTROYED

        /** Load the four models of the outlines. */
        suspend fun create(session: Session): GrabGuideRenderer {
            val loaded = mutableListOf<GltfModel>()
            try {
                for (asset in listOf("cyan-beam", "violet-beam", "cyan-point", "violet-point")) {
                    loaded.add(
                        NativeJournal.native(NativeTag("guides"), "gltf-load", "asset=$asset") {
                            GltfModel.create(session, Paths.get("grab-guides/$asset.glb"))
                        }
                    )
                }
                return GrabGuideRenderer(session, loaded)
            } catch (failure: Throwable) {
                if (sessionAlive(session))
                    NativeJournal.native(
                        NativeTag("guides"),
                        "gltf-release",
                        "models=${loaded.size} failed=true",
                    ) {
                        loaded.forEach { it.close() }
                    }
                throw failure
            }
        }
    }
}
