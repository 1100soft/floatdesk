package dev.floatdesk.client.layout

import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.pane.panelOutput
import dev.floatdesk.client.pane.panelPlacementKey
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.WorkspaceFile

/**
 * What a reset needs to know about the shown objects. [activePanels] are placement keys, and
 * [magnifierAspects] is width over height by record ID.
 */
internal data class SupportResetInputs(
    val activePanels: Set<String>,
    val magnifierAspects: Map<String, Float>,
)

/** Collect that from what is presented, not from what is requested. */
internal fun supportResetInputs(
    workspace: WorkspaceFile,
    info: WorkspaceInfo?,
    submissions: SubmittedSurfaces,
    captureSource: (Long) -> DesktopWindow?,
): SupportResetInputs {
    val activePanels =
        info
            ?.systemWindows
            .orEmpty()
            .filter { it.panel }
            .map { panel ->
                val source = captureSource(panel.id) ?: panel
                panelPlacementKey(source, panelOutput(source, info))
            }
            .toSet()
    val magnifierAspects =
        workspace.fixedMagnifiers
            .mapNotNull { record ->
                val pane = submissions.pane(record.id)?.geometry ?: return@mapNotNull null
                record.id to pane.sourceWidth.toFloat() / pane.sourceHeight
            }
            .toMap()
    return SupportResetInputs(activePanels, magnifierAspects)
}
