package dev.floatdesk.client.desktop

import android.annotation.SuppressLint
import android.util.Log
import android.view.Surface
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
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
import dev.floatdesk.client.geometry.desktopSphericalMesh
import dev.floatdesk.client.geometry.monitorProjectionCenter
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.surface.CurvedMonitorInput
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeMonitorInput
import dev.floatdesk.client.surface.NativeNodeState
import dev.floatdesk.client.surface.NativeSurfaceLifecycle
import dev.floatdesk.client.surface.NativeSurfaceState
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.NativeVideoPort
import dev.floatdesk.client.surface.RetainedSurfaceShapes
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.journalShape
import dev.floatdesk.client.surface.liveOrNull
import dev.floatdesk.client.surface.nativeShapeUploadBytes
import dev.floatdesk.client.workspace.MonitorPlacement

/**
 * Runs a native shape update of the given size in bytes, now or never, and tells whether it ran.
 */
internal typealias ShapeSubmission = (Long, () -> Unit) -> Boolean

/**
 * The native surfaces of one desktop: the flat one from Compose and the curved one made here.
 *
 * Compose keeps owning the flat surface and its input. Curved video gets a canvas of its own, which
 * is created at the first curve and then reused; switching modes only changes which of the two is
 * visible and receives video ([outputSurface]). Curved input needs a separate collider, because the
 * flat one would hide parts that bend behind it.
 *
 * [update] makes the shape follow the placement and the viewer. [mesh] and [submittedGeometry]
 * always describe the shape native code has accepted, not the one that is wanted. [syncCurvedInput]
 * then moves the input. Replacing and retiring surfaces follows the rules in
 * `docs/xr-crash-routes.md`: every native call has a journal line before it, and the order is
 * fixed.
 *
 * Call everything on the main thread. [detachOutput] must stop the video producer of a surface.
 * [retireSurface] runs the final step of a retirement when no other surface is in transition.
 */
