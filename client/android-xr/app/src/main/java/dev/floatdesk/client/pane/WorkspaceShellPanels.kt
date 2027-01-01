package dev.floatdesk.client.pane

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.workspaceSeat
import java.util.concurrent.atomic.AtomicReference

/**
 * The panes for Plasma's panels and popups. Returns the requested panes.
 *
 * Panes belong to slots. A window stays in its slot while others come and go, and a slot keeps its
 * surface when its window goes away. A popup's surface also stays when the size changes. Placements
 * belong to the output edge of a panel and not to its window.
 *
 * One chain of popups is shown on the popup sheet of [sheets]. Further ones, and all popups on a
 * flat workspace, use the slots.
 */
@Composable
internal fun WorkspaceShellPanels(
    session: Session,
    magnifierRoot: Entity,
    layoutBasis: MonitorPlacement,
    fixedViewer: Pose,
    magnifierViewer: AtomicReference<Pose?>,
    viewHalfAngles: AtomicReference<FloatArray>,
    connection: DeskConnection,
    systemInfo: WorkspaceInfo?,
    workspace: () -> WorkspaceFile,
    sceneReady: () -> Boolean,
    displaysOpen: Boolean,
    layoutPlacementRevision: Int,
    handTracking: GrabTracking,
    submittedSurfaces: SubmittedSurfaces,
    magnifierHands: MagnifierContacts,
    systemRuntime: MutableMap<Long, MagnifiedWindow>,
    systemPlacements: MutableMap<String, FixedMagnifierPlacement>,
    sheets: PopupSheetScene,
    editing: (Long) -> Boolean,
    onMoving: (Long, Boolean) -> Unit,
    savePlacement: (FixedMagnifierPlacement, Boolean) -> Unit,
): List<MagnifiedWindow> {
    val renderedSystem = mutableListOf<MagnifiedWindow>()
    val sheetRows = shellSheetRows(systemInfo?.systemWindows.orEmpty(), sheets)
    val slotRows = shellSlotRows(sheetRows.separate)
    val shellRows = slotRows.mapNotNull { it.row }
    // The capture reports its own extent, which can be missing until its first frame.
    fun capturedExtent(row: DesktopWindow) =
        connection.windowCaptures.source(row.id)?.takeIf { it.drawable } ?: row
    for ((panelSlot, slot, row) in slotRows) {
        key("system-slot", panelSlot, slot) {
            var retainedRow by remember { mutableStateOf(row) }
            if (row != null) retainedRow = row
            val live = row ?: requireNotNull(retainedRow)
            // Plasma reuses its preview X11 window ID across icons. The live catalogue
            // has the current extent before the retained capture reports another frame.
            val source = if (live.panel) capturedExtent(live) else live
            val output = panelOutput(source, systemInfo)
            val placementKey = panelPlacementKey(source, output)
            val record =
                workspace().systemPanels.firstOrNull { live.panel && it.id == placementKey }
                    ?: systemPlacements.getOrPut(placementKey) {
                        val initial =
                            magnifiedWindow(
                                live.id,
                                source.width,
                                source.height,
                                fixedViewer,
                                viewHalfAngles.get()[0],
                                viewHalfAngles.get()[1],
                                handTracking.unitsPerMeter,
                                workspace().sphericalWarp && RenderPolicy.CustomMeshes,
                                layerDistanceM = ViewLayers.ShellDistanceM,
                            )
                        val vertical = source.height > source.width
                        val x =
                            if (
                                vertical && output != null && source.x < output.x + output.width / 2
                            )
                                -.32f
                            else if (vertical) .32f else 0f
                        val y =
                            if (vertical) 0f
                            else if (output != null && source.y < output.y + output.height / 2) .20f
                            else -.20f
                        val unit = handTracking.unitsPerMeter
                        val point =
                            transformPoint(
                                fixedViewer,
                                floatArrayOf(x * unit, y * unit, -ViewLayers.ShellDistanceM * unit),
                            )
                        val shifted = initial.copy(pose = initial.pose.copy(position = point))
                        saveFixedMagnifier(
                                placementKey,
                                shifted,
                                layoutBasis,
                                handTracking.unitsPerMeter,
                            )
                            .also { saved ->
                                if (live.panel) savePlacement(saved, true)
                            }
                    }
            // Capture reconnects must not resize a persisted visual element.
            val shown = renderedSystem.mapNotNull { pane ->
                shellRows
                    .firstOrNull { it.id == pane.id }
                    ?.let { pane to if (it.panel) capturedExtent(it) else it }
            }
            val entry =
                remember(row, shown.map { it.first.id }) {
                    if (live.panel) null
                    else shellPopupAnchor(source, shown, cursorPoint(connection, systemInfo))
                }
            val attached = entry?.let { (id, _) -> shown.firstOrNull { it.first.id == id } }
            val pane =
                if (attached != null)
                    shellPopupPane(
                        attached.first,
                        attached.second,
                        source,
                        entry.second,
                        fixedViewer,
                        viewHalfAngles.get(),
                    )
                else
                    fixedMagnifier(
                        record,
                        layoutBasis,
                        source,
                        fixedViewer,
                        handTracking.unitsPerMeter,
                        workspace().sphericalWarp && RenderPolicy.CustomMeshes,
                        systemRuntime[live.id],
                        ViewLayers.ShellDistanceM,
                        updateGeometry = false,
                    )
            val enabled = row != null && magnifierSurfacesAllowed(true, sceneReady(), displaysOpen)
            if (enabled) renderedSystem.add(pane)
            LaunchedEffect(row?.id, attached?.first?.id) {
                if (row != null && !row.panel)
                    Log.i(
                        "Floatdesk",
                        "shell popup id=${row.id} parent=${attached?.first?.id} named=${row.transientFor}",
                    )
            }
            // Keyed by the window shown here, not by the one retained while the slot is empty: that
            // window may already be live in another slot. The panel's own cleanup reaches only the
            // callbacks of the window that replaced it.
            DisposableEffect(row?.id) {
                onDispose {
                    row?.id?.let { id ->
                        systemRuntime.remove(id)
                        magnifierHands.release(PaneKeys.system(id))
                        onMoving(id, false)
                    }
                }
            }
            WindowMagnifierPanel(
                session,
                magnifierRoot,
                pane.takeIf { enabled },
                connection,
                false,
                magnifierViewer,
                { handTracking.unitsPerMeter },
                handTracking,
                submittedSurfaces,
                {
                    if (live.panel) {
                        val actual = submittedSurfaces.pane(PaneKeys.shell(live.id))?.geometry
                        Log.i(
                            "FloatdeskLayout",
                            "op=presented_panel pane=$placementKey revision=$layoutPlacementRevision requested=${pane.width}x${pane.height} presented=${actual?.width}x${actual?.height} source=${source.width}x${source.height}",
                        )
                    }
                },
                { message -> Log.w("Floatdesk", message) },
                { side, uv, contact ->
                    magnifierHands.update(
                        PaneKeys.system(live.id),
                        side,
                        uv,
                        pane.id,
                        now = SystemClock.uptimeMillis(),
                        beamContact = contact,
                    )
                },
                { next, manipulated ->
                    systemRuntime[live.id] = next
                    if (manipulated && live.panel) {
                        val saved =
                            saveFixedMagnifier(
                                placementKey,
                                next,
                                layoutBasis,
                                handTracking.unitsPerMeter,
                            )
                        systemPlacements[placementKey] = saved
                        if (live.panel) savePlacement(saved, false)
                    }
                },
                { moving -> onMoving(live.id, moving) },
                allowManipulation = workspace().layoutModeActive && live.panel,
                freeManipulation = workspace().layoutModeActive && live.panel,
                topologyKey = PaneKeys.shell(live.id),
                projectionMode = workspace().sphericalWarp,
                transientSurface = !live.panel,
                previewBounds = row?.takeUnless { it.panel },
                placementViewer = workspace().cursorMapReference.takeIf { live.panel },
                placementOrigin = workspace().workspaceSeat(handTracking.unitsPerMeter),
                placementRevision = layoutPlacementRevision,
                showFrame = false,
                foregroundBelowKeys =
                    if (live.panel) emptySet()
                    else
                        workspace().fixedMagnifiers.map { it.id }.toSet() +
                            PaneKeys.Reference +
                            shellRows.filter { it.panel }.map { PaneKeys.shell(it.id) },
                attachedAt = pane.pose.position.takeUnless { live.panel },
            )
        }
    }
    val visible = magnifierSurfacesAllowed(true, sceneReady(), displaysOpen)
    PanelPopupSheet(
        sheets,
        sheetRows.state,
        sheetRows.root.takeIf { visible },
        sheetRows.root?.let { connection.windowCaptures.popups(it.id) }.orEmpty(),
        renderedSystem.mapNotNull { pane ->
            shellRows
                .firstOrNull { it.panel && it.id == pane.id }
                ?.let { pane to capturedExtent(it) }
        },
        systemInfo,
        fixedViewer,
        viewHalfAngles.get(),
        workspace().fixedMagnifiers.map { it.id }.toSet() + PaneKeys.Reference,
    )
    return renderedSystem
}

