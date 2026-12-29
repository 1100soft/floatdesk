package dev.floatdesk.client.cursor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.workspaceChart
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.pane.magnifierContentRect
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.workspaceSeat
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Publish the cursor map to the host five times a second while the scene is active, and to the
 * layout preview.
 *
 * If remapping is on but the geometry is not ready, nothing is published, so the host keeps the
 * last map. [includePane] decides whether a presented pane belongs to the map.
 */
@Composable
internal fun PublishWorkspaceCursorTopology(
    connection: DeskConnection,
    submittedSurfaces: SubmittedSurfaces,
    workspace: () -> WorkspaceFile,
    sceneActive: () -> Boolean,
    displaysOpen: () -> Boolean,
    originPending: () -> Boolean,
    viewer: () -> Pose?,
    unitsPerMeter: () -> Float,
    includePane: (String, WorkspaceFile) -> Boolean,
) {
    LaunchedEffect(
        connection,
        sceneActive(),
        workspace().cursorRemap,
        workspace().layoutModeActive,
        displaysOpen(),
    ) {
        if (!RenderPolicy.CursorTopology) {
            connection.publishCursorMap(CursorTopology())
            return@LaunchedEffect
        }
        while (isActive) {
            val head = viewer()
            val file = workspace()
            val desktop = submittedSurfaces.desktop(0)
            val mapping = desktop?.sourceMapping
            val regions = mapping?.sourceRegions().orEmpty()
            val sourceBounds = mapping?.sourceBounds
            val mapViewer =
                file.cursorMapReference
                    ?: (file.layoutOrigin ?: desktop?.pose)?.let {
                        Pose(
                            transformPoint(
                                it,
                                floatArrayOf(0f, 0f, ViewLayers.DesktopDistanceM * unitsPerMeter()),
                            ),
                            it.rotation,
                        )
                    }
            val topologyEnabled =
                sceneActive() && (file.cursorRemap || file.layoutModeActive) && !displaysOpen()
            // Keep the existing host lease during a brief output handoff.
            // Publishing an empty map here would drop physical cursor ownership.
            if (
                holdCursorMap(
                    topologyEnabled,
                    file.cursorRemap,
                    !originPending() && head != null && desktop != null && regions.isNotEmpty(),
                )
            ) {
                delay(200)
                continue
            }
            val topology =
                if (
                    topologyEnabled &&
                        head != null &&
                        desktop != null &&
                        sourceBounds != null &&
                        regions.isNotEmpty()
                )
                    workspaceCursorMap(
                        file,
                        desktop,
                        head,
                        mapViewer,
                        submittedSurfaces,
                        includePane,
                    )
                else CursorTopology(scale = 1f to 1f)
            if (holdCursorMap(topologyEnabled, file.cursorRemap, topology.patches.isNotEmpty())) {
                delay(200)
                continue
            }
            connection.layoutMapDebug =
                if (file.layoutModeActive) topology.debugSegments() else floatArrayOf()
            connection.layoutMapProposal =
                if (file.layoutModeActive && desktop != null)
                    proposedSegments(
                        chartedPanes(file, desktop, unitsPerMeter(), submittedSurfaces, includePane)
                    )
                else floatArrayOf()
            connection.publishCursorMap(if (file.cursorRemap) topology else CursorTopology())
            delay(200)
        }
    }
}

/**
 * Where the presented panes lie on the origin-aligned chart, in desktop pixels.
 *
 * Only drawn in Layout, next to the current map, until the wearer has compared both.
 */
private fun chartedPanes(
    file: WorkspaceFile,
    desktop: SubmittedDesktop,
    units: Float,
    submissions: SubmittedSurfaces,
    includePane: (String, WorkspaceFile) -> Boolean,
): List<FocusRect> {
    val mapping = desktop.sourceMapping ?: return emptyList()
    val source = mapping.sourceBounds ?: return emptyList()
    val seat = file.workspaceSeat(units) ?: return emptyList()
    val chart =
        workspaceChart(
            seat.position,
            (file.layoutOrigin ?: desktop.pose).rotation,
            desktop.pose,
            desktop.width,
            desktop.height,
            desktop.mesh?.takeUnless { it.planar }?.center,
        ) ?: return emptyList()
    return submissions
        .visiblePanes()
        .filter { includePane(it.key, file) }
        .map { it.geometry }
        .mapNotNull { pane ->
            chartBounds(
                chart,
                pane.pose,
                pane.width,
                pane.height,
                pane.mesh,
                magnifierContentRect(pane),
                source,
                mapping::surroundingDesktopPoint,
            )
        }
}

/**
 * The map of the presented desktop and panes, in desktop pixels.
 *
 * It is seen from [mapViewer], a fixed viewpoint, so that the map does not change with every
 * movement of the [head]. The head is used if the desktop cannot be projected from there.
 */
private fun workspaceCursorMap(
    file: WorkspaceFile,
    desktop: SubmittedDesktop,
    head: Pose,
    mapViewer: Pose?,
    submissions: SubmittedSurfaces,
    includePane: (String, WorkspaceFile) -> Boolean,
): CursorTopology {
    val none = CursorTopology(scale = 1f to 1f)
    val mapping = desktop.sourceMapping ?: return none
    val sourceBounds = mapping.sourceBounds ?: return none
    val regions = mapping.sourceRegions()
    val patches = mutableListOf<CursorPatch>()
    var cursorView = mapViewer ?: head
    fun desktopPatch(view: Pose): CursorPatch? =
        cursorPatches(
                "desktop",
                desktop.pose,
                desktop.width,
                desktop.height,
                desktop.mesh,
                sourceBounds,
                view,
                projectBounds = true,
            )
            .firstOrNull()
            ?.takeIf { it.valid() }
    val base =
        desktopPatch(cursorView)
            ?: run {
                cursorView = head
                desktopPatch(head)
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
    if (base != null)
        patches +=
            base.copy(depth = ViewLayers.DesktopDistanceM).desktopScreens(regions.map { it.first })
    val containedProjection =
        if (base != null && desktop.mesh != null)
            containedCursorProjection(
                desktop.pose,
                desktop.mesh,
                cursorView,
                base.viewBounds,
                mapping::extendedDesktopPoint,
            )
        else null
    for (submission in submissions.visiblePanes()) {
        val key = submission.key
        val pane = submission.geometry
        if (!includePane(key, file)) continue
        val source = if (key == PaneKeys.Reference) sourceBounds else submission.source
        if (source == null) continue
        patches +=
            cursorPatches(
                    key,
                    pane.pose,
                    pane.width,
                    pane.height,
                    pane.mesh,
                    source,
                    cursorView,
                    region = magnifierContentRect(pane),
                    front = true,
                    projectBounds = true,
                    containedProjection = containedProjection,
                )
                .map { it.copy(depth = pane.layerDistanceM) }
    }
    return CursorTopology(patches).logicalPixels().copy(scale = gain to gain)
}
