package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.VideoCutout
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.foregroundCutout
import dev.floatdesk.client.geometry.monitorRayHit
import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.quaternionBetween
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** Translate the retained sphere so its local eye stays at the viewer. */
internal fun centerPaneSphere(pose: Pose, mesh: MonitorMesh, viewer: Pose): Pose {
    val offset = rotateVector(pose.rotation, mesh.eye[0], mesh.eye[1], mesh.eye[2])
    return pose.copy(position = subtract(viewer.position, offset))
}

/** Keep the retained canvas centered on the requested sightline after an authored move. */
internal fun aimRetainedPaneSphere(pose: Pose, mesh: MonitorMesh, viewer: Pose): Pose {
    val centered = centerPaneSphere(pose, mesh, viewer)
    val retainedRay = subtract(centered.position, viewer.position)
    val requestedRay = subtract(pose.position, viewer.position)
    if (distance(pose.position, viewer.position) < .00001f) return centered
    val slide = quaternionBetween(retainedRay, requestedRay)
    return centerPaneSphere(
        pose.copy(rotation = multiplyQuaternion(slide, pose.rotation)),
        mesh,
        viewer,
    )
}

/** Lower bound for every point of the actual pane, including curved triangle chords. */
internal fun paneFrontRadius(pane: MagnifiedWindow, viewer: Pose): Float {
    val localEye = viewerInMonitor(viewer.position, pane.pose.position, pane.pose.rotation)
    val mesh = pane.mesh?.takeUnless { it.planar }
    if (mesh != null) return (mesh.innerRadius - distance(localEye, mesh.eye)).coerceAtLeast(0f)
    val nearest =
        floatArrayOf(
            localEye[0].coerceIn(-pane.width * .5f, pane.width * .5f),
            localEye[1].coerceIn(-pane.height * .5f, pane.height * .5f),
            0f,
        )
    return distance(nearest, localEye)
}

/**
 * The largest distance from the viewer, in scene units, at which a pane still clears the desktop.
 */
private fun desktopPaneLimit(window: MagnifiedWindow, desktopRadius: Float?): Float? {
    val radius = desktopRadius?.takeIf { it.isFinite() && it > 0f } ?: return null
    val nominal = window.nominalLayerDistanceM ?: window.layerDistanceM
    val clearance = window.units * (ViewLayers.DesktopDistanceM - nominal).coerceAtLeast(.015f)
    return (radius - maxOf(clearance, radius * .035f)).coerceAtLeast(radius * .5f)
}

/** Scale the centered retained sphere without changing its angular footprint. */
internal fun retainedDesktopClearanceScale(
    window: MagnifiedWindow,
    canvas: MonitorMesh,
    desktopRadius: Float?,
): Float {
    val limit = desktopPaneLimit(window, desktopRadius) ?: return 1f
    return (limit / canvas.geometryRadius).coerceAtMost(1f)
}

/** Keep the supporting surface inside the desktop sphere along every overlapping eye ray. */
internal fun placePaneInsideDesktop(
    window: MagnifiedWindow,
    viewer: Pose,
    desktopRadius: Float?,
    previous: MagnifiedWindow? = null,
): MagnifiedWindow {
    val limit = desktopPaneLimit(window, desktopRadius) ?: return window
    val nominal = window.nominalLayerDistanceM ?: window.layerDistanceM
    val ray = FloatArray(3) { window.pose.position[it] - viewer.position[it] }
    val range = sqrt(ray.sumOf { (it * it).toDouble() }).toFloat()
    if (range < .0001f) return window
    if (window.spherical) {
        val localEye = viewerInMonitor(viewer.position, window.pose.position, window.pose.rotation)
        val extent =
            maxOf(
                range,
                window.mesh?.let { it.geometryRadius + distance(localEye, it.eye) } ?: range,
            )
        if (extent <= limit + .0001f) return window
        val scale = limit / extent
        val pose =
            window.pose.copy(position = FloatArray(3) { viewer.position[it] + ray[it] * scale })
        val w = window.width * scale
        val h = window.height * scale
        val eye = viewerInMonitor(viewer.position, pose.position, pose.rotation)
        val focus =
            window.mesh?.focus?.let { floatArrayOf(it[0] * scale, it[1] * scale) }
                ?: floatArrayOf(0f, 0f)
        val mesh =
            previous?.mesh?.takeIf {
                it.width == w &&
                    it.height == h &&
                    it.focus?.contentEquals(focus) == true &&
                    eye.indices.all { axis -> abs(it.eye[axis] - eye[axis]) < .001f }
            } ?: MonitorMesh(w, h, eye, columns = 32, rows = 20, focus = focus)
        return window.copy(
            pose = pose,
            width = w,
            height = h,
            mesh = mesh,
            layerDistanceM = minOf(window.layerDistanceM, limit / window.units),
            nominalLayerDistanceM = nominal,
        )
    }
    val eye = viewerInMonitor(viewer.position, window.pose.position, window.pose.rotation)
    val extent =
        hypot(hypot(abs(eye[0]) + window.width * .5f, abs(eye[1]) + window.height * .5f), eye[2])
    if (extent <= limit) return window
    val scale = limit / extent
    return window.copy(
        pose = window.pose.copy(position = FloatArray(3) { viewer.position[it] + ray[it] * scale }),
        width = window.width * scale,
        height = window.height * scale,
        mesh = null,
    )
}

