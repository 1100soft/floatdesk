package dev.floatdesk.client.manipulation

import androidx.xr.runtime.Session
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.VideoGeometry
import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.pane.facingMagnifierRotation
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeMonitorInput
import dev.floatdesk.client.surface.NativeNodeState
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.SurfaceInput
import dev.floatdesk.client.surface.VideoSurfaceTransactions
import dev.floatdesk.client.surface.nativeVideoMesh
import java.nio.file.Paths

/** Native meshes without Interactable/Movable components: guides must not capture hand input. */
@Suppress("DEPRECATION")
@android.annotation.SuppressLint("RestrictedApi")
internal class GrabGuideRenderer
private constructor(
    private val session: Session,
    private val models: List<GltfModel>,
) : AutoCloseable {
    private class Group(
        val root: Entity,
        val state: NativeNodeState,
        val parts: MutableList<GltfModelEntity>,
        var readyAt: Long = Long.MAX_VALUE,
    )

    private val groups = mutableListOf<Group>()
    private var closed = false
    private val nodeStates = java.util.IdentityHashMap<Entity, NativeNodeState>()

    /** What a node was last told. With a [target] its visibility and parent get a journal line. */
    private fun state(entity: Entity, target: String? = null) =
        nodeStates.getOrPut(entity) {
            if (target == null) NativeNodeState(entity)
            else NativeNodeState(entity, NativeTag("guides"), target)
        }

    private val beamStates = java.util.IdentityHashMap<Entity, NativeNodeState>()

    private fun beamState(entity: Entity, target: String) =
        beamStates.getOrPut(entity) { NativeNodeState(entity, NativeTag("guides"), target) }

    private var nextInkAllocation = 0L
    private val aimBeams = mutableMapOf<Int, SurfaceEntity>()
    private val beamReadyAt = java.util.IdentityHashMap<SurfaceEntity, Long>()
    private val deferredBeamAllocations = mutableSetOf<String>()
    private var lastAimRaySides: Set<String>? = null
    private var lastAimRayTraceAt = 0L
    private var grabTethersActive = false
    private var grabTethersPending = false

    private var originCollider: SurfaceEntity? = null
    private var originSphere: SurfaceEntity? = null
    private val worldAxes = WorldLayoutAxes(session)

    fun updateLayoutOrigin(
        parent: Entity,
        guide: LayoutOriginGuide?,
        units: Float,
        desktopRange: Float? = null,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
        onInput: (androidx.xr.scenecore.InputEvent) -> Unit,
    ) {
        if (closed) return
        val hitGuide = guide?.foreground(desktopRange, units)
        if (hitGuide == null || guide == null) {
            worldAxes.update(parent, null, submitSurface)
            originCollider?.let { state(it, "origin-collider").enabled(false) }
            originSphere?.let { state(it, "origin-sphere").enabled(false) }
            return
        }
        val sphere =
            originSphere
                ?: run {
                    var created: SurfaceEntity? = null
                    if (
                        !submitSurface(NativeTag("guides"), "origin-sphere") {
                            created = createOriginSphere()
                        }
                    )
                        return
                    created.also { originSphere = it } ?: return
                }
        val collider =
            originCollider
                ?: run {
                    var created: SurfaceEntity? = null
                    if (
                        !submitSurface(NativeTag("guides"), "origin-collider") {
                            val entity =
                                NativeJournal.native(
                                    NativeTag("guides"),
                                    "create",
                                    "target=origin-collider",
                                ) {
                                    SurfaceEntity.create(
                                        session,
                                        shape =
                                            SurfaceEntity.Shape.Quad(
                                                androidx.xr.runtime.math.FloatSize2d(1f, 1f)
                                            ),
                                        parent = null,
                                        superSampling = SurfaceEntity.SuperSampling.NONE,
                                        mediaBlendingMode =
                                            SurfaceEntity.MediaBlendingMode.TRANSPARENT,
                                    )
                                }
                            NativeJournal.native(
                                NativeTag("guides"),
                                "collider-attach",
                                "target=origin-collider",
                            ) {
                                check(
                                    entity.addComponent(NativeMonitorInput.create(session, onInput))
                                )
                            }
                            created = entity
                        }
                    )
                        return
                    created.also { originCollider = it } ?: return
                }
        val normal = vector(guide.viewer.position) - vector(hitGuide.near)
        val q = facingMagnifierRotation(hitGuide.near, guide.viewer, guide.rotation)
        val rotation = Quaternion.fromLookTowards(normal, vector(rotateVector(q, 0f, 1f, 0f)))
        state(sphere, "origin-sphere").apply {
            this.parent(parent)
            pose(Pose(vector(hitGuide.near), rotation))
            scale(hitGuide.gripRadius)
            enabled(true)
        }
        val hitCenter =
            (vector(hitGuide.near) + vector(guide.viewer.position) * .04f) * (1f / 1.04f)
        state(collider, "origin-collider").apply {
            this.parent(parent)
            pose(Pose(hitCenter, rotation))
            scale(Vector3(hitGuide.gripRadius * 2.65f, hitGuide.gripRadius * 2.65f, 1f))
            enabled(true)
        }
        worldAxes.update(parent, hitGuide, submitSurface)
    }

    @OptIn(androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi::class)
    private fun createOriginSphere(): SurfaceEntity {
        val entity =
            NativeJournal.native(NativeTag("guides"), "create", "target=origin-sphere") {
                SurfaceEntity.create(
                    session,
                    shape = nativeVideoMesh(layoutOriginSphereGeometry()),
                    parent = null,
                    superSampling = SurfaceEntity.SuperSampling.NONE,
                    mediaBlendingMode = SurfaceEntity.MediaBlendingMode.OPAQUE,
                )
            }
        state(entity, "origin-sphere").enabled(false)
        NativeJournal.native(
            NativeTag("guides"),
            "texture-size",
            "target=origin-sphere size=128x8",
        ) {
            entity.setSurfacePixelDimensions(IntSize2d(128, 8))
        }
        NativeJournal.native(NativeTag("guides"), "collider-disable", "target=origin-sphere") {
            SurfaceInput.disableCollider(entity)
        }
        val surface = entity.getSurface()
        val canvas = surface.lockCanvas(null)
        try {
            val paint = android.graphics.Paint()
            paint.shader =
                android.graphics.LinearGradient(
                    0f,
                    0f,
                    canvas.width.toFloat(),
                    0f,
                    intArrayOf(0xFF145674.toInt(), 0xFF55E6FF.toInt(), 0xFFE3FBFF.toInt()),
                    floatArrayOf(0f, .64f, 1f),
                    android.graphics.Shader.TileMode.CLAMP,
                )
            canvas.drawPaint(paint)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
        return entity
    }

    private fun newGroup(
        edgeCount: Int,
        submitModel: (NativeTag, String, () -> Unit) -> Boolean,
    ): Group? {
        var root: Entity? = null
        if (
            !submitModel(NativeTag("guides"), "guide-group-root") {
                NativeJournal.record(
                    NativeTag("guides"),
                    "create",
                    "target=guide-group parts=${edgeCount+4}",
                )
                root =
                    NativeJournal.native(NativeTag("guides"), "create", "target=guide-group-root") {
                        Entity.create(session, name = "Floatdesk grab guide")
                    }
            }
        )
            return null
        return root?.let {
            Group(it, state(it, "guide-group-root-${groups.size}"), mutableListOf())
        }
    }

    /** SplitEngine must settle each model material before the next model is submitted. */
    private fun growGroup(
        group: Group,
        edgeCount: Int,
        submitModel: (NativeTag, String, () -> Unit) -> Boolean,
    ) {
        val total = edgeCount + 4
        if (group.parts.size >= total) return
        val index = group.parts.size
        val model = if (index < edgeCount) 0 else 2 + (index - edgeCount) % 2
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
        if (group.parts.size == total) {
            group.readyAt =
                android.os.SystemClock.uptimeMillis() + VideoSurfaceTransactions.SettleMs
        }
    }

    fun update(
        parent: Entity,
        guides: List<GrabGuide>,
        desktopRange: Float? = null,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
        submitModel: (NativeTag, String, () -> Unit) -> Boolean,
    ) {
        if (closed) return
        val tethers = mutableListOf<Pair<FloatArray, FloatArray>>()
        val now = android.os.SystemClock.uptimeMillis()
        var allGuidesReady = true
        for ((index, guide) in guides.withIndex()) {
            // Retain a single outline pool across flat/curved transitions.
            // Replacing groups would repeatedly create and dispose material instances.
            val edgeCount = 24
            val outline =
                List(edgeCount) { edge ->
                    val fraction = edge.toFloat() * guide.outline.size / edgeCount
                    val from = fraction.toInt()
                    val a = guide.outline[from]
                    val b = guide.outline[(from + 1) % guide.outline.size]
                    FloatArray(3) { axis -> a[axis] + (b[axis] - a[axis]) * (fraction - from) }
                }
            val group =
                groups.getOrNull(index) ?: newGroup(edgeCount, submitModel)?.also { groups.add(it) }
            if (group == null) {
                allGuidesReady = false
                continue
            }
            group.state.parent(parent)
            growGroup(group, edgeCount, submitModel)
            if (group.parts.size < edgeCount + 4 || now < group.readyAt) {
                group.state.enabled(false)
                allGuidesReady = false
                continue
            }
            group.state.enabled(true)
            val unit = guide.unitsPerMeter
            for (edge in 0 until edgeCount) beam(
                group.parts[edge],
                outline[edge],
                outline[(edge + 1) % edgeCount],
                0.0025f * unit,
            )
            for (hand in 0..1) {
                val contact =
                    foregroundGuidePoint(
                        visibleGrabContact(guide.contacts[hand], guide.eye, unit),
                        guide.eye,
                        unit,
                        desktopRange,
                    )
                val pinch = foregroundGuidePoint(guide.pinches[hand], guide.eye, unit, desktopRange)
                tethers += contact to pinch
                point(group.parts[edgeCount + hand], pinch, .004f * unit)
                point(group.parts[edgeCount + 2 + hand], contact, .006f * unit)
            }
        }
        for (index in guides.size until groups.size) groups[index].state.enabled(false)
        val unit = guides.firstOrNull()?.unitsPerMeter ?: 1f
        val beamPairReady =
            (0..1).all { side -> aimBeams[side]?.let { (beamReadyAt[it] ?: 0L) <= now } == true }
        grabTethersActive = tethers.isNotEmpty() && allGuidesReady && beamPairReady
        grabTethersPending = guides.isNotEmpty() && !grabTethersActive
        if (grabTethersActive)
            updateGuideBeams(
                parent,
                tethers,
                aimBeams,
                "hand",
                .0022f * unit,
                1f,
                submitSurface,
                allowAllocation = false,
            )
    }

    private fun ink(
        geometry: VideoGeometry,
        color: Int,
        target: String,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
    ): SurfaceEntity? = ink({ nativeVideoMesh(geometry) }, color, target, submitSurface)

    @OptIn(androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi::class)
    private fun ink(
        shape: () -> SurfaceEntity.Shape,
        color: Int,
        target: String,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
    ): SurfaceEntity? {
        val now = android.os.SystemClock.uptimeMillis()
        if (now < nextInkAllocation) return null
        nextInkAllocation = now + 90L
        var created: SurfaceEntity? = null
        if (
            !submitSurface(NativeTag("guides"), target) {
                val entity =
                    NativeJournal.native(NativeTag("guides"), "create", "target=$target") {
                        SurfaceEntity.create(
                            session,
                            shape = shape(),
                            parent = null,
                            superSampling = SurfaceEntity.SuperSampling.NONE,
                            mediaBlendingMode = SurfaceEntity.MediaBlendingMode.TRANSPARENT,
                        )
                    }
                if (
                    !NativeJournal.native(
                        NativeTag("guides"),
                        "collider-disable",
                        "target=$target",
                    ) {
                        SurfaceInput.disableCollider(entity)
                    }
                ) {
                    NativeJournal.native(
                        NativeTag("guides"),
                        "dispose",
                        "target=$target failed=true",
                    ) {
                        entity.dispose()
                    }
                    return@submitSurface
                }
                NativeJournal.native(NativeTag("guides"), "texture-size", "target=$target") {
                    entity.setSurfacePixelDimensions(IntSize2d(16, 8))
                }
                val surface = entity.getSurface()
                val canvas = surface.lockCanvas(null)
                try {
                    canvas.drawColor(color, android.graphics.PorterDuff.Mode.SRC)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                created = entity
            }
        )
            return null
        val entity = created ?: return null
        // Keep a newly-created beam unattached until its material has settled.
        val readyAt = android.os.SystemClock.uptimeMillis() + VideoSurfaceTransactions.SettleMs
        beamReadyAt[entity] = readyAt
        NativeJournal.record(
            NativeTag("guides"),
            "surface-settle",
            "target=$target ready_at=$readyAt",
        )
        return entity
    }

    private fun hideBeam(entity: SurfaceEntity, target: String) {
        if (android.os.SystemClock.uptimeMillis() < (beamReadyAt[entity] ?: 0L)) return
        beamState(entity, target).enabled(false)
    }

    fun updateRays(
        parent: Entity,
        rays: Map<String, Pair<FloatArray, FloatArray>>,
        unitsPerMeter: Float,
        dimmed: Boolean,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
    ) {
        if (closed) return
        val sides = rays.keys.toSortedSet()
        val now = android.os.SystemClock.uptimeMillis()
        if (sides != lastAimRaySides || now - lastAimRayTraceAt >= 1000L) {
            lastAimRaySides = sides
            lastAimRayTraceAt = now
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
        // Warm both sides while idle so a two-hand preview never allocates a new
        // material-backed beam after hiding the ordinary aim rays.
        for (index in 0..1) {
            if (index in aimBeams) continue
            val target = "hand-beam-${if(index==0)"left" else "right"}"
            val created =
                ink(
                    beamGeometry,
                    if (index == 0) 0xCC50E8FF.toInt() else 0xCCC386FF.toInt(),
                    target,
                    submitSurface,
                ) ?: continue
            aimBeams[index] = created
            NativeJournal.record(
                NativeTag("guides"),
                "beam-prewarmed",
                "target=$target entity=${System.identityHashCode(created)}",
            )
        }
        if (grabTethersActive || grabTethersPending) return
        val slots = listOf("LEFT", "RIGHT").map(rays::get)
        updateGuideBeams(
            parent,
            slots,
            aimBeams,
            "hand",
            .0014f * unitsPerMeter,
            if (dimmed) .32f else .70f,
            submitSurface,
        )
    }

    private fun updateGuideBeams(
        parent: Entity,
        rays: List<Pair<FloatArray, FloatArray>?>,
        entities: MutableMap<Int, SurfaceEntity>,
        role: String,
        width: Float,
        alpha: Float,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
        allowAllocation: Boolean = true,
    ) {
        for ((index, ray) in rays.withIndex()) {
            val target = "hand-beam-${if(index==0)"left" else "right"}"
            if (ray == null) {
                entities[index]?.let { hideBeam(it, target) }
                continue
            }
            val from = vector(ray.first)
            val to = vector(ray.second)
            val delta = to - from
            if (delta.length < .00001f) {
                entities[index]?.let { hideBeam(it, target) }
                continue
            }
            val existing = entities[index]
            if (existing == null && !allowAllocation) continue
            val entity =
                if (existing != null) existing
                else {
                    val created =
                        ink(
                            beamGeometry,
                            if (index % 2 == 0) 0xCC50E8FF.toInt() else 0xCCC386FF.toInt(),
                            target,
                            submitSurface,
                        )
                    if (created == null) {
                        if (deferredBeamAllocations.add(target))
                            NativeJournal.record(
                                NativeTag("guides"),
                                "beam-allocation-deferred",
                                "purpose=$role target=$target",
                            )
                        continue
                    }
                    entities[index] = created
                    NativeJournal.record(
                        NativeTag("guides"),
                        "beam-allocated",
                        "target=$target entity=${System.identityHashCode(created)}",
                    )
                    created
                }
            if (android.os.SystemClock.uptimeMillis() < (beamReadyAt[entity] ?: 0L)) continue
            if (deferredBeamAllocations.remove(target))
                NativeJournal.record(
                    NativeTag("guides"),
                    "beam-allocation-ready",
                    "target=$target entity=${System.identityHashCode(entity)}",
                )
            beamState(entity, target).apply {
                this.parent(parent)
                pose(Pose((from + to) * .5f, Quaternion.fromRotation(Vector3.Right, delta)))
                scale(Vector3(delta.length, width, width))
                alpha(alpha)
                enabled(true)
            }
        }
        entities.forEach { (index, entity) ->
            if (index >= rays.size)
                beamState(entity, "hand-beam-${if(index==0)"left" else "right"}").enabled(false)
        }
    }

    private fun vector(value: FloatArray) = Vector3(value[0], value[1], value[2])

    private fun beam(entity: GltfModelEntity, from: FloatArray, to: FloatArray, width: Float) {
        val a = vector(from)
        val b = vector(to)
        val delta = b - a
        if (delta.length < 1e-6f) {
            state(entity).enabled(false)
            return
        }
        state(entity).enabled(true)
        state(entity).pose(Pose((a + b) * 0.5f, Quaternion.fromRotation(Vector3.Right, delta)))
        // A glTF node's public localScale supports nonuniform scale without restricted entity APIs.
        val node = entity.nodes.first()
        val scale = Vector3(delta.length, width, width)
        if (node.localScale != scale) node.localScale = scale
    }

    private fun point(entity: GltfModelEntity, position: FloatArray, radius: Float) {
        entity.setPose(Pose(vector(position)))
        entity.setScale(radius)
    }

    /** Hide and unparent a marker. It is not disposed: SceneCore may still hold its material. */
    private fun detach(entity: SurfaceEntity, target: String) {
        if (entity.isDisposed) return
        NativeJournal.enabled(NativeTag("guides"), target, false) { entity.setEnabled(false) }
        NativeJournal.native(NativeTag("guides"), "parent", "target=$target attached=false") {
            entity.parent = null
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        NativeJournal.record(
            NativeTag("guides"),
            "dispose",
            "target=all groups=${groups.size} beams=${aimBeams.size}",
        )
        worldAxes.close()
        originCollider?.let { detach(it, "origin-collider") }
        originCollider = null
        originSphere?.let { detach(it, "origin-sphere") }
        originSphere = null
        nodeStates.clear()
        groups.forEach { group ->
            if (!group.root.isDisposed)
                NativeJournal.native(NativeTag("guides"), "dispose", "target=guide-group-root") {
                    group.root.dispose()
                }
        }
        aimBeams.forEach { (index, beam) ->
            if (!beam.isDisposed) {
                val target = "hand-beam-${if(index==0)"left" else "right"}"
                NativeJournal.native(
                    NativeTag("guides"),
                    "parent",
                    "target=$target attached=false",
                ) {
                    beam.parent = null
                }
                NativeJournal.native(NativeTag("guides"), "dispose", "target=$target") {
                    beam.dispose()
                }
            }
        }
        aimBeams.clear()
        groups.clear()
        if (
            session.lifecycleOwner.lifecycle.currentState !=
                androidx.lifecycle.Lifecycle.State.DESTROYED
        )
            NativeJournal.native(NativeTag("guides"), "gltf-release", "models=${models.size}") {
                models.forEach { it.close() }
            }
    }

    companion object {
        private val beamGeometry =
            VideoGeometry(
                floatArrayOf(
                    -.5f,
                    -.5f,
                    -.5f,
                    -.5f,
                    .5f,
                    -.5f,
                    .5f,
                    .5f,
                    -.5f,
                    .5f,
                    -.5f,
                    -.5f,
                    -.5f,
                    -.5f,
                    .5f,
                    -.5f,
                    .5f,
                    .5f,
                    .5f,
                    .5f,
                    .5f,
                    .5f,
                    -.5f,
                    .5f,
                ),
                FloatArray(16) { .5f },
                intArrayOf(
                    0,
                    1,
                    2,
                    0,
                    2,
                    3,
                    4,
                    6,
                    5,
                    4,
                    7,
                    6,
                    0,
                    4,
                    5,
                    0,
                    5,
                    1,
                    3,
                    2,
                    6,
                    3,
                    6,
                    7,
                    1,
                    5,
                    6,
                    1,
                    6,
                    2,
                    0,
                    3,
                    7,
                    0,
                    7,
                    4,
                ),
            )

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
                if (
                    session.lifecycleOwner.lifecycle.currentState !=
                        androidx.lifecycle.Lifecycle.State.DESTROYED
                )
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
