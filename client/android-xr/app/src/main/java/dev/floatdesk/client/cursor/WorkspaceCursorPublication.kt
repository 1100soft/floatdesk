package dev.floatdesk.client.cursor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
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
                        unitsPerMeter(),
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
            connection.publishCursorMap(if (file.cursorRemap) topology else CursorTopology())
            delay(200)
        }
    }
}
