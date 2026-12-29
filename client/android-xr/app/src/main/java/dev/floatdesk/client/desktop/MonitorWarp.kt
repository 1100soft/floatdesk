package dev.floatdesk.client.desktop

import android.annotation.SuppressLint
import android.util.Log
import android.view.Surface
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.PixelDensity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.scene
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.VideoCutout
import dev.floatdesk.client.geometry.clippedVideoGeometry
import dev.floatdesk.client.geometry.desktopSphericalMesh
import dev.floatdesk.client.geometry.eventMatrixHit
import dev.floatdesk.client.geometry.monitorProjectionCenter
import dev.floatdesk.client.geometry.sphericalViewFocus
import dev.floatdesk.client.geometry.surfaceInputHit
import dev.floatdesk.client.geometry.videoCoverageIsFull
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.surface.CurvedMonitorInput
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeMonitorInput
import dev.floatdesk.client.surface.NativeNodeState
import dev.floatdesk.client.surface.NativeSurfaceLifecycle
import dev.floatdesk.client.surface.NativeSurfaceState
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.NativeVideoPort
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.RetainedSurfaceShapes
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.journalShape
import dev.floatdesk.client.surface.liveOrNull
import dev.floatdesk.client.surface.nativeShapeUploadBytes
import dev.floatdesk.client.surface.nativeVideoMesh
import dev.floatdesk.client.surface.pointerEventContinues
import dev.floatdesk.client.surface.surfaceInputRay
import dev.floatdesk.client.surface.toWorkspacePose
import dev.floatdesk.client.surface.traceNativeDrag
import dev.floatdesk.client.surface.updateSurfaceAimingIcon
import dev.floatdesk.client.workspace.MonitorPlacement

