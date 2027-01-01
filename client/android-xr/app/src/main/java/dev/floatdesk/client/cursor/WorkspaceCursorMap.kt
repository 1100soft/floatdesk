package dev.floatdesk.client.cursor

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.pane.magnifierContentRect
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.SubmittedPane
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.workspaceSeat

/**
 * The cursor map of the presented desktop and panes, in desktop pixels. Empty if there is nothing
 * to map.
 *
 * It is seen from the saved seat in the axes of the layout origin, so neither the head nor the gaze
 * changes it. The screens keep their exact pixels, and everything else is placed around them. A
 * popup counts at the depth of the pane it belongs to, not where it was brought forward to, and a
 * menu on a popup sheet continues the picture of its parent. [units] are scene units per metre.
 */
internal fun workspaceCursorMap(
    file: WorkspaceFile,
    desktop: SubmittedDesktop,
    units: Float,
    submissions: SubmittedSurfaces,
    includePane: (String, WorkspaceFile) -> Boolean,
): CursorTopology {
    val none = CursorTopology(scale = 1f to 1f)
    val mapping = desktop.sourceMapping ?: return none
    val sourceBounds = mapping.sourceBounds ?: return none
    val seat = file.workspaceSeat(units) ?: return none
    val chart =
        desktopChart(
            seat.position,
            file.layoutOrigin,
            desktop.pose,
            desktop.width,
            desktop.height,
            desktop.mesh?.takeUnless { it.planar }?.center,
        ) ?: return none
    val screens =
        mapping.sourceRegions().map { (source, _) ->
            cursorPatch("desktop", source, source, ViewLayers.DesktopDistanceM, false)
        }
    fun footprint(submission: SubmittedPane): SurfaceFootprint? {
        val pane = submission.geometry
        val place = submission.attached ?: pane
        return surfaceFootprint(
            chart,
            place.pose,
            place.width,
            place.height,
            if (pane.mesh?.planar == false) floatArrayOf(0f, 0f, 0f) else null,
            magnifierContentRect(pane),
            sourceBounds,
            mapping::surroundingDesktopPoint,
        )
    }
    // Null for a pane that continues no other one, or while that one is not shown.
    fun continued(submission: SubmittedPane, source: FocusRect): FocusRect? {
        val parent = submission.continues?.let(submissions::pane) ?: return null
        return continuedBounds(
            footprint(parent)?.bounds ?: return null,
            parent.source ?: return null,
            source,
        )
    }
    val panes =
        submissions.visiblePanes().mapNotNull { submission ->
            val key = submission.key
            val depth = submission.geometry.layerDistanceM
            if (!includePane(key, file)) return@mapNotNull null
            val source =
                (if (key == PaneKeys.Reference) sourceBounds else submission.source)
                    ?: return@mapNotNull null
            continued(submission, source)?.let { cursorPatch(key, it, source, depth, true) }
                ?: footprint(submission)?.let {
                    cursorPatch(key, it.bounds, source, depth, true, it.outline)
                }
        }
    val authored = file.unfocusedDesktop
    val gain =
        if (authored != null && desktop.width > 0f && desktop.height > 0f)
            minOf(
                    authored.physicalWidthM / desktop.width,
                    authored.physicalHeightM / desktop.height,
                )
                .coerceIn(.01f, 1f)
        else 1f
    val valid = screens.filter { it.valid() }
    if (valid.isEmpty()) return none
    return CursorTopology(valid + panes.filter { it.valid() }, gain to gain)
}
