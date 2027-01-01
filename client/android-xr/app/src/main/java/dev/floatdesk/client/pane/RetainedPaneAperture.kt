package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.workspace.Pose

/** One retained canvas frame is shared by video aperture, input, submitted geometry and grabs. */
internal data class RetainedPaneFrame(
    val pane: MagnifiedWindow,
    val canvasAperture: MagnifiedWindow,
    val presentationScale: Float,
    val sizeScale: Float,
    val canvasSphere: MonitorMesh,
    val presentedSphere: MonitorMesh,
)

/** Use canvas-local extents for both the pane's collider and the video aperture. */
internal fun retainedPaneAperture(
    requested: MagnifiedWindow,
    canvas: MagnifiedWindow,
    viewer: Pose,
    child: Boolean,
    presentationScale: Float,
    resizable: Boolean = false,
): MagnifiedWindow {
    val extent = canvas.width - .01f * canvas.units
    val aspect = requested.sourceWidth.toFloat() / requested.sourceHeight.coerceAtLeast(1)
    val (width, height) =
        if (child || resizable)
            companionApertureSize(requested.width, requested.height, presentationScale)
        else (extent * minOf(1f, aspect)) to (extent * minOf(1f, 1f / aspect))
    val sphere = requireNotNull(canvas.mesh)
    val pose =
        if (requested.fixed) requested.pose
        else if (requested.anchoredPlacement) aimRetainedPaneSphere(requested.pose, sphere, viewer)
        else centerPaneSphere(requested.pose, sphere, viewer)
    return requested.copy(
        pose = pose,
        width = width,
        height = height,
        mesh = sphere.forSphericalAperture(width, height),
    )
}

/**
 * The scale at which a flat canvas shows a pane at its presented size. It must not depend on the
 * scale of the previous frame, or the pane alternates between two sizes while it differs from its
 * canvas.
 */
internal fun flatPaneScale(presented: MagnifiedWindow, canvas: MagnifiedWindow): Float =
    (presented.width / canvas.width).takeIf { it.isFinite() && it > 0f } ?: 1f

/** Convert one submitted pane frame into the retained canvas frame used by both video and input. */
internal fun retainedPaneCanvasFrame(
    pane: MagnifiedWindow,
    presentationScale: Float,
): MagnifiedWindow {
    val scale = presentationScale.takeIf { it.isFinite() && it > 0f } ?: 1f
    return pane.copy(
        width = pane.width / scale,
        height = pane.height / scale,
        mesh = pane.mesh?.uniformlyScaled(1f / scale),
    )
}

/**
 * Keep the aperture, hit patches, and submitted pane on one retained-sphere frame. Grow the canvas
 * transform only after its spare area is exhausted; the aperture itself always remains inside the
 * pixels and triangles the native surface owns.
 *
 * The meshes of [previous] are used again if they would be the same. That is the case in most
 * frames, and building them for every pane was a seventh of the app's work on the main thread.
 */
internal fun retainedPaneFrame(
    pane: MagnifiedWindow,
    canvas: MagnifiedWindow,
    depthScale: Float,
    previous: RetainedPaneFrame? = null,
): RetainedPaneFrame {
    val depth = depthScale.takeIf { it.isFinite() && it > 0f } ?: 1f
    val sphere = requireNotNull(canvas.mesh)
    val availableWidth = (canvas.width - .01f * canvas.units).coerceAtLeast(.001f)
    val availableHeight = (canvas.height - .01f * canvas.units).coerceAtLeast(.001f)
    val sizeScale =
        maxOf(1f, pane.width / (availableWidth * depth), pane.height / (availableHeight * depth))
    val scale = depth * sizeScale
    val width = (pane.width / scale).coerceAtMost(availableWidth).coerceAtLeast(.001f)
    val height = (pane.height / scale).coerceAtMost(availableHeight).coerceAtLeast(.001f)
    val same = previous?.takeIf {
        it.canvasSphere === sphere &&
            it.presentationScale == scale &&
            it.canvasAperture.width == width &&
            it.canvasAperture.height == height
    }
    val apertureMesh = same?.canvasAperture?.mesh ?: sphere.forSphericalAperture(width, height)
    val local = pane.copy(width = width, height = height, mesh = apertureMesh)
    val presented =
        local.copy(
            width = width * scale,
            height = height * scale,
            mesh = same?.pane?.mesh ?: apertureMesh.uniformlyScaled(scale),
        )
    return RetainedPaneFrame(
        presented,
        local,
        scale,
        sizeScale,
        sphere,
        same?.presentedSphere ?: sphere.uniformlyScaled(scale),
    )
}

/** Reproject a retained contact UV against the exact pane frame being acquired. */
internal fun retainedPaneContactLocal(pane: MagnifiedWindow, uv: Pair<Float, Float>): FloatArray? {
    if (
        !uv.first.isFinite() || !uv.second.isFinite() || uv.first !in 0f..1f || uv.second !in 0f..1f
    )
        return null
    val flat = floatArrayOf((uv.first - .5f) * pane.width, (.5f - uv.second) * pane.height, 0f)
    return pane.mesh?.project(flat, onTriangles = true) ?: flat
}