/** Keep Compose's flat surface/handles; give curved video an independently owned native canvas. */
@OptIn(androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi::class)
internal class MonitorWarp(
    private val journalKey: String = "desktop",
    private val detachOutput: (Surface) -> Unit = {},
    private val retireSurface: (NativeTag, () -> Unit) -> Unit = { _, retire -> retire() },
) : AutoCloseable {
    var mesh: MonitorMesh? = null
        private set

    val needsCurvedSurface
        get() = retainedCurved == null

    private var curvedGeneration = 0
    private val curvedLifecycle = NativeSurfaceLifecycle { tag(true) }
    private var curvedOutput: Surface? = null

    private fun tag(curved: Boolean = mesh != null) =
        NativeTag(journalKey, generation = curvedGeneration, curved = curved)

    private fun Entity.show(target: String, value: Boolean) =
        NativeJournal.enabled(tag(target == "curved"), target, value) { setEnabled(value) }

    private var qualitySize: Pair<Int, Int>? = null
    private var pixelTarget: SurfaceEntity? = null
    private var pixelSize: Pair<Int, Int>? = null

    fun qualityResolution(size: Pair<Int, Int>?): Boolean {
        if (qualitySize == size) return false
        qualitySize = size
        return true
    }

    private fun applyPixels(target: SurfaceEntity, placement: MonitorPlacement) {
        val size = qualitySize ?: (placement.pixelWidth to placement.pixelHeight)
        if (pixelTarget !== target || pixelSize != size) {
            NativeJournal.native(
                tag(target !== input),
                "texture-size",
                "size=${size.first}x${size.second}",
            ) {
                target.setSurfacePixelDimensions(
                    androidx.xr.runtime.math.IntSize2d(size.first, size.second)
                )
            }
            pixelTarget = target
            pixelSize = size
        }
    }

    private var input: SurfaceEntity? = null
    val coordinateParent: Entity?
        get() = input?.parent

    private var live: SurfaceEntity? = null
    private var retainedCurved: SurfaceEntity? = null
    private var countRetiredCurved: ((Boolean) -> Unit)? = null
    private var curvedState: NativeNodeState? = null

    private var videoOrigin = Vector3.Zero
    private var appliedCutouts: List<VideoCutout> = emptyList()

    private fun syncCurvedPose(original: SurfaceEntity) {
        curvedState?.let {
            it.parent(original.parent)
            it.pose(original.getPose().compose(Pose(videoOrigin * original.getScale())))
            it.scale(original.getScale())
        }
    }

    private var flatWidth = 0f
    private var flatHeight = 0f
    private var appliedShape: SurfaceEntity.Shape? = null
    // Native rendering may consume direct mesh buffers after the Java setter returns.
    private val recentShapes = RetainedSurfaceShapes()
    private var interaction: InteractableComponent? = null
    private val sequences = mutableSetOf<String>()
    private var curvedInput: CurvedMonitorInput? = null
    private var curvedInputPlacement: NativeNodeState? = null
    private var inputPointer: SpatialPointerComponent? = null
    private var ownsInputPointer = false
    private var inputListener: ((InputEvent) -> Unit)? = null
    private var shown = true

    fun setVisible(visible: Boolean) {
        if (shown == visible) return
        shown = visible
        if (!visible) curvedLifecycle.hide()
        applyVisibility()
    }

    private fun applyVisibility() {
        input?.show("flat", shown && mesh == null)
        if (live !== input) curvedState?.enabled(shown)
        curvedInputPlacement?.enabled(shown && mesh != null)
    }

    private var ownerEnabled = true
    private var directInteraction = false
    private var screenRects = floatArrayOf(0f, 0f, 1f, 1f)
    private var spacing = 0f
    private var presentationDirty = true
    private var focus: FloatArray? = null
    private var referenceMesh: MonitorMesh? = null
    val gazeReference: MonitorMesh?
        get() = if (mesh == null) null else referenceMesh ?: mesh

    private var projectionUpdatedAt = 0L
    private var geometryUpdatedAt = 0L
    private var geometryLoggedAt: Long? = null
    private var appliedMinimumRadius = 0f

    fun presentation(rects: FloatArray, inset: Float) {
        if (!screenRects.contentEquals(rects) || spacing != inset) {
            screenRects = rects.copyOf()
            spacing = inset
            presentationDirty = true
        }
    }

    @SuppressLint("RestrictedApi")
    private fun videoShape(
        width: Float,
        height: Float,
        sphere: MonitorMesh?,
        origin: Vector3 = Vector3.Zero,
        cutouts: List<VideoCutout> = emptyList(),
    ): SurfaceEntity.Shape {
        if (
            sphere == null &&
                cutouts.isEmpty() &&
                (!RenderPolicy.CustomMeshes || videoCoverageIsFull(screenRects, spacing))
        )
            return SurfaceEntity.Shape.Quad(FloatSize2d(width, height))
        val masked = clippedVideoGeometry(width, height, sphere, screenRects, spacing, cutouts)
        val geometry =
            if (masked.indices.isEmpty() && cutouts.isNotEmpty())
                clippedVideoGeometry(width, height, sphere, screenRects, spacing)
            else masked
        val valid =
            geometry.indices.isNotEmpty() &&
                geometry.positions.size % 3 == 0 &&
                geometry.texCoords.size * 3 == geometry.positions.size * 2 &&
                geometry.indices.size % 3 == 0 &&
                geometry.positions.all { it.isFinite() } &&
                geometry.texCoords.all { it.isFinite() } &&
                geometry.indices.all { it >= 0 && it < geometry.positions.size / 3 }
        if (!valid) return SurfaceEntity.Shape.Quad(FloatSize2d(.00001f, .00001f))
        if (origin != Vector3.Zero) {
            val offset = floatArrayOf(origin.x, origin.y, origin.z)
            val shifted =
                FloatArray(geometry.positions.size) { i -> geometry.positions[i] - offset[i % 3] }
            return nativeVideoMesh(geometry.copy(positions = shifted))
        }
        return nativeVideoMesh(geometry)
    }

    private var hoverWindow = 0L
    private val hoverActions = mutableMapOf<String, Int>()
    private val hoverCounts = mutableMapOf<String, Int>()
    private val hoverLast = mutableMapOf<String, Long>()
    private var hoverGap = 0L
    val outputSurface: Surface?
        get() = live?.getSurface()

    val displayEntity: SurfaceEntity?
        get() = input

    fun noteOutputBound(surface: Surface) {
        if (mesh != null && outputSurface === surface) {
            check(curvedLifecycle.attachProducer())
            curvedOutput = surface
        } else if (curvedOutput != null) {
            curvedLifecycle.producerDetached()
            curvedLifecycle.hide()
            curvedOutput = null
        }
    }

    fun noteOutputDetached(surface: Surface) {
        if (curvedOutput === surface) {
            curvedLifecycle.producerDetached()
            curvedOutput = null
        }
    }

    fun notePresented(surface: Surface) {
        if (outputSurface !== surface) return
        if (curvedOutput === surface && shown) check(curvedLifecycle.present())
        NativeJournal.record(tag(), "presented", "surface=${System.identityHashCode(surface)}")
    }

    fun submittedGeometry(): SubmittedDesktop? {
        val pose = input?.liveOrNull()?.getPose()?.toWorkspacePose() ?: return null
        if (!shown || flatWidth <= 0f || flatHeight <= 0f) return null
        return SubmittedDesktop(pose, flatWidth, flatHeight, mesh)
    }

    fun matchesSize(placement: MonitorPlacement) =
        flatWidth == placement.physicalWidthM &&
            flatHeight == placement.physicalHeightM &&
            (mesh?.center?.contentEquals(projectionCenter(placement)) ?: true)

    private fun projectionCenter(placement: MonitorPlacement) =
        monitorProjectionCenter(
            placement.physicalWidthM,
            placement.physicalHeightM,
            placement.viewCenterU,
            placement.viewCenterV,
        )

    @SuppressLint("RestrictedApi")
    suspend fun syncCurvedInput(session: Session) {
        val sphere = mesh
        if (!shown) {
            input?.show("flat", false)
            if (live !== input) live?.show("curved", false)
            curvedInputPlacement?.enabled(false)
            return
        }
        if (sphere == null) {
            curvedInputPlacement?.enabled(false)
            input?.show("flat", true)
            if (!directInteraction)
                interaction?.let { component ->
                    NativeJournal.native(tag(false), "collider-attach", "target=flat") {
                        check(input?.addComponent(component) == true)
                    }
                    directInteraction = true
                }
            return
        }
        input?.show("flat", false)
        if (directInteraction) {
            interaction?.let {
                NativeJournal.native(tag(), "collider-detach", "target=flat") {
                    input?.removeComponent(it)
                }
            }
            directInteraction = false
        }
        val owner = input ?: return
        val inputParent = owner.parent ?: return
        fun place() {
            curvedInputPlacement?.apply {
                parent(inputParent)
                pose(owner.getPose())
                scale(owner.getScale())
                enabled(shown)
            }
        }
        curvedInput?.let {
            if (it.mesh !== sphere) it.update(sphere)
            place()
            return
        }
        val target = live ?: return
        val listener = inputListener ?: return
        val next =
            CurvedMonitorInput.create(
                session,
                inputParent,
                sphere,
                tag = tag(),
                listener = listener,
            )
        // Loading suspends. A monitor removal/resize can close this owner meanwhile.
        if (input !== owner || live !== target || mesh !== sphere) {
            next.close()
            return
        }
        val old = curvedInput
        check(curvedLifecycle.attachInput())
        curvedInput = next
        curvedInputPlacement = NativeNodeState(next.entity, tag(), "collider")
        place()
        old?.close()
        input?.show("flat", false)
    }

    @SuppressLint("RestrictedApi")
    private fun applyShape(
        target: SurfaceEntity,
        shape: SurfaceEntity.Shape,
        detail: () -> String = { "" },
    ) {
        if (target.isDisposed) return
        if (target === live && appliedShape === shape) return
        recentShapes.retain(shape)
        journalShape(tag(target !== input), shape, detail)
        target.shape = shape
        appliedShape = shape
    }

    @SuppressLint("RestrictedApi")
    fun attach(
        session: Session,
        inputSurface: Surface,
        placement: MonitorPlacement,
        density: PixelDensity? = null,
        onEvent: ((SpatialInputEvent) -> Unit)? = null,
        onHover: ((String, FloatArray?, FloatArray?, Float, Float) -> Unit)? = null,
        forwardGaze: () -> Boolean = { false },
        hideHandMarker: () -> Boolean = { false },
    ): Surface {
        close()
        val target =
            session.scene.getEntitiesOfType(SurfaceEntity::class.java).firstOrNull {
                it.getSurface() === inputSurface
            } ?: error("Could not find monitor input entity")
        Log.i(
            "Floatdesk",
            "desktop surface attached ${placement.physicalWidthM}x${placement.physicalHeightM}",
        )
        NativeJournal.record(
            NativeTag(journalKey),
            "surface-attach",
            "target=flat extent=${placement.physicalWidthM}x${placement.physicalHeightM}",
        )
        // onSurfaceCreated can run while the system renderer is transitioning.
        // Size the texture from the resumed frame loop, never synchronously here.
        target.mediaBlendingMode = SurfaceEntity.MediaBlendingMode.OPAQUE
        input = target
        ownerEnabled = target.isEnabled(false)
        live = target
        flatWidth = placement.physicalWidthM
        flatHeight = placement.physicalHeightM
        if (density != null && onEvent != null) {
            val listener: (InputEvent) -> Unit = listener@{ event ->
                if (input !== target)
                    return@listener // Ignore callbacks queued before detach/reconnect.
                val expected = if (mesh != null) curvedInput?.entity else target
                // Decorative surfaces can appear before the actual monitor in the hit stack.
                // Keep the native monitor hit and its matrix together instead of using the front
                // hit.
                val info =
                    event.hitInfoList.firstOrNull { it.inputEntity === expected }
                        ?: event.hitInfoList.firstOrNull()
                val gazeSource = event.source == InputEvent.Source.GAZE_AND_GESTURE
                if (info?.inputEntity === expected)
                    updateSurfaceAimingIcon(
                        expected,
                        gazeSource || hideHandMarker() && event.source == InputEvent.Source.HANDS,
                    )
                val pointerSide = event.pointerType.toString()
                val side =
                    when {
                        gazeSource -> "GAZE"
                        pointerSide == "DEFAULT" && pointerEventContinues(event.action) ->
                            sequences.singleOrNull() ?: pointerSide
                        else -> pointerSide
                    }
                if (gazeSource && event.action == InputEvent.Action.CANCEL) {
                    onHover?.invoke(side, null, null, flatWidth, flatHeight)
                    sequences.remove(side)
                    return@listener
                }
                if (
                    event.action == InputEvent.Action.HOVER_ENTER ||
                        event.action == InputEvent.Action.HOVER_MOVE ||
                        event.action == InputEvent.Action.HOVER_EXIT
                ) {
                    if (event.source == InputEvent.Source.HANDS || gazeSource) {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (hoverWindow == 0L) hoverWindow = now
                        hoverLast.put(side, now)?.let { hoverGap = maxOf(hoverGap, now - it) }
                        hoverCounts[side] = (hoverCounts[side] ?: 0) + 1
                        val action = event.action.toString()
                        hoverActions[action] = (hoverActions[action] ?: 0) + 1
                        if (now - hoverWindow >= 5000) {
                            Log.i(
                                "Floatdesk",
                                "native hover counts=$hoverCounts windowMs=${now-hoverWindow} maxGapMs=$hoverGap actions=$hoverActions curved=${mesh!=null}",
                            )
                            hoverWindow = now
                            hoverCounts.clear()
                            hoverActions.clear()
                            hoverGap = 0
                        }
                        if (
                            event.action == InputEvent.Action.HOVER_EXIT &&
                                info != null &&
                                info.inputEntity !== expected
                        )
                            return@listener
                        val hoverHit = info?.hitPosition
                        val point =
                            if (
                                event.action != InputEvent.Action.HOVER_EXIT &&
                                    info?.inputEntity === expected &&
                                    hoverHit != null
                            )
                                eventMatrixHit(
                                    floatArrayOf(hoverHit.x, hoverHit.y, hoverHit.z),
                                    info.transform.data,
                                    flatWidth,
                                    flatHeight,
                                    mesh,
                                    target.getScale(Space.ACTIVITY),
                                    rayDirection =
                                        if (mesh != null)
                                            floatArrayOf(
                                                event.direction.x,
                                                event.direction.y,
                                                event.direction.z,
                                            )
                                        else null,
                                    rayOrigin =
                                        floatArrayOf(
                                            event.origin.x,
                                            event.origin.y,
                                            event.origin.z,
                                        ),
                                )
                            else null
                        if (event.action != InputEvent.Action.HOVER_EXIT) {
                            val result =
                                if (point != null) "RESOLVED"
                                else if (info?.inputEntity === expected) "UNRESOLVED"
                                else "OTHER_TARGET"
                            hoverActions[result] = (hoverActions[result] ?: 0) + 1
                        }
                        val flat = point?.let { mesh?.unproject(it) ?: it }
                        onHover?.invoke(side, point, flat, flatWidth, flatHeight)
                    }
                    return@listener
                }
                if (event.action == InputEvent.Action.DOWN) {
                    if (info?.inputEntity !== expected || expected == null) {
                        Log.i(
                            "Floatdesk",
                            "monitor rejected DOWN side=$side hits=${event.hitInfoList.size} expected=${expected?.javaClass?.simpleName} entities=${event.hitInfoList.map { it.inputEntity.javaClass.simpleName }}",
                        )
                        return@listener
                    }
                    sequences.add(side)
                }
                if (side !in sequences && (side != "DEFAULT" || sequences.isEmpty()))
                    return@listener
                val hit = info?.hitPosition
                val inputScale = target.getScale(Space.ACTIVITY)
                // Hit position includes the activity root's scale; HitInfo.transform does not.
                val local =
                    (if (info != null && hit != null)
                        eventMatrixHit(
                            floatArrayOf(hit.x, hit.y, hit.z),
                            info.transform.data,
                            flatWidth,
                            flatHeight,
                            mesh,
                            inputScale,
                            rayDirection =
                                if (mesh != null)
                                    floatArrayOf(
                                        event.direction.x,
                                        event.direction.y,
                                        event.direction.z,
                                    )
                                else null,
                            rayOrigin =
                                floatArrayOf(event.origin.x, event.origin.y, event.origin.z),
                        )
                    else null)
                        ?: if (
                            event.action == InputEvent.Action.MOVE ||
                                event.action == InputEvent.Action.UP
                        )
                            target.parent?.let { parent ->
                                surfaceInputHit(
                                    surfaceInputRay(session, parent, event),
                                    target.getPose().toWorkspacePose(),
                                    flatWidth,
                                    flatHeight,
                                    mesh,
                                )
                            }
                        else null
                if (event.action == InputEvent.Action.DOWN) {
                    Log.i(
                        "Floatdesk",
                        "native event contact=${local?.contentToString()} inputScale=$inputScale hit=$hit matrix=${info?.transform?.data?.contentToString()}",
                    )
                }
                if (event.source == InputEvent.Source.HANDS || gazeSource) {
                    val point = if (event.action == InputEvent.Action.CANCEL) null else local
                    // A release can omit HitInfo; keep a still-hovered gaze target for repeated
                    // taps.
                    val flat = point?.let { mesh?.unproject(it) ?: it }
                    if (
                        event.source == InputEvent.Source.HANDS &&
                            (event.action == InputEvent.Action.DOWN ||
                                pointerEventContinues(event.action))
                    ) {
                        traceNativeDrag(
                            journalKey,
                            side,
                            event.action.toString(),
                            event.timestamp.toString(),
                            info != null,
                            hit != null,
                            flat?.let { it[0] / flatWidth + .5f },
                            flat?.let { .5f - it[1] / flatHeight },
                        )
                    }
                    if (!gazeSource || point != null)
                        onHover?.invoke(side, point, flat, flatWidth, flatHeight)
                }
                if (gazeSource && !forwardGaze()) {
                    if (
                        event.action == InputEvent.Action.UP ||
                            event.action == InputEvent.Action.CANCEL
                    )
                        sequences.remove(side)
                    return@listener
                }
                fun pixels(v: Vector3) =
                    Vector3(
                        density.convertMetersToPixels(v.x),
                        density.convertMetersToPixels(v.y),
                        density.convertMetersToPixels(v.z),
                    )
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
                if (
                    event.action == InputEvent.Action.UP || event.action == InputEvent.Action.CANCEL
                ) {
                    if (side == "DEFAULT") sequences.clear() else sequences.remove(side)
                }
            }
            inputListener = listener
            val component = NativeMonitorInput.create(session, listener)
            NativeJournal.native(tag(false), "collider-attach", "target=flat") {
                check(target.addComponent(component)) { "Could not attach native monitor input" }
            }
            interaction = component
            val existingPointer =
                target.getComponentsOfType(SpatialPointerComponent::class.java).firstOrNull()
            val pointer =
                existingPointer
                    ?: SpatialPointerComponent.create(session).also {
                        NativeJournal.native(tag(false), "pointer-attach", "target=flat") {
                            check(target.addComponent(it))
                        }
                    }
            pointer.spatialPointerIcon = SpatialPointerIcon.NONE
            inputPointer = pointer
            ownsInputPointer = existingPointer == null
            directInteraction = true
        }
        applyVisibility()
        return inputSurface
    }

    @SuppressLint("RestrictedApi") // CustomMesh is available in the pinned SceneCore 1.0 runtime.
    fun update(
        session: Session,
        root: Entity,
        eye: FloatArray?,
        placement: MonitorPlacement,
        enabled: Boolean,
        held: Boolean,
        forceUpdate: Boolean = false,
        viewDirection: FloatArray? = null,
        freezeProjection: Boolean = held,
        viewFocus: FloatArray? = null,
        submitShape: ((Long, () -> Unit) -> Boolean)? = null,
        minGeometryIntervalMs: Long = 80,
        minimumGeometryRadius: Float = 0f,
        cutouts: List<VideoCutout> = emptyList(),
    ) {
        val original = input ?: return
        if (enabled == (mesh != null)) live?.let { applyPixels(it, placement) }
        if (live !== original) syncCurvedPose(original)
        // A captured shape must remain rigid while either contact is held.
        val modeChanged = enabled != (mesh != null)
        if (held && !forceUpdate && !modeChanged) return
        val candidateViewer = eye?.let {
            viewerInMonitor(it, placement.pose.position, placement.pose.rotation)
        }
        val referenceCenter = projectionCenter(placement)
        val viewer =
            candidateViewer?.takeIf { p ->
                p.all { it.isFinite() } &&
                    (0..2).sumOf {
                        val d = p[it] - referenceCenter[it]
                        (d * d).toDouble()
                    } > 1e-8
            } ?: mesh?.eye?.takeIf { forceUpdate }
        // A sphere is valid beside/behind its reference plane. A planar z threshold
        // froze it at an old eye position after off-center enlargement or rotation.
        if (enabled && viewer == null) return
        val usable = enabled
        if (!usable) {
            if (
                presentationDirty ||
                    mesh != null ||
                    flatWidth != placement.physicalWidthM ||
                    flatHeight != placement.physicalHeightM ||
                    cutouts != appliedCutouts
            ) {
                val shape =
                    videoShape(
                        placement.physicalWidthM,
                        placement.physicalHeightM,
                        null,
                        cutouts = cutouts,
                    )
                if (
                    submitShape != null &&
                        !submitShape(nativeShapeUploadBytes(shape)) { applyShape(original, shape) }
                )
                    return
                if (submitShape == null) applyShape(original, shape)
                appliedCutouts = cutouts
                flatWidth = placement.physicalWidthM
                flatHeight = placement.physicalHeightM
                mesh = null
                focus = null
                presentationDirty = false
            }
            if (live !== original) {
                curvedInputPlacement?.enabled(false)
                curvedState?.enabled(false)
                curvedState?.parent(null)
                live = original
            }
            applyVisibility()
            applyPixels(original, placement)
            return
        }
        if (live !== original) live?.let { applyPixels(it, placement) }
        if (viewer == null) return
        val previous = mesh
        val now = android.os.SystemClock.uptimeMillis()
        // Coalesce size/focus updates before allocating another native shape.
        if (
            previous != null &&
                now - geometryUpdatedAt < minGeometryIntervalMs &&
                (submitShape != null ||
                    !forceUpdate &&
                        !presentationDirty &&
                        matchesSize(placement) &&
                        (viewDirection != null || viewFocus != null))
        )
            return
        val center = projectionCenter(placement)
        var reference = referenceMesh
        if (
            reference == null ||
                reference.width != placement.physicalWidthM ||
                reference.height != placement.physicalHeightM ||
                !reference.center.contentEquals(center) ||
                viewer.indices.any { kotlin.math.abs(viewer[it] - reference!!.eye[it]) > .01f }
        ) {
            val prior = reference
            val sameAnchor =
                prior != null &&
                    kotlin.math.abs(
                        prior.center[0] / prior.width - center[0] / placement.physicalWidthM
                    ) < .000001f &&
                    kotlin.math.abs(
                        prior.center[1] / prior.height - center[1] / placement.physicalHeightM
                    ) < .000001f
            focus =
                if (sameAnchor)
                    focus?.let {
                        floatArrayOf(
                            it[0] * placement.physicalWidthM / prior!!.width,
                            it[1] * placement.physicalHeightM / prior.height,
                        )
                    } ?: center.copyOf(2)
                else center.copyOf(2)
            reference =
                MonitorMesh(
                    placement.physicalWidthM,
                    placement.physicalHeightM,
                    viewer,
                    focus = center.copyOf(2),
                    center = center,
                )
            referenceMesh = reference
        }
        if (
            !freezeProjection &&
                (viewFocus != null || eye != null && viewDirection != null) &&
                (previous == null || now - projectionUpdatedAt >= 50)
        ) {
            if (viewFocus != null && viewFocus.size == 2 && viewFocus.all { it.isFinite() }) {
                // The shared gaze target was already filtered against the stable reference sphere.
                focus =
                    floatArrayOf(
                        ((viewFocus[0] - .5f) * placement.physicalWidthM).coerceIn(
                            -reference!!.width * .5f,
                            reference.width * .5f,
                        ),
                        ((.5f - viewFocus[1]) * placement.physicalHeightM).coerceIn(
                            -reference.height * .5f,
                            reference.height * .5f,
                        ),
                    )
            } else if (eye != null && viewDirection != null) {
                val endpoint =
                    viewerInMonitor(
                        FloatArray(3) { eye[it] + viewDirection[it] },
                        placement.pose.position,
                        placement.pose.rotation,
                    )
                sphericalViewFocus(reference!!, FloatArray(3) { endpoint[it] - viewer[it] })?.let {
                    desired ->
                    val next =
                        floatArrayOf(
                            desired[0].coerceIn(-reference.width * .5f, reference.width * .5f),
                            desired[1].coerceIn(-reference.height * .5f, reference.height * .5f),
                        )
                    val old = focus
                    focus =
                        if (old == null) next
                        else FloatArray(2) { old[it] + .35f * (next[it] - old[it]) }
                }
            }
            projectionUpdatedAt = now
        }
        val selectedFocus =
            focus?.let {
                floatArrayOf(
                    it[0].coerceIn(-reference!!.width * .5f, reference.width * .5f),
                    it[1].coerceIn(-reference.height * .5f, reference.height * .5f),
                )
            } ?: center.copyOf(2)
        val focusChanged =
            (previous?.focus == null ||
                (0..1).any { kotlin.math.abs(selectedFocus[it] - previous.focus!![it]) > .001f })
        val foregroundIntrusion =
            previous != null &&
                minimumGeometryRadius > appliedMinimumRadius + .001f &&
                previous.innerRadius + .001f < minimumGeometryRadius
        val changed =
            cutouts != appliedCutouts ||
                foregroundIntrusion ||
                focusChanged ||
                previous?.center?.contentEquals(center) != true ||
                presentationDirty ||
                previous == null ||
                previous.width != placement.physicalWidthM ||
                previous.height != placement.physicalHeightM ||
                viewer.indices.any { kotlin.math.abs(viewer[it] - previous.eye[it]) > 0.01f }
        if (changed) {
            val next =
                desktopSphericalMesh(
                    placement.physicalWidthM,
                    placement.physicalHeightM,
                    viewer,
                    center,
                    minimumGeometryRadius,
                    selectedFocus[0],
                    selectedFocus[1],
                )
            val lastGeometryLog = geometryLoggedAt
            if (
                (previous == null ||
                    previous.width != next.width ||
                    previous.height != next.height) &&
                    (lastGeometryLog == null || now - lastGeometryLog >= 1000L)
            ) {
                geometryLoggedAt = now
                val sdkEye = eye?.let {
                    root.transformPoseTo(Pose(Vector3(it[0], it[1], it[2])), original).translation
                }
                val h = next.project(floatArrayOf(next.width * .5f, 0f, 0f))
                val v = next.project(floatArrayOf(0f, next.height * .5f, 0f))
                fun sag(point: FloatArray) =
                    (0..2).sumOf { (point[it] * viewer[it] / next.radius).toDouble() }.toFloat()
                Log.i(
                    "Floatdesk",
                    "warp geometry map=geodesic viewer=${viewer.contentToString()} sdkViewer=$sdkEye radius=${next.radius} radiusActivity=${next.radius*original.getScale(Space.ACTIVITY)} image=${placement.pixelWidth}x${placement.pixelHeight} extent=${next.width}x${next.height} horizontalSag=${sag(h)} verticalSag=${sag(v)}",
                )
            }
            // The native surface's ordering origin must sit at the rendered sphere,
            // while interaction keeps the desktop's authored coordinate system.
            val origin =
                Vector3(
                    next.eye[0] - next.normal[0] * next.geometryRadius,
                    next.eye[1] - next.normal[1] * next.geometryRadius,
                    next.eye[2] - next.normal[2] * next.geometryRadius,
                )
            val shape = videoShape(next.width, next.height, next, origin, cutouts)
            val submit: () -> Unit = {
                val existing = retainedCurved
                if (existing != null) {
                    applyShape(existing, shape) {
                        "entity=${System.identityHashCode(existing)} shape=${System.identityHashCode(shape)} " +
                            "cutouts=${appliedCutouts.size}->${cutouts.size} cutout_changed=${cutouts!=appliedCutouts} " +
                            "cutout_hash=${appliedCutouts.hashCode()}->${cutouts.hashCode()} " +
                            "focus_changed=$focusChanged foreground_intrusion=$foregroundIntrusion placement_dirty=$presentationDirty"
                    }
                } else {
                    // Creation already submits the initial mesh. Do not immediately replace it.
                    recentShapes.retain(shape)
                    curvedGeneration++
                    val created = curvedLifecycle.allocate {
                        journalShape(tag(true), shape)
                        NativeJournal.native(tag(true), "create", "target=curved") {
                            SurfaceEntity.create(
                                session,
                                shape = shape,
                                pose = original.getPose(),
                                parent = null,
                                superSampling = SurfaceEntity.SuperSampling.NONE,
                                mediaBlendingMode = SurfaceEntity.MediaBlendingMode.OPAQUE,
                            )
                        }
                    }
                    retainedCurved = created
                    countRetiredCurved = NativeJournal.videoAllocated(tag(true))
                    created.show("curved", false)
                    created.setScale(original.getScale())
                    val pointer = SpatialPointerComponent.create(session)
                    NativeJournal.native(tag(true), "pointer-attach", "target=curved") {
                        check(created.addComponent(pointer))
                    }
                    pointer.spatialPointerIcon = SpatialPointerIcon.NONE
                    curvedState = NativeNodeState(created, tag(true), "curved")
                    appliedShape = shape
                }
            }
            if (submitShape != null) {
                if (!submitShape(nativeShapeUploadBytes(shape), submit)) return
            } else submit()
            val target = checkNotNull(retainedCurved)
            applyPixels(target, placement)
            if (curvedLifecycle.state == NativeSurfaceState.TextureInit)
                check(curvedLifecycle.textureSettled())
            appliedCutouts = cutouts
            videoOrigin = origin
            live = target
            syncCurvedPose(original)
            curvedState?.enabled(shown)
            flatWidth = next.width
            flatHeight = next.height
            appliedMinimumRadius = minimumGeometryRadius
            mesh = next
            presentationDirty = false
            geometryUpdatedAt = android.os.SystemClock.uptimeMillis()
        }
    }

    @SuppressLint("RestrictedApi")
    override fun close() {
        retainedCurved?.let { surface ->
            val retiredTag = tag(true)
            val countRetired = countRetiredCurved
            curvedLifecycle.retire(
                object : NativeVideoPort {
                    override fun detachProducer() {
                        curvedOutput?.let(detachOutput)
                        curvedOutput = null
                    }

                    override fun detachInput() {
                        curvedInput?.detach()
                        curvedInput = null
                        curvedInputPlacement = null
                    }

                    override fun releaseGeometry() {
                        if (surface.isDisposed) countRetired?.invoke(false)
                        else {
                            surface.show("curved", false)
                            retireSurface(retiredTag) {
                                val retained = !surface.isDisposed
                                if (retained)
                                    NativeJournal.native(
                                        retiredTag,
                                        "parent",
                                        "target=curved attached=false",
                                    ) {
                                        surface.parent = null
                                    }
                                countRetired?.invoke(retained)
                            }
                        }
                    }
                }
            )
        }
        retainedCurved = null
        curvedState = null
        countRetiredCurved = null
        pixelTarget = null
        pixelSize = null
        input?.takeUnless { it.isDisposed }?.show("flat", ownerEnabled)
        inputListener = null
        interaction?.let { component ->
            NativeJournal.native(tag(false), "collider-detach", "target=flat") {
                runCatching { input?.removeComponent(component) }
            }
        }
        interaction = null
        sequences.clear()
        if (ownsInputPointer)
            inputPointer?.let {
                NativeJournal.native(tag(false), "pointer-detach", "target=flat") {
                    runCatching { input?.removeComponent(it) }
                }
            }
        inputPointer = null
        ownsInputPointer = false
        directInteraction = false
        live = null
        input = null
        mesh = null
        focus = null
        referenceMesh = null
        projectionUpdatedAt = 0L
        geometryUpdatedAt = 0L
        appliedMinimumRadius = 0f
        appliedShape = null
        videoOrigin = Vector3.Zero
        appliedCutouts = emptyList()
    }
}
