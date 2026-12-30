package dev.floatdesk.client.layout

import android.util.Log
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.palm.PalmAction
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.pane.magnifierContentRect
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore

/** Execute layout history, preset and support-adjustment actions against the current workspace. */
internal fun executeLayoutCommand(
    action: PalmAction,
    workspace: WorkspaceFile,
    busy: Boolean,
    store: WorkspaceStore,
    connection: DeskConnection,
    submissions: SubmittedSurfaces,
    units: Float,
    viewer: Pose?,
    revision: Int,
    includePane: (String, WorkspaceFile) -> Boolean,
    onAdjusted: (WorkspaceFile, String, Boolean) -> Unit,
    onRestored: (WorkspaceFile) -> Unit,
    onPreviews: (List<FloatArray?>) -> Unit,
) {
    if (busy) return
    when (action) {
        PalmAction.UNDO,
        PalmAction.REDO -> {
            val restored = store.stepLayout(workspace, if (action == PalmAction.UNDO) -1 else 1)
            Log.i("FloatdeskLayout", "op=palm_result action=$action applied=${restored!=null}")
            restored?.let(onRestored)
        }
        PalmAction.ALIGN_AXES,
        PalmAction.SNAP_OBJECTS,
        PalmAction.FACE_USER,
        PalmAction.AUTO_ADJUST -> {
            if (viewer == null) return
            val adjustment =
                when (action) {
                    PalmAction.ALIGN_AXES -> LayoutAdjustment.ALIGN
                    PalmAction.SNAP_OBJECTS -> LayoutAdjustment.SNAP
                    PalmAction.FACE_USER -> LayoutAdjustment.FACE
                    else -> LayoutAdjustment.AUTO
                }
            val visiblePanes =
                submissions
                    .visiblePanes()
                    .filter { !PaneKeys.isMenu(it.key) && includePane(it.key, workspace) }
                    .map { it.geometry }
            val contentSizes =
                visiblePanes
                    .mapNotNull { pane ->
                        pane.layoutFootprint?.id?.let { id ->
                            val image = magnifierContentRect(pane)
                            id to
                                (pane.width * (image.right - image.left) to
                                    pane.height * (image.bottom - image.top))
                        }
                    }
                    .toMap()
            val aspects = contentSizes.mapValues { (_, size) -> size.first / size.second }
            val adjusted =
                try {
                    workspace.adjustLayout(
                        adjustment,
                        viewer,
                        units,
                        contentSizes,
                        contentSizes.keys,
                        workspace.supportSeats(contentSizes.keys, aspects),
                    )
                } catch (failure: IllegalArgumentException) {
                    Log.w("Floatdesk", "Layout adjustment rejected invalid geometry", failure)
                    null
                }
            if (adjusted != null && adjusted !== workspace)
                onAdjusted(adjusted, adjustment.name.lowercase(), false)
        }
        PalmAction.RESET_SUPPORT -> {
            val reset =
                try {
                    val inputs =
                        supportResetInputs(
                            workspace,
                            connection.workspaceInfo.value,
                            submissions,
                            connection.windowCaptures::source,
                        )
                    Log.i(
                        "FloatdeskLayout",
                        "op=reset_support active_panels=${inputs.activePanels}",
                    )
                    workspace.resetSupportObjects(
                        units,
                        inputs.activePanels,
                        inputs.magnifierAspects,
                    )
                } catch (failure: IllegalArgumentException) {
                    Log.w("Floatdesk", "Support reset rejected invalid geometry", failure)
                    null
                }
            Log.i(
                "FloatdeskLayout",
                "op=palm_result action=$action applied=${reset!=null && reset!==workspace}",
            )
            if (reset != null && reset !== workspace) {
                val before = workspace.fixedMagnifiers.associateBy { it.id }
                reset.fixedMagnifiers.forEach { next ->
                    val old = before[next.id]
                    Log.i(
                        "FloatdeskLayout",
                        "op=reset_magnifier pane=${next.id} before=${old?.widthM}x${old?.heightM} after=${next.widthM}x${next.heightM} revision=${revision+1}",
                    )
                }
                val beforePanels = workspace.systemPanels.associateBy { it.id }
                reset.systemPanels.forEach { next ->
                    val old = beforePanels[next.id]
                    Log.i(
                        "FloatdeskLayout",
                        "op=reset_panel pane=${next.id} before=${old?.widthM}x${old?.heightM} after=${next.widthM}x${next.heightM} revision=${revision+1}",
                    )
                }
                onAdjusted(reset, "reset support", true)
            }
        }
        PalmAction.SAVE_1,
        PalmAction.SAVE_2,
        PalmAction.SAVE_3 -> {
            store.saveLayoutSlot(
                action.ordinal - PalmAction.SAVE_1.ordinal,
                workspace,
                connection.layoutMapDebug,
            )
            onPreviews(store.layoutPreviews())
        }
        PalmAction.LOAD_1,
        PalmAction.LOAD_2,
        PalmAction.LOAD_3 -> {
            val restored =
                store.restoreLayoutSlot(action.ordinal - PalmAction.LOAD_1.ordinal, workspace)
            Log.i("FloatdeskLayout", "op=palm_result action=$action applied=${restored!=null}")
            restored?.let(onRestored)
        }
        else -> error("Not a layout command: $action")
    }
}
