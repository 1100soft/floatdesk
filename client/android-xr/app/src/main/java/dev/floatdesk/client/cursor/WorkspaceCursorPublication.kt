package dev.floatdesk.client.cursor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.pane.magnifierContentRect
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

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
            val patches = mutableListOf<CursorPatch>()
            var mapViewer =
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
            var gain = 1f
            if (
                topologyEnabled &&
                    head != null &&
                    desktop != null &&
                    sourceBounds != null &&
                    regions.isNotEmpty()
            ) {
                fun desktopPatch(view: Pose): CursorPatch? =
                    cursorPatches(
                            "desktop",
                            desktop.pose,
                            desktop.width,
                            desktop.height,
                            desktop.mesh,
                            sourceBounds,
                            view,
                            divisions = 1,
                            projectBounds = true,
                        )
                        .firstOrNull()
                        ?.takeIf { it.valid() }
                val base =
                    desktopPatch(mapViewer ?: head)
                        ?: run {
                            mapViewer = head
                            desktopPatch(head)
                        }
                val cursorView = mapViewer ?: head
                val authored = file.unfocusedDesktop
                gain =
                    if (authored != null && desktop.width > 0f && desktop.height > 0f)
                        minOf(
                                authored.physicalWidthM / desktop.width,
                                authored.physicalHeightM / desktop.height,
                            )
                            .coerceIn(.01f, 1f)
                    else 1f
                if (base != null)
                    patches +=
                        base
                            .copy(depth = ViewLayers.DesktopDistanceM)
                            .desktopScreens(regions.map { it.first })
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
                for (submission in submittedSurfaces.visiblePanes()) {
                    val key = submission.key
                    val pane = submission.geometry
                    if (!includePane(key, file)) continue
                    val source =
                        if (key == PaneKeys.Reference) mapping?.sourceBounds else submission.source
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
            }
            val topology = CursorTopology(patches).logicalPixels().copy(scale = gain to gain)
            if (holdCursorMap(topologyEnabled, file.cursorRemap, topology.patches.isNotEmpty())) {
                delay(200)
                continue
            }
            connection.layoutMapDebug =
                if (file.layoutModeActive) topology.debugSegments() else floatArrayOf()
            connection.publishCursorMap(if (file.cursorRemap) topology else CursorTopology())
            delay(200)
        }
    }
}
