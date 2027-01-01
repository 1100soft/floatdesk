package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.surface.RenderPolicy

/**
 * The native canvas for one run of a pane, and how the pane lies on it.
 *
 * A saved pane, companion or shell popup that is curved gets a square canvas on a sphere around the
 * viewer. The pane is an opening in it, so moving and resizing never uploads a mesh. Every other
 * pane fills its own canvas.
 *
 * @property target the pane in canvas units, at presentation scale 1
 * @property base the retained square canvas, or null
 * @property sphericalFit whether the pane is an opening in a retained canvas
 * @property childAperture whether that opening shows a companion or shell popup
 * @property resizable whether the wearer can change the size of that opening
 * @property panePixels pixels of the pane's longer side that the canvas must have room for, or null
 * @property childSphere the canvas sphere of a companion or popup
 * @property initialScale the first scale of that sphere, from the depth of the placement
 * @property fixedSphere the canvas sphere of a saved pane
 * @property keptScale the scale at which a pane that keeps its depth is presented. It is 1 if the
 *   canvas was made for the pane, and differs for a magnifier on a canvas made for another
 *   distance.
 */
internal class PaneCanvas(
    val target: MagnifiedWindow,
    val base: MagnifiedWindow?,
    val sphericalFit: Boolean,
    val childAperture: Boolean,
    val resizable: Boolean,
    val panePixels: Int?,
    val childSphere: MonitorMesh?,
    val initialScale: Float,
    val fixedSphere: MonitorMesh?,
    val keptScale: Float = 1f,
) {
    /** The sphere of the native mesh, or null for a flat pane. */
    val nativeSphere = base?.mesh ?: target.mesh?.takeUnless { it.planar }
}

/**
 * Plan the canvas for [requested]. With [keepGeometry] the pane is laid out on the canvas that
 * exists.
 */
internal fun paneCanvas(
    request: PaneRequest,
    fit: PaneFit,
    requested: MagnifiedWindow,
    childAperture: Boolean,
    keepGeometry: Boolean,
): PaneCanvas {
    val resources = request.resources
    val old = fit.old
    val projectionEye = fit.projectionEye
    val sphericalFit =
        usesRetainedPaneAperture(
            request.resizable || childAperture,
            requested.spherical,
            requested.mesh != null,
            RenderPolicy.CustomMeshes,
        )
    val resizablePane = sphericalFit && request.resizable && request.companionOwnerId == null
    val shellPopup = childAperture && request.companionOwnerId == null
    val baseCanvas =
        if (sphericalFit) {
            resources.baseGeometry
                ?: run {
                    val eye =
                        viewerInMonitor(
                            projectionEye.position,
                            requested.pose.position,
                            requested.pose.rotation,
                        )
                    val radius = kotlin.math.sqrt(eye.sumOf { (it * it).toDouble() }).toFloat()
                    val extent =
                        if (request.sheet != null) requested.width / StandardCanvasShare
                        else if (request.slot != null)
                            magnifierCanvasExtent(
                                requested.width,
                                requested.height,
                                requested.units,
                                radius,
                            )
                        else if (resizablePane)
                            retainedResizablePaneCanvasExtent(
                                requested.width,
                                requested.height,
                                requested.units,
                                radius,
                            )
                        else if (shellPopup)
                            retainedPopupCanvasExtent(
                                requested.width,
                                requested.height,
                                requested.units,
                                radius,
                            )
                        else
                            retainedPaneCanvasExtent(
                                requested.width,
                                requested.height,
                                requested.units,
                                childAperture,
                            )
                    requested.copy(
                        width = extent,
                        height = extent,
                        mesh = MonitorMesh(extent, extent, eye, columns = 32, rows = 20),
                    )
                }
        } else null
    val childSphere = baseCanvas?.mesh?.takeIf { childAperture }
    val keptScale = fit.keptScale(requested)
    val initialScale =
        childSphere?.let { retainedPaneDepthScale(requested.pose, projectionEye, it) } ?: keptScale
    val target =
        if (baseCanvas != null) {
            retainedPaneAperture(
                requested,
                baseCanvas,
                projectionEye,
                childAperture,
                initialScale,
                resizablePane,
            )
        } else if (keepGeometry && request.savedPaneSize != null)
            requested.copy(
                mesh =
                    resources.baseGeometry?.mesh?.forPaneExtent(requested.width, requested.height)
            )
        else if (keepGeometry && old != null) {
            // Scales are relative to the native canvas, not to the size last shown on it.
            val canvas = resources.baseGeometry ?: old
            requested.copy(width = canvas.width, height = canvas.height, mesh = canvas.mesh)
        } else requested
    val fixedSphere =
        baseCanvas?.mesh?.takeIf {
            request.resizable && request.companionOwnerId == null
        }
    return PaneCanvas(
        target,
        baseCanvas,
        sphericalFit,
        childAperture,
        resizablePane,
        when {
            request.sheet != null -> (StandardCanvasPixels * StandardCanvasShare).toInt()
            request.slot != null -> StandardCanvasPixels
            resizablePane -> ResizablePanePixels
            shellPopup -> maxOf(requested.sourceWidth, requested.sourceHeight)
            else -> null
        },
        childSphere,
        initialScale,
        fixedSphere,
        keptScale,
    )
}

/**
 * The first frame on a canvas.
 *
 * @property pane the pane at its first scale
 * @property retained the opening in a retained canvas, or null
 * @property scale the scale of the canvas sphere or flat canvas
 * @property sphere the scaled sphere, where one is needed at the start
 */
internal class PaneInitialFrame(
    val pane: MagnifiedWindow,
    val retained: RetainedPaneFrame?,
    val scale: Float,
    val sphere: MonitorMesh?,
) {
    /** The geometry that is submitted for drawing and input. */
    val submitted = retained?.pane ?: pane

    /** The scale of the native entity. */
    val entityScale = retained?.presentationScale ?: scale
}

/**
 * The first presentation of a new or reused surface, before the frame loop takes over. A curved
 * pane is moved in front of the desktop here, so its first frame is not hidden behind it.
 */
internal fun initialPaneFrame(
    request: PaneRequest,
    fit: PaneFit,
    requested: MagnifiedWindow,
    canvas: PaneCanvas,
): PaneInitialFrame {
    val target = canvas.target
    val tracking = request.tracking
    val initialPresentationScale =
        if (fit.keepsCanvas(requested)) canvas.keptScale
        else
            canvas.fixedSphere?.let {
                retainedDesktopClearanceScale(requested, it, tracking.desktopSphereRadius)
            } ?: canvas.initialScale
    val initialSphere =
        (canvas.childSphere ?: canvas.fixedSphere?.takeIf { initialPresentationScale != 1f })
            ?.uniformlyScaled(initialPresentationScale)
    val initialPresentation =
        if (initialSphere != null)
            target.copy(
                pose =
                    if (request.slot != null) target.pose
                    else aimRetainedPaneSphere(requested.pose, initialSphere, fit.projectionEye),
                width = target.width * initialPresentationScale,
                height = target.height * initialPresentationScale,
                mesh = target.mesh?.uniformlyScaled(initialPresentationScale),
            )
        else target
    val initialRetainedFrame =
        if (canvas.sphericalFit && canvas.base != null)
            retainedPaneFrame(initialPresentation, canvas.base, initialPresentationScale)
        else null
    return PaneInitialFrame(
        initialPresentation,
        initialRetainedFrame,
        initialPresentationScale,
        initialSphere,
    )
}
