// The popups of the panels on one popup sheet: which chain it shows, and where.
package dev.floatdesk.client.pane

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.workspace.Pose
import kotlinx.coroutines.delay

/**
 * The shell windows, divided by where they are shown.
 *
 * @property root the popup whose capture is on the sheet, together with its submenus
 * @property separate the panels, and the popups that are not on the sheet
 */
internal class ShellSheetRows(
    val state: PopupSheetState,
    val root: DesktopWindow?,
    val separate: List<DesktopWindow>,
)

/** Divide the shell's [windows], and hold back popups that have only just appeared. */
@Composable
internal fun shellSheetRows(
    windows: List<DesktopWindow>,
    sheets: PopupSheetScene,
): ShellSheetRows {
    val state = remember { PopupSheetState(null) }
    val settling = remember { ShellPopupSettling() }
    var settledCount by remember { mutableIntStateOf(0) }
    var previous by remember { mutableStateOf<Long?>(null) }
    val present = shellPaneRows(windows)
    // Without a panel there is nothing to attach the sheet to.
    val usable = sheets.curved && present.any { it.panel }
    val root = if (usable) popupSheetRoot(previous, present) else null
    SideEffect { previous = root }
    val submenus = popupDescendants(root, present)
    val rows = settling.settled(present, SystemClock.uptimeMillis(), submenus)
    // Compose again when the next popup is due. Nothing else has to change until then.
    LaunchedEffect(present.map { it.id }, settledCount) {
        settling.remaining(SystemClock.uptimeMillis())?.let { wait ->
            delay(wait)
            settledCount++
        }
    }
    val captured =
        root
            ?.let { id -> sheets.connection.windowCaptures.popups(id) }
            .orEmpty()
            .filter { !it.detached }
            .map { it.id }
            .toSet()
    return ShellSheetRows(
        state,
        rows.firstOrNull { it.id == root },
        rows.filter { it.id != root && it.id !in captured },
    )
}

/**
 * Show [root] and its submenus beside the panel it opened from. [panels] are the panels on display,
 * each with the part of the desktop that it shows.
 */
@Composable
internal fun PanelPopupSheet(
    sheets: PopupSheetScene,
    state: PopupSheetState,
    root: DesktopWindow?,
    submenus: List<DesktopWindow>,
    panels: List<Pair<MagnifiedWindow, DesktopWindow>>,
    info: WorkspaceInfo?,
    seat: Pose,
    viewHalfAngles: FloatArray,
    covered: Set<String>,
) {
    val entry =
        remember(root, panels.map { it.first.id }) {
            root?.let { shellPopupAnchor(it, panels, cursorPoint(sheets.connection, info)) }
        }
    val owner = entry?.let { (id, _) -> panels.firstOrNull { it.first.id == id } }
    val sheet =
        if (root == null || owner == null) null
        else
            popupSheet(
                root.id,
                shellPopupPane(owner.first, owner.second, root, entry.second, seat, viewHalfAngles),
                root,
                submenus.filter { it.drawable && !it.detached },
                withOwner = true,
                seat,
                state.areaFor(root.id),
            )
    val stack = listOfNotNull(root?.id) + submenus.map { it.id }
    LaunchedEffect(stack, owner?.first?.id) {
        if (root != null)
            Log.i(
                "Floatdesk",
                "popup sheet panel=${owner?.first?.id} named=${root.transientFor} menus=$stack area=${state.area}",
            )
    }
    PopupSheetPane(
        sheets,
        state,
        sheet,
        root?.id,
        ownerShown = {
            sheets.submittedSurfaces.visiblePanes().any { PaneKeys.isShell(it.key) }
        },
        below = covered + panels.map { PaneKeys.shell(it.first.id) },
        attachedAt = sheet?.pane?.pose?.position,
    )
}