/** Fit the entire popup in front of both the owner and the desktop. */
internal fun foregroundMagnifierPopup(
    owner: MagnifiedWindow,
    popup: MagnifiedWindow,
    viewer: Pose,
    desktopRadius: Float?,
): MagnifiedWindow {
    return foregroundMagnifierPopup(listOf(owner), popup, viewer, desktopRadius)
}

/**
 * Fit a popup in front of all [owners] and the desktop. It moves along its own sightline and
 * shrinks with the distance, so direction and apparent size stay.
 */
internal fun foregroundMagnifierPopup(
    owners: List<MagnifiedWindow>,
    popup: MagnifiedWindow,
    viewer: Pose,
    desktopRadius: Float?,
): MagnifiedWindow {
    val ownerRadius =
        owners
            .mapNotNull { owner ->
                val ownerOrigin = distance(owner.pose.position, viewer.position)
                val ownerFront = paneFrontRadius(owner, viewer)
                val nativeCanvasNear =
                    owner.mesh
                        ?.takeUnless { it.planar }
                        ?.canvasNearDistance(
                            viewerInMonitor(
                                viewer.position,
                                owner.pose.position,
                                owner.pose.rotation,
                            )
                        )
                        ?.takeIf { it > .02f * owner.units } ?: ownerFront
                // A transparent canvas may sort by its full bounds.
                minOf(ownerFront, nativeCanvasNear, ownerOrigin).takeIf { it > .02f * owner.units }
            }
            .minOrNull()
    val radius =
        listOfNotNull(ownerRadius, desktopRadius?.takeIf { it.isFinite() && it > 0f }).minOrNull()
    return placePaneInsideDesktop(popup, viewer, radius)
}

/**
 * Undo a forward fit for the mouse map: [pane] as [viewer] sees it, but as far away as
 * [attachedAt], a point at the depth of the pane it belongs to.
 *
 * The map is seen from the saved seat. A popup that is much nearer than its owner would shift
 * against it there whenever the head is beside the seat, although the wearer sees both together.
 */
internal fun paneAtAttachedDepth(
    pane: MagnifiedWindow,
    attachedAt: FloatArray,
    viewer: Pose,
): MagnifiedWindow {
    val scale =
        distance(attachedAt, viewer.position) / distance(pane.pose.position, viewer.position)
    if (!scale.isFinite() || scale <= 0f) return pane
    val position =
        FloatArray(3) {
            viewer.position[it] + (pane.pose.position[it] - viewer.position[it]) * scale
        }
    return pane.copy(
        pose = pane.pose.copy(position = position),
        width = pane.width * scale,
        height = pane.height * scale,
        mesh = pane.mesh?.uniformlyScaled(scale),
    )
}

/**
 * Whether a pane stays on the radial layer it was placed on, even where another surface overlaps
 * it.
 *
 * Objects that the wearer places are `fixed` and keep their depth. Shell popups and the preview of
 * a dragged window are `fixed` too, because their pose is given, but they are transient: they name
 * the panes they must cover and are fitted in front of those.
 */
internal fun keepsAuthoredPaneDepth(
    fixed: Boolean,
    foregroundOwnerKey: String?,
    foregroundBelowKeys: Set<String>,
): Boolean = fixed && foregroundOwnerKey == null && foregroundBelowKeys.isEmpty()

/** Match the fitted depth with a retained sphere without changing its apparent footprint. */
internal fun retainedPaneDepthScale(pose: Pose, viewer: Pose, nativeSphere: MonitorMesh): Float {
    val range = distance(pose.position, viewer.position)
    return (range / nativeSphere.geometryRadius).takeIf { it.isFinite() && it > 0f } ?: 1f
}

/** Restore compositor ordering only under a pane that has submitted an opaque frame. */
internal fun desktopForegroundCutouts(
    desktop: Pose,
    eye: FloatArray,
    panes: List<MagnifiedWindow>,
    desktopMesh: MonitorMesh?,
): List<VideoCutout> {
    if (desktopMesh == null) return emptyList()
    val localEye = viewerInMonitor(eye, desktop.position, desktop.rotation)
    return panes.mapNotNull { pane ->
        val x = pane.width * .48f
        val y = pane.height * .48f
        // Inscribe the mask. Leave the desktop underneath the outer pixels and stereo edges.
        val outline =
            listOf(
                floatArrayOf(-x, y, 0f),
                floatArrayOf(x, y, 0f),
                floatArrayOf(x, -y, 0f),
                floatArrayOf(-x, -y, 0f),
            )
        val boundary = outline.map { point ->
            val geometry =
                pane.mesh?.takeUnless { it.planar }?.project(point, onTriangles = true) ?: point
            viewerInMonitor(transformPoint(pane.pose, geometry), desktop.position, desktop.rotation)
        }
        val center = viewerInMonitor(pane.pose.position, desktop.position, desktop.rotation)
        // Test the corners as well as the center for partially overlapping panes.
        val gaps =
            (boundary + listOf(center)).mapNotNull { point ->
                monitorRayHit(
                        localEye,
                        subtract(point, localEye),
                        desktopMesh.width,
                        desktopMesh.height,
                        desktopMesh,
                    )
                    ?.let { distance(it, localEye) - distance(point, localEye) }
            }
        if (gaps.isEmpty() || gaps.any { it <= .004f * pane.units }) return@mapNotNull null
        foregroundCutout(localEye, boundary)
    }
}
