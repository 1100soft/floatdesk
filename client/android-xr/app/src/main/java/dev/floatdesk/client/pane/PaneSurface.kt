package dev.floatdesk.client.pane

import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon
import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.VideoGeometry
import dev.floatdesk.client.geometry.clippedVideoGeometry
import dev.floatdesk.client.net.WindowCaptureFormat
import dev.floatdesk.client.surface.CurvedMonitorInput
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeMeshBudget
import dev.floatdesk.client.surface.NativeMonitorInput
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SurfaceInput
import dev.floatdesk.client.surface.journalShape
import dev.floatdesk.client.surface.nativeShapeUploadBytes
import dev.floatdesk.client.surface.nativeVideoMesh
import kotlinx.coroutines.delay

/** The native shape of a pane that fills its own canvas, with room for the frame ring. */
private fun paneShape(surface: MagnifiedWindow, showFrame: Boolean): SurfaceEntity.Shape {
    if (!RenderPolicy.CustomMeshes || !surface.spherical || surface.mesh == null) {
        val border = if (showFrame) .01f * surface.units else 0f
        return SurfaceEntity.Shape.Quad(
            FloatSize2d(surface.width + border, surface.height + border)
        )
    }
    return nativeVideoMesh(
        if (showFrame) framedMagnifierGeometry(surface)
        else
            surface.mesh?.let {
                VideoGeometry(it.positions, it.videoTexCoords, it.indices)
            }
                ?: clippedVideoGeometry(
                    surface.width,
                    surface.height,
                    null,
                    floatArrayOf(0f, 0f, 1f, 1f),
                    0f,
                )
    )
}

/**
 * Create the native surface of a pane, its texture backing and its input listener. The mesh waits
 * for the shared gate. The order of these steps is part of the crash rules in
 * `docs/xr-crash-routes.md`.
 */
@android.annotation.SuppressLint("RestrictedApi")
internal suspend fun createPaneSurface(request: PaneRequest, live: PaneLive, canvas: PaneCanvas) {
    val resources = request.resources
    val connection = request.connection
    val session = request.session
    val target = canvas.target
    // Let the existing desktop's pending mesh commands flush before allocating a surface.
    delay(32)
    val pixelSize =
        if (canvas.sphericalFit)
            retainedCanvasPixels(
                    maxOf(target.width, target.height),
                    (canvas.base ?: target).width,
                    canvas.panePixels,
                )
                .let { it to it }
        else
            WindowCaptureFormat.canvasSize(
                target.sourceWidth,
                target.sourceHeight,
            )
    val initialShape =
        if (canvas.base != null) {
            val mesh = requireNotNull(canvas.base.mesh)
            nativeVideoMesh(VideoGeometry(mesh.positions, mesh.videoTexCoords, mesh.indices))
        } else paneShape(target, request.showFrame)
    val uploadBytes = nativeShapeUploadBytes(initialShape)
    check(NativeMeshBudget.accepts(uploadBytes)) {
        "Pane mesh exceeds the native upload budget"
    }
    fun createSurface(): Boolean {
        resources.retain(initialShape)
        resources.surfaceGeneration++
        val entity =
            resources.lifecycle.allocate {
                journalShape(resources.tag(), initialShape)
                NativeJournal.native(
                    resources.tag(),
                    "create",
                    "target=video canvas=${(canvas.base ?: target).width}x${(canvas.base ?: target).height} blend=${if(canvas.sphericalFit)"transparent" else "opaque"}",
                ) {
                    SurfaceEntity.create(
                        session,
                        shape = initialShape,
                        parent = null,
                        superSampling = SurfaceEntity.SuperSampling.NONE,
                        mediaBlendingMode =
                            if (canvas.sphericalFit) SurfaceEntity.MediaBlendingMode.TRANSPARENT
                            else SurfaceEntity.MediaBlendingMode.OPAQUE,
                    )
                }
            }
        resources.entity = entity
        NativeJournal.record(
            resources.tag(),
            "created",
            "target=video entity=${System.identityHashCode(entity)} shape=${System.identityHashCode(initialShape)}",
        )
        resources.countRetired = NativeJournal.videoAllocated(resources.tag())
        resources.baseGeometry = canvas.base ?: target
        resources.show(entity, "video", false)
        return true
    }
    while (!connection.tryNativeMeshUpdate(uploadBytes, ::createSurface)) delay(32)
    val entity = checkNotNull(resources.entity)
    // Initialize the backing before a producer can encounter a 1×1 placeholder.
    resources.initializeTexture(target.mesh?.planar == false, pixelSize, ::delay) { update ->
        connection.tryNativeMeshUpdate(submit = update)
    }
    if (!request.receiveInput || target.mesh?.planar == false)
        NativeJournal.native(resources.tag(), "collider-disable", "target=video") {
            SurfaceInput.disableCollider(entity)
        }
    if (request.receiveInput && target.mesh?.planar != false) {
        val pointer = SpatialPointerComponent.create(session)
        NativeJournal.native(resources.tag(), "pointer-attach", "target=video") {
            entity.addComponent(pointer)
        }
        pointer.spatialPointerIcon = SpatialPointerIcon.NONE
    }
    resources.listener = PaneInputListener(request, live, canvas.sphericalFit, entity)
}

