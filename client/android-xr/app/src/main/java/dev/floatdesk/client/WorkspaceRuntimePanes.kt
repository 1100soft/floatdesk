// Composition of everything around the desktop: detail patches, magnifiers, panels and toolbars.
//
// As in WorkspaceRuntimeEffects.kt, the functions are not restartable. The viewer pose passed to
// the panes is refreshed by each recomposition of FloatdeskApp, and a restart scope of their own
// would let them skip that.
package dev.floatdesk.client

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Density
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.cursor.PublishWorkspaceCursorTopology
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.pane.InPlaceWindowDetail
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.pane.PopupSheetScene
import dev.floatdesk.client.pane.WindowMagnifierPanel
import dev.floatdesk.client.pane.WorkspaceCompanionPanes
import dev.floatdesk.client.pane.WorkspaceFixedMagnifiers
import dev.floatdesk.client.pane.WorkspaceMagnifierMenus
import dev.floatdesk.client.pane.WorkspaceReferencePane
import dev.floatdesk.client.pane.WorkspaceShellPanels
import dev.floatdesk.client.pane.saveFixedMagnifier
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.toolbar.WorkspaceWindowToolbar
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.withoutDesktopFocus

/** What every placed pane needs. It exists once the root, the layout and the viewer are known. */
private class PaneScene(
    val session: Session,
    val root: Entity,
    /** The desktop's size with the origin's pose, which pane placements are relative to. */
    val layoutBasis: MonitorPlacement,
    val viewer: Pose,
)

/** Compose the panes in their fixed order. Companions need the panes that were just rendered. */
@Composable
@NonRestartableComposable
internal fun WorkspacePanes(
    state: WorkspaceRuntimeState,
    session: Session,
    density: Density,
    pixelDensity: PixelDensity,
) {
    val connection = state.connection
    val detailId = detailWindow(state)
    val root = remember(state.deskRootVersion) { state.deskSpace.get() }
    InPlaceWindowDetail(
        connection,
        detailId,
        { if (state.workspace.magnifyWindow) state.windowSelection.magnifierReady = true },
        { message ->
            if (state.workspace.magnifyWindow) state.windowSelection.magnifierFailed = true
            Log.w("Floatdesk", message)
        },
    )
    val layoutBasis =
        state.workspace.monitorAt(0)?.let { desktop ->
            state.workspace.layoutOrigin?.let { desktop.copy(pose = it) } ?: desktop
        }
    val viewer = if (state.magnifierViewerReady) state.magnifierViewer.get() else null
    val scene =
        if (root != null && layoutBasis != null && viewer != null)
            PaneScene(session, root, layoutBasis, viewer)
        else null
    if (scene != null) ReferencePane(state, scene)
    val renderedFixed = if (scene != null) fixedMagnifiers(state, scene) else emptyList()
    val systemInfo by connection.workspaceInfo
    val renderedSystem =
        if (scene != null && state.workspace.magnifySystemPanels)
            shellPanels(state, scene, systemInfo)
        else emptyList()
    val panesVisible = state.sceneActive && !state.displayControlsOpen
    if (scene != null) magnifierMenus(state, scene, renderedFixed, panesVisible)
    if (root != null && panesVisible) DragPreview(state, session, root)
    if (root != null && viewer != null && panesVisible) {
        WorkspaceCompanionPanes(
            session,
            root,
            connection,
            state.panes.submittedSurfaces,
            state.panes.submittedPaneRevision,
            renderedFixed,
            renderedSystem,
            systemInfo,
            viewer,
            state.magnifierViewer,
            state.viewHalfAngles,
            state.handTracking,
            state.panes.magnifierHands,
            state.workspace.sphericalWarp,
            popupSheets = state.workspace.sphericalWarp && RenderPolicy.CustomMeshes,
        )
    }
    PublishWorkspaceCursorTopology(
        connection,
        state.panes.submittedSurfaces,
        workspace = { state.workspace },
        sceneActive = { state.sceneActive },
        displaysOpen = { state.displayControlsOpen },
        originPending = { state.pendingOriginSeat != null },
        viewer = state.magnifierViewer::get,
        unitsPerMeter = { state.handTracking.unitsPerMeter },
        includePane = state::includeSubmittedPane,
    )
    WindowToolbar(state, systemInfo, density, pixelDensity)
}

