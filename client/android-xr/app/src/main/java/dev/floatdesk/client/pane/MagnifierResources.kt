package dev.floatdesk.client.pane

import androidx.xr.runtime.math.IntSize2d
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.manipulation.TwoHandManipulation
import dev.floatdesk.client.media.VideoCompositor
import dev.floatdesk.client.net.WindowCapturePool
import dev.floatdesk.client.surface.CurvedMonitorInput
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeSurfaceLifecycle
import dev.floatdesk.client.surface.NativeSurfaceState
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.NativeVideoPort
import dev.floatdesk.client.surface.RetainedSurfaceShapes
import dev.floatdesk.client.surface.SubmittedPane
import dev.floatdesk.client.surface.initializePaneTexture

/**
 * The native objects and the interaction state of one pane. They outlive single runs of its effect,
 * so a new run can reuse the surface. [queueRetirement] releases native objects later, one at a
 * time.
 *
 * Main thread only.
 */
@android.annotation.SuppressLint("RestrictedApi")
internal class MagnifierResources(
    val curved: Boolean,
    private val queueRetirement: (NativeTag, () -> Unit) -> Unit,
) : AutoCloseable {
    var countRetired: ((Boolean) -> Unit)? = null
    var entity: SurfaceEntity? = null
    var stream: WindowCapturePool.Lease? = null
    var journalKey = "pane"
    var journalOwner = 0L
    var journalChild = 0L
    var surfaceGeneration = 0

    fun tag() = NativeTag(journalKey, journalOwner, journalChild, surfaceGeneration, curved)

    val lifecycle = NativeSurfaceLifecycle(::tag)

    fun show(target: Entity, role: String, value: Boolean) {
        if (role == "video" && !value) lifecycle.hide()
        NativeJournal.enabled(tag(), role, value) { target.setEnabled(value) }
    }

    fun closeStream() {
        val lease = stream ?: return
        stream = null
        NativeJournal.native(tag(), "producer-detach", "source=capture") { lease.close() }
        lifecycle.producerDetached()
    }

    var mirrorRenderer: VideoCompositor? = null

    fun detachMirror() {
        val renderer = mirrorRenderer ?: return
        mirrorRenderer = null
        NativeJournal.native(tag(), "producer-detach", "source=mirror") {
            renderer.mirrors(emptyList())
        }
        renderer.flushOutputs()
        lifecycle.producerDetached()
    }

    @OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
    suspend fun initializeTexture(
        curved: Boolean,
        size: Pair<Int, Int>,
        wait: suspend (Long) -> Unit,
        submit: (() -> Boolean) -> Boolean,
    ) {
        val surface = checkNotNull(entity)
        initializePaneTexture(curved, lifecycle, wait) {
            submit {
                NativeJournal.native(tag(), "texture-size", "size=${size.first}x${size.second}") {
                    surface.setSurfacePixelDimensions(IntSize2d(size.first, size.second))
                }
                true
            }
        }
    }

    fun attachCapture(create: () -> WindowCapturePool.Lease) {
        check(lifecycle.attachProducer()) { "Producer attached before texture initialization" }
        stream = create()
    }

    suspend fun attachCurvedInput(create: suspend () -> CurvedMonitorInput): CurvedMonitorInput {
        check(lifecycle.attachInput()) { "Input attached before texture initialization" }
        return create().also { curvedInput = it }
    }

    fun attachFlatInput(create: () -> InteractableComponent) {
        check(lifecycle.attachInput()) { "Input attached before texture initialization" }
        flatInput = create()
    }

    var flatInput: InteractableComponent? = null
    var curvedInput: CurvedMonitorInput? = null
    val inputEntity: Entity?
        get() = curvedInput?.entity ?: entity

    fun updateRetainedCollider(
        retainedAperture: Boolean,
        mesh: MonitorMesh,
        width: Float,
        height: Float,
    ) {
        if (retainedAperture) {
            val input = curvedInput ?: return
            NativeJournal.record(
                tag(),
                "collider-geometry",
                "target=collider width=$width height=$height mesh=${System.identityHashCode(mesh)}",
            )
            input.updateGeometry(mesh, width, height)
        }
    }

    var mesh: MonitorMesh? = null
    var listener: ((InputEvent) -> Unit)? = null
    var authoredSize: Pair<Int, Int>? = null

    /** See [PaneCanvas.keptScale]. It stays while the same pane keeps its size. */
    var keptScale = 1f

    /** The magnifier that the surface was last used for, and whether it has not been placed yet. */
    private var occupant: String? = null
    var newOccupant = false
    var baseGeometry: MagnifiedWindow? = null
    var retainedFrame: RetainedPaneFrame? = null
    var rendered: MagnifiedWindow? = null

    /** [rendered] at the depth of the pane it belongs to, for [SubmittedPane.attached]. */
    var attached: MagnifiedWindow? = null
    var pending: MagnifiedWindow? = null
    var freeTracePresentationAt = 0L
    var presentationScale = 1f
    var presentationSizeScale = 1f
    var presentedSphere: MonitorMesh? = null
    val free = TwoHandManipulation()
    val freeContacts = mutableMapOf<String, Pair<Float, Float>>()
    var freeTraceReadiness: String? = null
    val corners = PaneCornerResize()
    var resizing = false
    var resizeFactor = 1f
    var resizeStart: MagnifiedWindow? = null
    val drag = MagnifierRayDrag()
    var dragSide: String? = null
    var dragHandSide: String? = null
    var moving = false
    var dragged = false
    var freePlaced = false
    var moveContact: Pair<Float, Float>? = null
    var moveStarted = 0L
    val hovering = mutableSetOf<String>()
    val hoverTraceUv = mutableMapOf<String, Pair<Float, Float>?>()
    var hoverTraceAt = 0L
    val capturedHands = mutableSetOf<String>()
    var visible = false
    var hasFrame = false
    var generation = 0
    val shapes = RetainedSurfaceShapes(128, 16L * 1024 * 1024)
    private var appliedPlacementRevision = 0

    fun applyPlacementRevision(revision: Int) {
        if (revision == appliedPlacementRevision) return
        appliedPlacementRevision = revision
        freePlaced = false
        pending = null
    }

    /** Use the surface for the magnifier [key]. Returns whether it showed another one before. */
    fun occupy(key: String?): Boolean {
        if (key == occupant) return false
        occupant = key
        newOccupant = true
        freePlaced = false
        pending = null
        return true
    }

    /** End a one-hand move. The caller commits or drops its placement. */
    fun endMove() {
        drag.clear()
        dragHandSide = null
        dragSide = null
        moving = false
    }

    fun clearInteraction() {
        if (free.busy) free.cancel()
        freeContacts.clear()
        capturedHands.clear()
        hoverTraceUv.clear()
        hoverTraceAt = 0L
        corners.cancel()
        drag.clear()
        dragSide = null
        dragHandSide = null
        pending = null
        resizing = false
        resizeStart = null
        moving = false
        moveContact = null
    }

    fun retain(shape: SurfaceEntity.Shape) {
        shapes.retain(shape)
    }

    fun detachSurface(queueGeometry: Boolean = false) {
        val surface = entity
        entity = null
        if (surface == null) {
            if (lifecycle.state == NativeSurfaceState.Allocating) lifecycle.allocationFailed()
        } else
            lifecycle.retire(
                object : NativeVideoPort {
                    override fun detachProducer() {
                        closeStream()
                        detachMirror()
                    }

                    override fun detachInput() {
                        curvedInput?.detach()
                        curvedInput = null
                        if (!surface.isDisposed) flatInput?.let { surface.removeComponent(it) }
                    }

                    // Retained, not disposed: the scene may still reference the material.
                    override fun releaseGeometry() {
                        val retiredTag = tag()
                        val countRetired = countRetired
                        this@MagnifierResources.countRetired = null
                        if (surface.isDisposed) {
                            countRetired?.invoke(false)
                            return
                        }
                        show(surface, "video", false)
                        val unparent = {
                            val retained = !surface.isDisposed
                            if (retained)
                                NativeJournal.native(
                                    retiredTag,
                                    "unparent",
                                    "target=video entity=${System.identityHashCode(surface)}",
                                ) {
                                    surface.parent = null
                                }
                            countRetired?.invoke(retained)
                            Unit
                        }
                        if (queueGeometry) queueRetirement(retiredTag, unparent) else unparent()
                    }
                }
            )
        curvedInput?.detach()
        curvedInput = null
        flatInput = null
        listener = null
        rendered = null
        attached = null
        retainedFrame = null
        baseGeometry = null
        mesh = null
        hasFrame = false
    }

    override fun close() {
        detachMirror()
        clearInteraction()
        visible = false
        generation++
        closeStream()
        corners.close()
        detachSurface(queueGeometry = true)
    }
}
