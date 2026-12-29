package dev.floatdesk.client.pane

import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.farFrom
import dev.floatdesk.client.surface.SubmittedPane
import dev.floatdesk.client.workspace.Pose
import kotlin.math.sqrt

/**
 * A placed companion window. [far] tells that it is detached or lies away from its parent window,
 * so it is fitted into the view and not onto the parent.
 */
internal data class CompanionPanePlacement(val pane: MagnifiedWindow, val far: Boolean)

/**
 * Keep each higher X11 sibling in front after desktop clearance while preserving its angular
 * footprint.
 */
internal fun companionStackPane(
    pane: MagnifiedWindow,
    viewer: Pose,
    previousSiblingRange: Float?,
    gapM: Float = .003f,
): Pair<MagnifiedWindow, Float> {
    val ray = FloatArray(3) { pane.pose.position[it] - viewer.position[it] }
    val range = sqrt(ray.sumOf { (it * it).toDouble() }).toFloat()
    if (!range.isFinite() || range < .0001f) return pane to range
    val gap = gapM.coerceAtLeast(0f) * pane.units
    val placedRange =
        previousSiblingRange?.takeIf { it.isFinite() }?.let { minOf(range, it - gap) } ?: range
    if (placedRange <= .0001f || placedRange >= range) return pane to range
    val scale = placedRange / range
    val position = FloatArray(3) { viewer.position[it] + ray[it] * scale }
    return pane.copy(
        pose = pane.pose.copy(position = position),
        width = pane.width * scale,
        height = pane.height * scale,
        mesh = pane.mesh?.uniformlyScaled(scale),
        layerDistanceM = placedRange / pane.units,
    ) to placedRange
}

/** Place [popup] relative to its parent as presented. Null while the parent is not shown. */
internal fun companionPanePlacement(
    ownerKey: String,
    owner: SubmittedPane?,
    parent: SubmittedPane?,
    popup: DesktopWindow,
    siblingIndex: Int,
    viewer: Pose,
    viewHalfAngles: FloatArray,
    desktopRadius: Float?,
): CompanionPanePlacement? {
    val submitted = parent ?: return null
    val bounds = submitted.source ?: return null
    val parentPane = submitted.geometry
    val parentId = popup.transientFor ?: parentPane.id
    val source =
        DesktopWindow(
            parentId,
            bounds.left.toInt(),
            bounds.top.toInt(),
            (bounds.right - bounds.left).toInt(),
            (bounds.bottom - bounds.top).toInt(),
        )
    val far = !PaneKeys.isSystem(ownerKey) && (popup.detached || popup.farFrom(source))
    val sticky =
        stickyMagnifier(
            parentPane,
            source,
            popup,
            viewer,
            siblingIndex,
            viewHalfAngles = viewHalfAngles.takeIf { far },
            center = owner?.geometry?.takeIf { far },
        )
    // Position the child next to its direct parent, but fit each nested level against the
    // root pane. Re-fitting against the previous submenu pulls every level closer to the eye.
    return CompanionPanePlacement(
        foregroundMagnifierPopup(owner?.geometry ?: parentPane, sticky, viewer, desktopRadius),
        far,
    )
}