/** The window that the desktop shows as a sharper patch: gazed at, focused, or magnified. */
private fun detailWindow(state: WorkspaceRuntimeState): Long? {
    val info = state.connection.workspaceInfo.value
    val selection = state.windowSelection
    val magnifierPatch =
        (selection.inPlaceWindow ?: selection.lastFixedWindow)?.let {
            info?.magnificationOwner(it) ?: it
        }
    val visible =
        state.sceneActive && !state.displayControlsOpen && !state.connection.thermalPaused.value
    if (!visible) return null
    return selection.gazeDetailWindow
        ?: state.focus.detailWindow?.takeIf { id -> info?.windows?.any { it.id == id } == true }
        ?: magnifierPatch.takeIf { state.workspace.magnifyWindow }
}

/** The small copy of the desktop on which windows are focused and dragged. */
@Composable
@NonRestartableComposable
private fun ReferencePane(state: WorkspaceRuntimeState, scene: PaneScene) {
    val panes = state.panes
    val layoutBasis = scene.layoutBasis
    WorkspaceReferencePane(
        scene.session,
        scene.root,
        layoutBasis,
        scene.viewer,
        state.magnifierViewer,
        state.connection,
        state.workspace,
        panes.referencePane,
        { state.sceneActive && state.pendingOriginSeat == null },
        state.displayControlsOpen,
        state.layoutPlacementRevision,
        state.handTracking,
        panes.submittedSurfaces,
        panes.magnifierHands,
        panes.referenceInk::get,
        saveInitialPlacement = { record ->
            state.workspace = state.workspace.copy(referencePlacement = record)
            state.store.save(state.workspace)
        },
        onPlacement = { next, changed, unit ->
            panes.referencePane = next
            if (changed)
                state.workspace =
                    state.workspace.copy(
                        referencePlacement =
                            saveFixedMagnifier(PaneKeys.Reference, next, layoutBasis, unit)
                    )
        },
        onMoving = { state.updatePaneEditing(PaneKeys.Reference, it, "reference gesture") },
        onPointerHover = { hands, gaze -> panes.pointerHover[PaneKeys.Reference] = hands to gaze },
    )
}

/** The panes that stay in the workspace. Returns those that are visible, with their keys. */
@Composable
private fun fixedMagnifiers(
    state: WorkspaceRuntimeState,
    scene: PaneScene,
): List<Pair<String, MagnifiedWindow>> {
    val panes = state.panes
    val selection = state.windowSelection
    val layoutBasis = scene.layoutBasis
    return WorkspaceFixedMagnifiers(
        scene.session,
        scene.root,
        layoutBasis,
        scene.viewer,
        state.magnifierViewer,
        state.connection,
        { state.workspace },
        panes.magnifierSlots,
        panes.fixedRuntime,
        panes.fixedPins,
        state.toolbarUi,
        { selection.inPlaceWindow ?: selection.lastFixedWindow },
        { state.sceneActive && state.pendingOriginSeat == null },
        state.displayControlsOpen,
        state.layoutPlacementRevision,
        state.handTracking,
        panes.submittedSurfaces,
        panes.magnifierHands,
        onReady = { selection.magnifierReady = true },
        onPlacement = { id, next, manipulated ->
            panes.fixedRuntime[id] = next
            if (manipulated) {
                val saved =
                    saveFixedMagnifier(id, next, layoutBasis, state.handTracking.unitsPerMeter)
                state.workspace =
                    state.workspace.copy(
                        fixedMagnifiers =
                            state.workspace.fixedMagnifiers.map { if (it.id == id) saved else it }
                    )
            }
        },
        onMoving = { id, moving -> state.updatePaneEditing(id, moving, "magnifier gesture") },
        onPointerHover = { id, hands, gaze ->
            if (gaze) state.input.pointerControl.noteSystemGaze()
            if (hands || gaze) panes.pointerHover[id] = hands to gaze
            else panes.pointerHover.remove(id)
        },
    )
}

/** The menus of the magnified windows. Always composed, because it keeps their surfaces. */
@Composable
@NonRestartableComposable
private fun magnifierMenus(
    state: WorkspaceRuntimeState,
    scene: PaneScene,
    rendered: List<Pair<String, MagnifiedWindow>>,
    visible: Boolean,
) {
    WorkspaceMagnifierMenus(
        popupSheetScene(state, scene),
        state.panes.magnifierSlots.all,
        rendered,
        state.panes.submittedPaneRevision,
        visible,
        scene.viewer,
        state.viewHalfAngles.get(),
    )
}