@OptIn(androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi::class)
internal class MonitorWarp(
    private val journalKey: String = "desktop",
    private val detachOutput: (Surface) -> Unit = {},
    private val retireSurface: (NativeTag, () -> Unit) -> Unit = { _, retire -> retire() },
) : AutoCloseable {
    /** The curved shape on display, or null while the desktop is flat. */
    var mesh: MonitorMesh? = null
        private set

    /** Whether the next curve has to create the native canvas. */
    val needsCurvedSurface
        get() = retainedCurved == null

    private var curvedGeneration = 0
    private val curvedLifecycle = NativeSurfaceLifecycle { tag(true) }
    private var curvedOutput: Surface? = null

    private fun tag(curved: Boolean = mesh != null) =
        NativeTag(journalKey, generation = curvedGeneration, curved = curved)

    /**
     * Compose owns the flat surface and may show it again at any time, so this is asked for in
     * every frame. The native call is made only when something changes.
     */
    private fun Entity.show(target: String, value: Boolean) {
        if (isEnabled(includeParents = false) == value) return
        NativeJournal.enabled(tag(target == "curved"), target, value) { setEnabled(value) }
    }

    /** The size in pixels that was asked for the video texture, or null for the desktop's own. */
    var qualitySize: Pair<Int, Int>? = null
        private set

    private var pixelTarget: SurfaceEntity? = null

    /** The size in pixels that was last requested for the video texture. */
    var pixelSize: Pair<Int, Int>? = null
        private set

    /**
     * Ask for a video texture of [size] pixels, or of the desktop's own size if null. Asks again if
     * the size is the same as before. Nothing may be drawn into the surface meanwhile.
     */
    fun requestPixels(size: Pair<Int, Int>?, placement: MonitorPlacement) {
        qualitySize = size
        pixelSize = null
        live?.let { applyPixels(it, placement) }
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

    /** The entity whose space the desktop's pose is given in. */
    val coordinateParent: Entity?
        get() = input?.parent

    private var live: SurfaceEntity? = null
    private var retainedCurved: SurfaceEntity? = null
    private var countRetiredCurved: ((Boolean) -> Unit)? = null
    private var curvedState: NativeNodeState? = null

    /** Monitor-local origin of the curved canvas; see [submitCurve]. */
    private var videoOrigin = Vector3.Zero
    private var appliedCutouts: List<VideoCutout> = emptyList()

    private val preview = CanvasPreview()

    /** Where the curve stands in for one centered on another point, or null when it is right. */
    private var fit: Pose? = null

    /** The pose of the desktop on display. [original] is the flat surface, which Compose places. */
    private fun shownPose(original: SurfaceEntity) = preview.pose(fit ?: original.getPose())

    private fun syncCurvedPose(original: SurfaceEntity) {
        curvedState?.let {
            val scale = preview.scale(original.getScale())
            it.parent(original.parent)
            it.pose(shownPose(original).compose(Pose(videoOrigin * scale)))
            it.scale(scale)
        }
    }

    private var flatWidth = 0f
    private var flatHeight = 0f
    private var appliedShape: SurfaceEntity.Shape? = null
    // Native rendering may consume direct mesh buffers after the Java setter returns.
    private val recentShapes = RetainedSurfaceShapes()
    private var interaction: InteractableComponent? = null
    private var curvedInput: CurvedMonitorInput? = null
    private var curvedInputPlacement: NativeNodeState? = null
    private var inputPointer: SpatialPointerComponent? = null
    private var ownsInputPointer = false
    private var inputListener: ((InputEvent) -> Unit)? = null
    private var shown = true

    /** Show or hide the desktop, keeping its surfaces. */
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
    private val focus = CurveFocus()

    /** The sphere on which gaze at a curved desktop is measured. It does not depend on the gaze. */
    val gazeReference: MonitorMesh?
        get() = if (mesh == null) null else focus.reference ?: mesh

    private var geometryUpdatedAt = 0L
    private var geometryLoggedAt: Long? = null
    private var appliedMinimumRadius = 0f

    /**
     * Set the areas of the image that hold a screen, as left, top, right and bottom in image
     * coordinates, and the fraction [inset] by which each one is shrunk.
     */
    fun presentation(rects: FloatArray, inset: Float) {
        if (!screenRects.contentEquals(rects) || spacing != inset) {
            screenRects = rects.copyOf()
            spacing = inset
            presentationDirty = true
        }
    }

    private val hoverStatistics = HoverStatistics()

    /** Where the decoder must draw: the curved canvas or the flat surface. */
    val outputSurface: Surface?
        get() = live?.getSurface()

    /** The flat surface, which defines the desktop's pose in both modes. */
    val displayEntity: SurfaceEntity?
        get() = input

    /** The video producer now draws on [surface]. */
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

    /** The video producer no longer draws on [surface]. */
    fun noteOutputDetached(surface: Surface) {
        if (curvedOutput === surface) {
            curvedLifecycle.producerDetached()
            curvedOutput = null
        }
    }

    /** The first frame has appeared on [surface]. */
    fun notePresented(surface: Surface) {
        if (outputSurface !== surface) return
        if (curvedOutput === surface && shown) check(curvedLifecycle.present())
        NativeJournal.record(tag(), "presented", "surface=${System.identityHashCode(surface)}")
    }

    /** What native code shows now, or null while nothing is visible. */
    fun submittedGeometry(): SubmittedDesktop? {
        val pose = input?.liveOrNull()?.let { fit ?: it.getPose() } ?: return null
        if (!shown || flatWidth <= 0f || flatHeight <= 0f) return null
        return preview.geometry(pose, flatWidth, flatHeight, mesh)
    }

    /** Whether the shape on display has the size and view center of [placement]. */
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

    /**
     * Put the input on the surface that is visible: the flat one's own collider, or a curved one
     * with the current mesh. The curved collider is created once, which suspends.
     */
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
                pose(shownPose(owner))
                scale(preview.scale(owner.getScale()))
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

    /** The only place that replaces a native shape. The gate must have admitted it. */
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

    /**
     * Take over the flat surface that Compose has created. The previous one is released first.
     *
     * With [density] and [onEvent] the desktop also receives input; see [MonitorInputListener].
     * Returns the surface to draw on.
     */
    @SuppressLint("RestrictedApi")
    fun attach(
        session: Session,
        inputSurface: Surface,
        placement: MonitorPlacement,
        density: PixelDensity? = null,
        onEvent: ((SpatialInputEvent) -> Unit)? = null,
        onHover: MonitorHover? = null,
        onHandRay: HandRaySink? = null,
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
        NativeJournal.native(NativeTag(journalKey), "blending", "target=flat mode=opaque") {
            target.mediaBlendingMode = SurfaceEntity.MediaBlendingMode.OPAQUE
        }
        input = target
        ownerEnabled = target.isEnabled(false)
        live = target
        flatWidth = placement.physicalWidthM
        flatHeight = placement.physicalHeightM
        if (density != null && onEvent != null) {
            val listener =
                MonitorInputListener(
                    target,
                    journalKey,
                    density,
                    hoverStatistics,
                    image = { if (input === target) inputImage(target) else null },
                    onEvent,
                    onHover,
                    onHandRay,
                    forwardGaze,
                    hideHandMarker,
                )
            attachInput(session, target, listener)
        }
        applyVisibility()
        return inputSurface
    }

    private fun inputImage(target: SurfaceEntity) =
        MonitorInputImage(
            if (mesh != null) curvedInput?.entity else target,
            flatWidth,
            flatHeight,
            mesh,
        )

    /** Give the flat surface a collider, and hide the system's pointer icon on it. */
    @SuppressLint("RestrictedApi")
    private fun attachInput(
        session: Session,
        target: SurfaceEntity,
        listener: (InputEvent) -> Unit,
    ) {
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

    /**
     * Make the native surfaces follow [placement] and the viewer. Called once per frame.
     *
     * [eye] and [viewDirection] are in desk space, in scene units; [viewFocus] is a gaze target in
     * image coordinates. [enabled] selects the curved mode. While [held] the shape stays rigid,
     * unless [forceUpdate] asks for the new size or the mode changes. [freezeProjection] keeps the
     * curve's focus. [previewing] says that Compose scales the flat surface to preview a zoom; see
     * [CanvasPreview]. While [panning] the present curve follows the image, holes included, and a
     * new one is made only afterwards or after a very long slide; see [CanvasFit]. [root] is only
     * used for the log.
     *
     * [submitShape] decides whether native code may take a new shape now. After a refusal nothing
     * changes, and the next call tries again. Curves are at least [minGeometryIntervalMs] apart.
     * [minimumGeometryRadius] is the smallest distance of the curve from the eye, and [cutouts] are
     * the regions left open for things in front.
     */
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
        submitShape: ShapeSubmission? = null,
        minGeometryIntervalMs: Long = 80,
        minimumGeometryRadius: Float = 0f,
        cutouts: List<VideoCutout> = emptyList(),
        previewing: Boolean = false,
        panning: Boolean = false,
    ) {
        val original = input ?: return
        val modeChanged = enabled != (mesh != null)
        if (!modeChanged) live?.let { applyPixels(it, placement) }
        val fits = mesh == null || matchesSize(placement)
        val waits = preview.follow(original.getPose(), original.getScale(), previewing, fits)
        fit =
            mesh
                ?.takeIf { it.width == placement.physicalWidthM && (panning || !fits) }
                ?.fitTo(placement)
                ?.pose()
        if (live !== original) syncCurvedPose(original)
        if (waits) return
        // A captured shape must remain rigid while either contact is held.
        if (held && !forceUpdate && !modeChanged) return
        if (!enabled) {
            showFlat(original, placement, cutouts, submitShape)
            return
        }
        // A sphere is valid beside/behind its reference plane. A planar z threshold
        // froze it at an old eye position after off-center enlargement or rotation.
        val viewer = usableViewer(eye, placement) ?: mesh?.eye?.takeIf { forceUpdate } ?: return
        if (live !== original) live?.let { applyPixels(it, placement) }
        val previous = mesh
        // A new shape also needs a new pose, and native code may show the two in different frames.
        // Making shapes during a pan therefore flickers.
        if (panning && previous?.standsInFor(placement) == true) return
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
        focus.follow(placement, viewer, center)
        val gaze = DesktopGaze(eye, viewDirection, viewFocus)
        if (!freezeProjection && gaze.known && (previous == null || focus.mayMove(now)))
            focus.move(gaze, placement, viewer, now)
        val selected = focus.selected(center)
        val change =
            curveChange(
                previous,
                placement,
                viewer,
                center,
                selected,
                cutouts,
                minimumGeometryRadius,
            ) ?: return
        val next =
            desktopSphericalMesh(
                placement.physicalWidthM,
                placement.physicalHeightM,
                viewer,
                center,
                minimumGeometryRadius,
                selected[0],
                selected[1],
            )
        logCurve(previous, next, original, root, eye, placement, now)
        if (!submitCurve(session, original, next, placement, cutouts, change, submitShape)) return
        appliedMinimumRadius = minimumGeometryRadius
    }

    /**
     * The eye in monitor-local space, unless it is unknown or lies on the desktop's view center.
     */
    private fun usableViewer(eye: FloatArray?, placement: MonitorPlacement): FloatArray? {
        if (eye == null) return null
        val center = projectionCenter(placement)
        return viewerInMonitor(eye, placement.pose.position, placement.pose.rotation).takeIf { p ->
            p.all { it.isFinite() } &&
                (0..2).sumOf {
                    val d = p[it] - center[it]
                    (d * d).toDouble()
                } > 1e-8
        }
    }

    /** Offer a [shape] to the gate, and tell whether [apply] has run. */
    private fun submit(
        shape: SurfaceEntity.Shape,
        submitShape: ShapeSubmission?,
        apply: () -> Unit,
    ): Boolean {
        if (submitShape != null) return submitShape(nativeShapeUploadBytes(shape), apply)
        apply()
        return true
    }

    /** Update the flat surface if necessary, then hide the curved canvas without releasing it. */
    private fun showFlat(
        original: SurfaceEntity,
        placement: MonitorPlacement,
        cutouts: List<VideoCutout>,
        submitShape: ShapeSubmission?,
    ) {
        val width = placement.physicalWidthM
        val height = placement.physicalHeightM
        if (
            presentationDirty ||
                mesh != null ||
                flatWidth != width ||
                flatHeight != height ||
                cutouts != appliedCutouts
        ) {
            val shape =
                desktopVideoShape(width, height, null, screenRects, spacing, cutouts = cutouts)
            if (!submit(shape, submitShape) { applyShape(original, shape) }) return
            appliedCutouts = cutouts
            flatWidth = width
            flatHeight = height
            mesh = null
            preview.end()
            fit = null
            focus.clear()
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
    }

    /** Why the curve has to be rebuilt, for the journal, or null when it can stay. */
    private fun curveChange(
        previous: MonitorMesh?,
        placement: MonitorPlacement,
        viewer: FloatArray,
        center: FloatArray,
        selected: FloatArray,
        cutouts: List<VideoCutout>,
        minimumRadius: Float,
    ): String? {
        val shownFocus = previous?.focus
        val focusChanged =
            shownFocus == null ||
                (0..1).any { kotlin.math.abs(selected[it] - shownFocus[it]) > .001f }
        val foregroundIntrusion =
            previous != null &&
                minimumRadius > appliedMinimumRadius + .001f &&
                previous.innerRadius + .001f < minimumRadius
        val changed =
            previous == null ||
                cutouts != appliedCutouts ||
                foregroundIntrusion ||
                focusChanged ||
                presentationDirty ||
                !previous.center.contentEquals(center) ||
                previous.width != placement.physicalWidthM ||
                previous.height != placement.physicalHeightM ||
                viewer.indices.any { kotlin.math.abs(viewer[it] - previous.eye[it]) > 0.01f }
        if (!changed) return null
        return "focus_changed=$focusChanged foreground_intrusion=$foregroundIntrusion placement_dirty=$presentationDirty"
    }

    /**
     * Show [next] on the curved canvas, creating the canvas for the first one. Returns false, with
     * nothing changed, when the gate refuses.
     */
    private fun submitCurve(
        session: Session,
        original: SurfaceEntity,
        next: MonitorMesh,
        placement: MonitorPlacement,
        cutouts: List<VideoCutout>,
        change: String,
        submitShape: ShapeSubmission?,
    ): Boolean {
        // The native surface's ordering origin must sit at the rendered sphere,
        // while interaction keeps the desktop's authored coordinate system.
        val origin =
            Vector3(
                next.eye[0] - next.normal[0] * next.geometryRadius,
                next.eye[1] - next.normal[1] * next.geometryRadius,
                next.eye[2] - next.normal[2] * next.geometryRadius,
            )
        val shape =
            desktopVideoShape(
                next.width,
                next.height,
                next,
                screenRects,
                spacing,
                origin,
                cutouts,
            )
        val submitted =
            submit(shape, submitShape) {
                val existing = retainedCurved
                if (existing == null) createCurve(session, original, shape)
                else
                    applyShape(existing, shape) {
                        "entity=${System.identityHashCode(existing)} shape=${System.identityHashCode(shape)} " +
                            "cutouts=${appliedCutouts.size}->${cutouts.size} cutout_changed=${cutouts!=appliedCutouts} " +
                            "cutout_hash=${appliedCutouts.hashCode()}->${cutouts.hashCode()} " +
                            change
                    }
            }
        if (!submitted) return false
        val target = checkNotNull(retainedCurved)
        applyPixels(target, placement)
        if (curvedLifecycle.state == NativeSurfaceState.TextureInit)
            check(curvedLifecycle.textureSettled())
        appliedCutouts = cutouts
        videoOrigin = origin
        live = target
        preview.end()
        fit = fit?.let { next.fitTo(placement).pose() }
        syncCurvedPose(original)
        curvedState?.enabled(shown)
        flatWidth = next.width
        flatHeight = next.height
        mesh = next
        presentationDirty = false
        geometryUpdatedAt = android.os.SystemClock.uptimeMillis()
        return true
    }

    /** Create the curved canvas with its first [shape], hidden and without a parent. */
    @SuppressLint("RestrictedApi")
    private fun createCurve(
        session: Session,
        original: SurfaceEntity,
        shape: SurfaceEntity.Shape,
    ) {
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
        NativeJournal.native(tag(true), "scale", "target=curved") {
            created.setScale(original.getScale())
        }
        val pointer = SpatialPointerComponent.create(session)
        NativeJournal.native(tag(true), "pointer-attach", "target=curved") {
            check(created.addComponent(pointer))
        }
        pointer.spatialPointerIcon = SpatialPointerIcon.NONE
        curvedState = NativeNodeState(created, tag(true), "curved")
        appliedShape = shape
    }

    /** Log a curve of a new size, at most once per second. */
    private fun logCurve(
        previous: MonitorMesh?,
        next: MonitorMesh,
        original: SurfaceEntity,
        root: Entity,
        eye: FloatArray?,
        placement: MonitorPlacement,
        now: Long,
    ) {
        if (previous != null && previous.width == next.width && previous.height == next.height)
            return
        val last = geometryLoggedAt
        if (last != null && now - last < 1000L) return
        geometryLoggedAt = now
        val viewer = next.eye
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

    /**
     * Release everything. The curved canvas is retired but never disposed, because SceneCore may
     * still hold its material. The flat surface goes back to Compose as it was.
     */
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
        preview.end()
        fit = null
        focus.reset()
        geometryUpdatedAt = 0L
        appliedMinimumRadius = 0f
        appliedShape = null
        videoOrigin = Vector3.Zero
        appliedCutouts = emptyList()
    }
}

private fun CanvasFit.pose() =
    Pose(
        Vector3(position[0], position[1], position[2]),
        Quaternion(rotation[0], rotation[1], rotation[2], rotation[3]),
    )
