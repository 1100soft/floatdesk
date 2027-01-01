package dev.floatdesk.client.pane

import android.util.Log
import androidx.xr.runtime.math.Pose as NativePose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.workspace.Pose
import kotlin.math.abs

/** Smallest change of a pose or size that is sent to the native surface, in scene units. */
private const val SubmitThreshold = .0005f

/** Smallest change of a scale that is sent to the native surface. */
private const val ScaleThreshold = .001f

/**
 * Presents one pane frame: picks the requested placement, fits it, scales and poses the native
 * surface, and publishes what is really shown. Input, cursors and drawing use only the published
 * geometry.
 */
@android.annotation.SuppressLint("RestrictedApi")
internal class PaneFrame(
    private val request: PaneRequest,
    private val live: PaneLive,
    private val fit: PaneFit,
    private val canvas: PaneCanvas,
    private val presentation: PanePresentation,
    private val submittedScale: Vector3,
    initial: MagnifiedWindow,
) {
    private val resources = request.resources
    private val tracking = request.tracking
    private val connection = request.connection
    private val entity = presentation.entity
    private val target = canvas.target
    private val nativeSphere = canvas.nativeSphere

    /** The pane in the last frame that changed. */
    var prior = initial
        private set

    /** The next placement: a manipulation, the pane that is still held, or the composed pane. */
    private fun requested(): MagnifiedWindow? {
        // Transient panes follow their parent by pose only. Their submitted canvas and aperture
        // stay intact until capture dimensions change.
        resources.applyPlacementRevision(live.placementRevision)
        // While a pair is held, a brief missing pinch sample must not redraw the authored window
        // underneath the still-visible manipulation.
        val authoredNow = live.window
        val retainedNow =
            resources.rendered?.takeIf {
                it.id == authoredNow?.id && resources.free.busy
            }
        val current =
            (resources.pending ?: retainedNow ?: authoredNow)?.let(request::inProjectionMode)
                ?: return null
        resources.pending = null
        return current
    }

    /**
     * The scale of the canvas that puts [presented] at its depth without changing its apparent
     * size.
     */
    private fun layerScale(presented: MagnifiedWindow, projectionEye: Pose): Float =
        when {
            nativeSphere == null -> flatPaneScale(presented, target)
            fit.keepsCanvas(target) -> canvas.keptScale
            resources.freePlaced || canvas.childAperture || fit.coversPanes() ->
                retainedPaneDepthScale(presented.pose, projectionEye, nativeSphere)
            canvas.fixedSphere != null ->
                retainedDesktopClearanceScale(
                    presented,
                    canvas.fixedSphere,
                    tracking.desktopSphereRadius,
                )
            else -> 1f
        }

    /** The pose of the canvas that shows [presented], given the sphere at its presented size. */
    private fun canvasPose(
        presented: MagnifiedWindow,
        placedSphere: MonitorMesh?,
        projectionEye: Pose,
    ): Pose =
        when {
            fit.keepsCanvas(target) -> presented.pose
            placedSphere == null -> presented.pose
            fit.coversPanes() ||
                canvas.base != null && (presented.anchoredPlacement || canvas.childAperture) ->
                aimRetainedPaneSphere(presented.pose, placedSphere, projectionEye)
            canvas.base != null || resources.freePlaced ->
                centerPaneSphere(presented.pose, placedSphere, projectionEye)
            else -> presented.pose
        }

    /** Present the next frame. [released] is true in the frame in which a two-hand grab ended. */
    fun present(head: Pose, released: Boolean) {
        val current = requested() ?: return
        val projectionEye =
            if (resources.moving || resources.resizing || resources.free.engaged || released) head
            else live.placementViewer ?: head
        val frame =
            if (request.projectFrame)
                magnifierFrame(current, prior, projectionEye, request.units(), false)
            else projectPaneAtPlacement(current, prior, projectionEye, false)
        val presented = fit.fitForeground(frame, projectionEye, prior)
        val layerScale = layerScale(presented, projectionEye)
        val retainedFrame =
            if (canvas.sphericalFit && canvas.base != null && !resources.resizing)
                retainedPaneFrame(presented, canvas.base, layerScale, resources.retainedFrame)
            else null
        val desiredEntityScale = retainedFrame?.presentationScale ?: layerScale
        val appliedScale =
            if (resources.resizing) resources.presentationScale else desiredEntityScale
        val localPresented =
            retainedFrame?.canvasAperture ?: retainedPaneCanvasFrame(presented, appliedScale)
        val sizeScale =
            retainedFrame?.sizeScale
                ?: (localPresented.width / target.width).takeIf { it.isFinite() && it > 0f }
                ?: 1f
        val sizeScaleChanged = abs(sizeScale - resources.presentationSizeScale) > ScaleThreshold
        val previousScale = resources.presentationScale
        val scaleChanged = abs(desiredEntityScale - previousScale) > ScaleThreshold
        if (!resources.resizing) {
            resources.presentationScale = desiredEntityScale
            resources.presentationSizeScale = sizeScale
            resources.presentedSphere =
                retainedFrame?.presentedSphere ?: nativeSphere?.uniformlyScaled(layerScale)
            if (scaleChanged || sizeScaleChanged)
                entity.setScale(submittedScale * desiredEntityScale)
        }
        val placedSphere = resources.presentedSphere ?: nativeSphere
        val actualPose = canvasPose(presented, placedSphere, projectionEye)
        val next =
            retainedFrame?.pane?.copy(pose = actualPose)
                ?: localPresented.copy(
                    pose = actualPose,
                    width = localPresented.width * appliedScale,
                    height = localPresented.height * appliedScale,
                    mesh = localPresented.mesh?.uniformlyScaled(appliedScale),
                )
        updateResize(next)
        if (resources.resizing) {
            showResize()
            return
        }
        val poseChanged =
            (0..2).any {
                abs(next.pose.position[it] - prior.pose.position[it]) > SubmitThreshold
            } ||
                (0..3).any {
                    abs(next.pose.rotation[it] - prior.pose.rotation[it]) > SubmitThreshold
                }
        val sizeChanged =
            abs(next.width - prior.width) > SubmitThreshold ||
                abs(next.height - prior.height) > SubmitThreshold
        if (resources.free.engaged && tracking.nowMs - resources.freeTracePresentationAt >= 250L) {
            resources.freeTracePresentationAt = tracking.nowMs
            Log.i(
                "FloatdeskGrab",
                "pair render key=${live.topologyKey ?: PaneKeys.window(next.id)} " +
                    "sampleAt=${tracking.nowMs} inputPose=${current.pose.position.contentToString()} " +
                    "finalPose=${next.pose.position.contentToString()} priorPose=${prior.pose.position.contentToString()} " +
                    "inputSize=${current.width}x${current.height} finalSize=${next.width}x${next.height} " +
                    "targetSize=${target.width}x${target.height} previousScale=$previousScale " +
                    "depthScale=$layerScale entityScale=$desiredEntityScale contentScale=$sizeScale " +
                    "aperture=${canvas.base?.let{"${localPresented.width/it.width},${localPresented.height/it.height}"} ?: "none"} " +
                    "poseChanged=$poseChanged scaleChanged=$scaleChanged sizeChanged=$sizeChanged apply=${poseChanged || scaleChanged || sizeChanged}",
            )
        }
        presentation.updateStreamFrame(localPresented)
        // The touch layer of a popup sheet follows its menus instead, see [PopupSheetContent].
        if (
            request.sheet == null &&
                canvas.sphericalFit &&
                (sizeChanged || scaleChanged || sizeScaleChanged)
        ) {
            val inputMesh =
                retainedFrame?.canvasAperture?.mesh ?: localPresented.mesh ?: target.mesh
            if (inputMesh != null)
                resources.updateRetainedCollider(
                    true,
                    inputMesh,
                    localPresented.width,
                    localPresented.height,
                )
        }
        resources.retainedFrame = retainedFrame
        if (!poseChanged && !scaleChanged && !sizeChanged) {
            if (released) {
                resources.rendered = next
                resources.attached = fit.attached(next, projectionEye)
                prior = next
                presentation.publish()
                live.placement(next, resources.dragged)
                resources.dragged = false
                live.moving(false)
            }
            presentation.publish()
            return
        }
        if (poseChanged) {
            val pose = next.pose
            val q = pose.rotation
            entity.setPose(
                NativePose(
                    Vector3(pose.position[0], pose.position[1], pose.position[2]),
                    Quaternion(q[0], q[1], q[2], q[3]),
                )
            )
        }
        resources.rendered = next
        resources.attached = fit.attached(next, projectionEye)
        prior = next
        presentation.publish()
        live.placement(next, released && resources.dragged)
        if (released) {
            resources.dragged = false
            live.moving(false)
        }
    }

    /** Show the corner handles, and follow a resize that uses them. */
    private fun updateResize(next: MagnifiedWindow) {
        if (live.allowManipulation) {
            resources.corners.update(
                request.session,
                entity,
                target.width,
                target.height,
                request.units(),
                next.layerDistanceM,
                tracking,
                resources.hovering.isNotEmpty() && !resources.free.engaged,
                target.mesh?.takeUnless { it.planar },
                connection::tryCornerMeshUpdate,
                connection::tryAuxiliarySurfaceUpdate,
            ) { active, factor ->
                val start = resources.resizeStart ?: prior.also { resources.resizeStart = it }
                resources.resizing = active
                resources.resizeFactor = factor
                if (active) {
                    live.moving(true)
                } else {
                    Log.i(
                        "FloatdeskLayout",
                        "op=resize_release pane=${resources.journalKey} owner=${resources.journalOwner} factor=$factor start=${start.width}x${start.height} scale=${resources.presentationScale}",
                    )
                    if (abs(factor - 1f) > .0001f) {
                        val authored = live.window ?: start
                        live.placement(resizedMagnifier(authored, factor), true)
                    } else entity.setScale(submittedScale * resources.presentationScale)
                    resources.resizeStart = null
                    live.moving(false)
                }
            }
        } else {
            resources.corners.cancel()
            if (resources.resizing) {
                entity.setScale(submittedScale * resources.presentationScale)
                resources.resizing = false
                resources.resizeStart = null
                live.moving(false)
            }
        }
    }

    /** Preview a corner resize with the entity's scale. The release commits the size. */
    private fun showResize() {
        val factor = resources.resizeFactor * resources.presentationScale
        if (submittedScale.x == submittedScale.y && submittedScale.y == submittedScale.z)
            entity.setScale(submittedScale.x * factor)
        else entity.setScale(submittedScale * factor)
    }
}