private fun popupSheetScene(state: WorkspaceRuntimeState, scene: PaneScene) =
    PopupSheetScene(
        scene.session,
        scene.root,
        state.connection,
        state.magnifierViewer,
        state.handTracking,
        state.panes.submittedSurfaces,
        state.panes.magnifierHands,
        curved = state.workspace.sphericalWarp && RenderPolicy.CustomMeshes,
    )

/** Taskbars and the other panels of the host's shell, each from its own capture. */
@Composable
private fun shellPanels(
    state: WorkspaceRuntimeState,
    scene: PaneScene,
    systemInfo: WorkspaceInfo?,
): List<MagnifiedWindow> {
    val panes = state.panes
    return WorkspaceShellPanels(
        scene.session,
        scene.root,
        scene.layoutBasis,
        scene.viewer,
        state.magnifierViewer,
        state.viewHalfAngles,
        state.connection,
        systemInfo,
        { state.workspace },
        { state.sceneActive && state.pendingOriginSeat == null },
        state.displayControlsOpen,
        state.layoutPlacementRevision,
        state.handTracking,
        panes.submittedSurfaces,
        panes.magnifierHands,
        panes.systemRuntime,
        panes.systemPlacements,
        popupSheetScene(state, scene),
        editing = { id -> PaneKeys.system(id) in panes.editing },
        onMoving = { id, moving ->
            state.updatePaneEditing(PaneKeys.system(id), moving, "panel gesture")
        },
        savePlacement = { saved, persist ->
            state.workspace =
                state.workspace.copy(
                    systemPanels = state.workspace.systemPanels.filter { it.id != saved.id } + saved
                )
            if (persist) state.store.save(state.workspace)
        },
    )
}

/** The live copy of a dragged window, held in front of the desktop reference. */
@Composable
@NonRestartableComposable
private fun DragPreview(state: WorkspaceRuntimeState, session: Session, root: Entity) {
    WindowMagnifierPanel(
        session,
        root,
        state.panes.dragProxy,
        state.connection,
        false,
        state.magnifierViewer,
        { state.handTracking.unitsPerMeter },
        state.handTracking,
        state.panes.submittedSurfaces,
        {},
        { message -> Log.w("Floatdesk", message) },
        { _, _, _ -> },
        { _, _ -> },
        {},
        allowManipulation = false,
        showFrame = false,
        topologyKey = PaneKeys.DragPreview,
        receiveInput = false,
        projectFrame = false,
        projectionMode = state.workspace.sphericalWarp,
        foregroundOwnerKey = PaneKeys.Reference,
    )
}

/** The menu above the window or magnifier that is pointed at. */
@Composable
@NonRestartableComposable
private fun WindowToolbar(
    state: WorkspaceRuntimeState,
    systemInfo: WorkspaceInfo?,
    density: Density,
    pixelDensity: PixelDensity,
) {
    WorkspaceWindowToolbar(
        state.toolbarUi,
        state.workspace,
        systemInfo,
        density,
        pixelDensity,
        units = { state.handTracking.unitsPerMeter },
        viewerPose = state.magnifierViewer::get,
        desktopRadius = { state.handTracking.desktopSphereRadius },
        submissions = state.panes.submittedSurfaces,
        occluders = state::toolbarOccluders,
        connection = state.connection,
        fixedPins = state.panes.fixedPins,
        requestFocus = state::requestFocus,
        onAdd = state::addFixedMagnifier,
        onReferenceReset = {
            state.workspace = state.workspace.withoutDesktopFocus()
            state.focus.clear()
            state.store.save(state.workspace)
        },
        onReferenceGrid = { columns, rows ->
            state.workspace = state.workspace.copy(dragGridColumns = columns, dragGridRows = rows)
            state.store.save(state.workspace)
        },
        onRemove = state::removeMagnifier,
    )
}

/**
 * Remove a fixed magnifier. The last one stays, and magnification is switched off instead. `key` is
 * null when the toolbar no longer belongs to a magnifier.
 */
private fun WorkspaceRuntimeState.removeMagnifier(key: String?) {
    if (key != null && workspace.fixedMagnifiers.size <= 1) {
        workspace = workspace.copy(magnifyWindow = false)
        store.save(workspace)
        windowSelection.dismiss(SystemClock.uptimeMillis())
    } else if (key != null) {
        store.recordLayout(workspace, "before removing magnifier")
        workspace =
            workspace.copy(fixedMagnifiers = workspace.fixedMagnifiers.filter { it.id != key })
        panes.fixedPins.remove(key)
        panes.fixedRuntime.remove(key)
        recordPlacement("remove magnifier")
    }
    panes.pointerHover.remove(key)
}