/**
 * Put the surface at its first pose and scale, and record what it now shows. Returns the scale that
 * fits the canvas to the saved size, before the presentation scale.
 */
@android.annotation.SuppressLint("RestrictedApi")
internal fun placePaneSurface(
    request: PaneRequest,
    live: PaneLive,
    canvas: PaneCanvas,
    initial: PaneInitialFrame,
    entity: SurfaceEntity,
    reused: Boolean,
): Vector3 {
    val resources = request.resources
    val target = canvas.target
    val p = initial.pane.pose
    val q = p.rotation
    val targetPose =
        Pose(
            Vector3(p.position[0], p.position[1], p.position[2]),
            Quaternion(q[0], q[1], q[2], q[3]),
        )
    resources.mesh =
        (initial.retained?.canvasAperture?.mesh ?: target.mesh)?.takeIf {
            RenderPolicy.CustomMeshes && !it.planar
        }
    resources.retainedFrame = initial.retained
    resources.rendered = initial.submitted
    resources.authoredSize = request.authoredSize
    resources.keptScale = canvas.keptScale
    resources.newOccupant = false
    live.placement(initial.submitted, false)
    val base = resources.baseGeometry ?: target
    NativeJournal.native(
        resources.tag(),
        "parent",
        "target=video entity=${System.identityHashCode(entity)} parent=${System.identityHashCode(request.root)}",
    ) {
        entity.parent = request.root
    }
    entity.setPose(targetPose)
    val submittedScale =
        if (request.savedPaneSize != null && !canvas.sphericalFit)
            Vector3(target.width / base.width, target.height / base.height, 1f)
        else Vector3(1f, 1f, 1f)
    entity.setScale(submittedScale * initial.entityScale)
    resources.presentationScale = initial.entityScale
    resources.presentationSizeScale = initial.retained?.sizeScale ?: 1f
    resources.presentedSphere = initial.retained?.presentedSphere ?: initial.sphere
    logMagnifierSubmission(if (reused) "reuse" else "start", target, entity)
    return submittedScale
}

/** Attach the collider of a new surface, or fit the existing collider to the pane. */
internal suspend fun attachPaneInput(
    request: PaneRequest,
    canvas: PaneCanvas,
    initial: PaneInitialFrame,
    entity: SurfaceEntity,
) {
    if (!request.receiveInput) return
    val resources = request.resources
    val session = request.session
    val target = canvas.target
    val base = resources.baseGeometry ?: target
    val mesh = resources.mesh
    if (mesh != null) {
        if (resources.curvedInput == null) {
            val inputPane = initial.retained?.canvasAperture ?: target
            val collider = resources.attachCurvedInput {
                CurvedMonitorInput.create(
                    session,
                    entity,
                    if (canvas.sphericalFit) inputPane.mesh ?: mesh else base.mesh ?: mesh,
                    6,
                    4,
                    if (canvas.sphericalFit) inputPane.width else base.width,
                    if (canvas.sphericalFit) inputPane.height else base.height,
                    resources.tag(),
                    resources.listener!!,
                )
            }
            resources.show(collider.entity, "collider", false)
        } else {
            val inputPane = initial.retained?.canvasAperture ?: target
            resources.updateRetainedCollider(
                canvas.sphericalFit,
                inputPane.mesh ?: mesh,
                inputPane.width,
                inputPane.height,
            )
        }
    } else if (resources.flatInput == null) {
        resources.attachFlatInput {
            val component = NativeMonitorInput.create(session, resources.listener!!)
            NativeJournal.native(resources.tag(), "collider-attach", "target=video") {
                check(entity.addComponent(component))
            }
            component
        }
    }
}

/** Bounded startup/transition evidence; never log or allocate diagnostics each frame. */
private fun logMagnifierSubmission(reason: String, window: MagnifiedWindow, entity: SurfaceEntity) {
    val geometry = framedMagnifierGeometry(window)
    val bounds = FloatArray(6) { if (it < 3) Float.POSITIVE_INFINITY else Float.NEGATIVE_INFINITY }
    for (i in geometry.positions.indices) {
        val axis = i % 3
        bounds[axis] = minOf(bounds[axis], geometry.positions[i])
        bounds[axis + 3] = maxOf(bounds[axis + 3], geometry.positions[i])
    }
    android.util.Log.i(
        "Floatdesk",
        "magnifier geometry reason=$reason id=${window.id} curved=${window.spherical} fixed=${window.fixed} shape=${entity.shape.javaClass.simpleName} extent=${window.width}x${window.height} units=${window.units} scale=${entity.getScale(Space.ACTIVITY)} pose=${window.pose.position.contentToString()} eye=${window.mesh?.eye?.contentToString()} radius=${window.mesh?.radius} bounds=${bounds.contentToString()} vertices=${geometry.positions.size/3}",
    )
}
