// The menus and dialogs of the windows in magnifiers, on one popup sheet for each magnifier.
package dev.floatdesk.client.pane

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.surface.SubmittedPane
import dev.floatdesk.client.workspace.Pose

/**
 * Show what belongs to the window of each magnifier in [magnifiers], all keys of the workspace.
 * [rendered] are those that are to be shown now. Detached windows are left to
 * [WorkspaceCompanionPanes], because they have captures of their own.
 *
 * [paneRevision] changes with every submitted pane, and [visible] is false while the workspace is
 * hidden.
 */
@Composable
internal fun WorkspaceMagnifierMenus(
    scene: PopupSheetScene,
    magnifiers: List<String>,
    rendered: List<Pair<String, MagnifiedWindow>>,
    paneRevision: Int,
    visible: Boolean,
    seat: Pose,
    viewHalfAngles: FloatArray,
) {
    for (ownerKey in magnifiers) key(ownerKey) {
        val state = remember { PopupSheetState(ownerKey) }
        val ownerId = rendered.firstOrNull { it.first == ownerKey }?.second?.id
        val owner =
            remember(paneRevision, ownerId) {
                scene.submittedSurfaces.pane(ownerKey)?.takeIf { it.geometry.id == ownerId }
            }
        val popups =
            if (!visible || !scene.curved || owner == null || ownerId == null) emptyList()
            else
                childPaneOrder(ownerId, scene.connection.windowCaptures.popups(ownerId)).filter {
                    !it.detached
                }
        val sheet =
            if (owner == null) null
            else magnifierSheet(ownerKey, owner, popups, state, seat, viewHalfAngles, scene)
        val stack = popups.map { it.id }
        LaunchedEffect(stack) {
            if (stack.isNotEmpty())
                Log.i("Floatdesk", "popup sheet owner=$ownerId menus=$stack area=${state.area}")
        }
        PopupSheetPane(
            scene,
            state,
            sheet,
            popups.firstOrNull()?.id,
            ownerShown = { scene.submittedSurfaces.pane(ownerKey) != null },
            seat = seat,
            ownerId = ownerId,
            attachedAt = owner?.let { (it.attached ?: it.geometry).pose.position },
        )
    }
}

/** The sheet for [popups], laid out around the place that the first would have as a single pane. */
private fun magnifierSheet(
    ownerKey: String,
    owner: SubmittedPane,
    popups: List<DesktopWindow>,
    state: PopupSheetState,
    seat: Pose,
    viewHalfAngles: FloatArray,
    scene: PopupSheetScene,
): PopupSheet? {
    val first = popups.firstOrNull() ?: return null
    val anchor =
        companionPanePlacement(
                ownerKey,
                owner,
                owner,
                first,
                0,
                seat,
                viewHalfAngles,
                scene.tracking.desktopSphereRadius,
            )
            ?.pane ?: return null
    return popupSheet(
        owner.geometry.id,
        anchor,
        first,
        popups,
        withOwner = false,
        seat,
        state.areaFor(first.id),
    )
}