/** The cursor in desktop pixels, or null while it is unknown. Changes do not compose again. */
internal fun cursorPoint(connection: DeskConnection, info: WorkspaceInfo?): Pair<Float, Float>? {
    val cursor =
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
            connection.cursors.value[0]?.fragment
        }
    val bounds = info?.bounds()
    return if (cursor?.visible == true && bounds != null)
        (bounds[0] + cursor.normX * bounds[2]) to (bounds[1] + cursor.normY * bounds[3])
    else connection.cursorLocation?.let { it.sourceX to it.sourceY }
}

/**
 * Every slot with the window it shows, or null while it is empty. Panels come first, because popups
 * attach to the panes that are already there.
 */
@Composable
private fun shellSlotRows(rows: List<DesktopWindow>): List<ShellSlot> {
    val (panels, popups) = rows.partition { it.panel }
    return retainedShellSlots(true, panels) + retainedShellSlots(false, popups)
}

/** Assign [rows] of one kind to slots, and remember which window has which slot. */
@Composable
private fun retainedShellSlots(panel: Boolean, rows: List<DesktopWindow>): List<ShellSlot> {
    var retained by remember { mutableStateOf(emptyList<Long?>()) }
    val ids = retainedChildSlots(retained, rows.map { it.id })
    SideEffect { retained = ids }
    return shellSlots(panel, ids, rows)
}
