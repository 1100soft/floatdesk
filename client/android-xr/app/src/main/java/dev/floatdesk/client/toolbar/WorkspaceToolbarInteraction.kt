package dev.floatdesk.client.toolbar

import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import dev.floatdesk.client.geometry.cross3
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.input.PointerControl
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.manipulation.foregroundGlowPoint
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.MagnifierContacts
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile

/**
 * The place of the toolbar for [target], in front of everything it would overlap and facing
 * [viewer]. It has the same apparent size at every distance. [unit] is scene units per metre.
 */
internal fun workspaceToolbarStrip(
    target: ToolbarTarget?,
    unit: Float,
    viewer: Pose?,
    desktopRange: Float?,
    submissions: SubmittedSurfaces,
    windows: List<DesktopWindow>,
    occluders: () -> List<MagnifiedWindow>,
): ToolbarStrip? {
    viewer ?: return null
    val anchor = toolbarAnchor(target, submissions, windows) ?: return null
    val range = distance(viewer.position, anchor.point)
    val lifted = foregroundGlowPoint(anchor.point, viewer.position, unit, desktopRange)
    val normal = subtract(viewer.position, lifted)
    val projectedUp = cross3(normal, anchor.right)
    val up =
        projectedUp.takeIf { distance(it, FloatArray(3)) > .0001f }
            ?: rotateVector(viewer.rotation, 0f, 1f, 0f)
    val rotation =
        Quaternion.fromLookTowards(
            Vector3(normal[0], normal[1], normal[2]),
            Vector3(up[0], up[1], up[2]),
        )
    val apparent =
        distance(viewer.position, lifted).coerceIn(.20f * unit, maxOf(.20f * unit, range))
    return toolbarStrip(
            Pose(lifted, floatArrayOf(rotation.x, rotation.y, rotation.z, rotation.w)),
            apparent * .075f,
            anchor.magnifier,
        )
        .inFrontOfPanes(viewer, occluders(), unit, desktopRange)
}

/** Whether the eyes are on a shown toolbar panel. */
internal fun WorkspaceToolbarUi.gazeOver(rays: List<Pair<FloatArray, FloatArray>>): Boolean =
    target != null &&
        rays.any { (origin, direction) -> panels.get().any { it.contains(origin, direction) } }

/**
 * Close the snap grid when nothing has pointed at it for a while. Returns whether the toolbar is in
 * use, which keeps other hover targets away. [grips] are hand positions by side.
 */
internal fun WorkspaceToolbarUi.updatePresence(
    now: Long,
    rays: List<Pair<FloatArray, FloatArray>>,
    desktopHands: Map<String, PointerTarget>,
    grips: Map<String, FloatArray>,
    desktopContact: (PointerTarget) -> FloatArray?,
    toolbarGaze: Boolean,
): Boolean {
    val surface = gridSurface.get()
    val gridGaze =
        surface != null && rays.any { (origin, direction) -> surface.contains(origin, direction) }
    val gridAim =
        surface != null &&
            desktopHands.any { (side, hit) ->
                val start = grips[side] ?: return@any false
                val contact = desktopContact(hit) ?: return@any false
                surface.contains(start, subtract(contact, start))
            }
    if (expanded) {
        gridPresence.update(now, gridHovered || gridDragging || gridGaze || gridAim)
        if (gridPresence.expired(now)) expanded = false
    } else gridPresence.clear()
    return target != null && (hovered || gridHovered || gridDragging || expanded || toolbarGaze)
}

/**
 * Advance the highlight and the open toolbar by one frame, from what the hands, the pointer and the
 * eyes are on. [blocked] closes the toolbar unless it is in use.
 */
internal fun WorkspaceToolbarUi.updateHover(
    now: Long,
    workspace: WorkspaceFile,
    info: WorkspaceInfo?,
    capturedChildren: Map<Long, List<DesktopWindow>>,
    pointerControl: PointerControl,
    paneGaze: Triple<MagnifiedWindow, Pair<Float, Float>, String>?,
    panelHands: Map<String, PointerTarget>,
    hoverHands: Map<String, PointerTarget>,
    magnifierHands: MagnifierContacts,
    magnifierPointerHover: Map<String, Pair<Boolean, Boolean>>,
    rawDesktopGazeTarget: PointerTarget?,
    hudReading: Boolean,
    contentEyeRays: List<Pair<FloatArray, FloatArray>>,
    viewerPoint: FloatArray?,
    desktopContact: (PointerTarget) -> FloatArray?,
    desktopPoint: (Int, Float, Float) -> Pair<Float, Float>?,
    toolbarEngaged: Boolean,
    blocked: Boolean,
    submissions: SubmittedSurfaces,
    stripFor: (ToolbarTarget?) -> ToolbarStrip?,
) {
    val systemGaze = if (hudReading) null else pointerControl.systemGaze()
    val hover =
        toolbarHoverTarget(
            pointerControl.systemGazeEnabled,
            paneGaze?.third,
            panelHands,
            hoverHands,
            magnifierPointerHover,
            systemGaze,
            rawDesktopGazeTarget,
            isMagnifier = { key ->
                key == PaneKeys.Reference || workspace.fixedMagnifiers.any { it.id == key }
            },
            isDesktopHand = { it !in magnifierHands },
            isWindow = { id -> info?.windows?.any { it.id == id } == true },
            windowAt = { hit ->
                hit.takeIf { it.monitor == 0 }
                    ?.let { desktopPoint(it.monitor, it.u, it.v) }
                    ?.let { (u, v) -> info?.hover(u, v, capturedChildren)?.window?.windowId }
            },
        )
    val stripRays =
        contentEyeRays +
            listOfNotNull(
                systemGaze?.let { g ->
                    desktopContact(g)?.let { point ->
                        viewerPoint?.let { it to subtract(point, it) }
                    }
                }
            )
    val openStrip = strip
    val litStrip = stripFor(selection.highlight)
    val gazeStrip =
        when {
            openStrip != null &&
                stripRays.any { (o, d) -> panels.get().any { it.contains(o, d) } } -> selection.open
            litStrip != null && stripRays.any { (o, d) -> litStrip.containsMarker(o, d) } ->
                selection.highlight
            else -> null
        }
    if (workspace.layoutModeActive) selection.clear()
    else selection.update(now, hover, gazeStrip, toolbarEngaged, blocked)
    if (selection.open != target) {
        val opened = selection.open
        strip = stripFor(opened)
        window =
            when (opened) {
                is ToolbarTarget.Window -> opened.id
                is ToolbarTarget.Magnifier -> submissions.pane(opened.key)?.geometry?.id
                null -> null
            }
        target = opened
    }
    highlight.value = stripFor(selection.highlight?.takeIf { it != selection.open })
}
