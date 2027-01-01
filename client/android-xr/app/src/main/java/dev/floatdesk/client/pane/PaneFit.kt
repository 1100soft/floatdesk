package dev.floatdesk.client.pane

import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.workspace.Pose

/**
 * Where one pane may be placed. Every path that fits, scales or poses the pane uses this one rule.
 *
 * [projectionEye] is the eye that the pane's canvas is built for.
 */
internal class PaneFit(
    private val request: PaneRequest,
    private val live: PaneLive,
    val projectionEye: Pose,
) {
    private val resources = request.resources
    private val tracking = request.tracking
    private val submittedSurfaces = request.submittedSurfaces

    /** The pane that was last presented on this surface before the run. */
    val old = resources.rendered

    fun keepsDepth(frame: MagnifiedWindow) =
        keepsAuthoredPaneDepth(frame.fixed, request.foregroundOwnerKey, live.foregroundBelowKeys)

    /**
     * Whether the canvas is presented as it was built. The canvas of a popup sheet exists before
     * its menus and serves all of them, so it is scaled to their distance even where they keep it.
     * Otherwise a near menu would get only the middle of the canvas, and few pixels.
     */
    fun keepsCanvas(frame: MagnifiedWindow) = request.sheet == null && keepsDepth(frame)

    /** Whether this is a transient pane that must be shown in front of others. */
    fun coversPanes() = request.foregroundOwnerKey != null || live.foregroundBelowKeys.isNotEmpty()

    /** Move a frame in front of whatever it must clear, or leave its depth alone. */
    fun fitForeground(
        frame: MagnifiedWindow,
        eye: Pose,
        previous: MagnifiedWindow? = null,
    ): MagnifiedWindow {
        val owner = request.foregroundOwnerKey?.let(submittedSurfaces::pane)?.geometry
        val below = live.foregroundBelowKeys
        return when {
            keepsDepth(frame) -> frame
            below.isNotEmpty() ->
                foregroundMagnifierPopup(
                    below.mapNotNull { submittedSurfaces.pane(it)?.geometry },
                    frame,
                    eye,
                    tracking.desktopSphereRadius,
                )
            owner != null ->
                foregroundMagnifierPopup(owner, frame, eye, tracking.desktopSphereRadius)
            request.companionOwnerId != null || resources.freePlaced -> frame
            else -> placePaneInsideDesktop(frame, eye, tracking.desktopSphereRadius, previous)
        }
    }

    /** The [presented] pane at the depth it belongs to, or null if it was not brought forward. */
    fun attached(presented: MagnifiedWindow, eye: Pose): MagnifiedWindow? =
        live.attachedAt?.let { paneAtAttachedDepth(presented, it, eye) }

    /** Fit a newly requested placement, with a mesh for [projectionEye]. */
    fun requestPlacement(window: MagnifiedWindow): MagnifiedWindow {
        val frame =
            if (request.projectFrame)
                magnifierFrame(window, window, projectionEye, request.units(), true)
            else projectPaneAtPlacement(window, window, projectionEye, true)
        return if (coversPanes()) fitForeground(frame, projectionEye)
        else if (request.companionOwnerId != null || frame.fixed) frame
        else placePaneInsideDesktop(frame, projectionEye, tracking.desktopSphereRadius)
    }

    /** Whether a companion or shell popup is an opening in a retained sphere. */
    fun usesChildAperture(requested: MagnifiedWindow) =
        usesRetainedPaneAperture(
            request.transientSurface,
            requested.spherical,
            requested.mesh != null,
            RenderPolicy.CustomMeshes,
        )

    /**
     * The scale at which the canvas that exists now would show the magnifier [requested], see
     * [PaneCanvas.keptScale]. It changes only with the magnifier or its size. Otherwise every other
     * window in it would bend the picture a little differently, because the head has moved.
     */
    fun keptScale(requested: MagnifiedWindow): Float {
        val canvas = resources.baseGeometry
        return if (request.slot == null || canvas == null || !requested.spherical) 1f
        else if (!resources.newOccupant && resources.authoredSize == request.authoredSize)
            resources.keptScale
        else magnifierCanvasScale(canvas, requested.pose, projectionEye)
    }

    /** Whether the native canvas that exists now can also show [requested]. */
    fun canKeepGeometry(requested: MagnifiedWindow): Boolean {
        val canvas = resources.baseGeometry
        // Every sheet takes the same share of the view, so one canvas fits all, see [keepsCanvas].
        if (request.sheet != null) return resources.entity != null && canvas != null
        if (request.slot != null && requested.spherical)
            return resources.entity != null &&
                canvas != null &&
                magnifierCanvasFits(
                    canvas,
                    keptScale(requested),
                    requested.width,
                    requested.height,
                    requested.units,
                )
        val childApertureFits: (() -> Boolean)? =
            if (usesChildAperture(requested))
                ({
                    resources.baseGeometry?.let { canvas ->
                        val scale =
                            retainedPaneDepthScale(
                                requested.pose,
                                projectionEye,
                                requireNotNull(canvas.mesh),
                            )
                        val (width, height) =
                            companionApertureSize(requested.width, requested.height, scale)
                        width <= canvas.width && height <= canvas.height
                    } == true
                })
            else null
        return canReuseNativePane(
            resources.entity != null,
            old,
            requested,
            request.savedPaneSize != null,
            resources.authoredSize,
            request.authoredSize,
            childApertureFits,
        )
    }
}
