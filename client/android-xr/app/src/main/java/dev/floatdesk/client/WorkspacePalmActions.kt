// What each palm menu button does.
package dev.floatdesk.client

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.SoundEffectConstants
import android.view.View
import androidx.compose.runtime.mutableStateMapOf
import androidx.xr.runtime.Session
import androidx.xr.scenecore.scene
import dev.floatdesk.client.layout.executeLayoutCommand
import dev.floatdesk.client.palm.PalmAction
import dev.floatdesk.client.palm.PalmCustomLayout
import dev.floatdesk.client.palm.PalmEditSession
import dev.floatdesk.client.palm.PalmPage
import dev.floatdesk.client.palm.encode
import dev.floatdesk.client.palm.nextMagnifier
import dev.floatdesk.client.palm.palmActionEnabled
import dev.floatdesk.client.palm.read
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.levelOriginAt
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.restoreDesktopFraming
import dev.floatdesk.client.workspace.withoutDesktopFocus

/** Two presses closer than this are one press seen by both touch and gaze. */
private const val PalmPressIntervalMillis = 450L

/** The wearer's arrangement of each palm page, kept in shared preferences. */
internal class PalmLayoutPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("palm-menu", Context.MODE_PRIVATE)

    val layouts =
        mutableStateMapOf<PalmPage, PalmCustomLayout>().apply {
            PalmPage.entries.forEach { page ->
                PalmCustomLayout.read(preferences.getString(page.name, null))?.let {
                    put(page, it)
                }
            }
        }

    fun save(page: PalmPage, layout: PalmCustomLayout) {
        layouts[page] = layout
        preferences.edit().putString(page.name, layout.encode()).apply()
    }
}

/** Runs palm menu actions on the main thread, for direct touch and for gaze with a pinch. */
internal class WorkspacePalmActions(
    private val state: WorkspaceRuntimeState,
    private val session: Session?,
    private val context: Context,
    private val clickView: View,
) {
    private val store = state.store
    private val connection = state.connection
    private val palm = state.palm

    /** Run `action` unless the menu is closed, being edited or was pressed a moment ago. */
    fun perform(action: PalmAction) {
        val now = SystemClock.uptimeMillis()
        val eligible =
            !palm.palmEditing() &&
                palm.inputEpoch.allowed &&
                palm.interaction.panel != null &&
                now - palm.interaction.lastAction > PalmPressIntervalMillis &&
                palmActionEnabled(action, state.workspace, connection.workspaceInfo.value)
        val traceAction =
            action == PalmAction.UNDO ||
                action == PalmAction.REDO ||
                action == PalmAction.RESET_SUPPORT ||
                action in PalmAction.LOAD_1..PalmAction.LOAD_3
        if (traceAction)
            Log.i(
                "FloatdeskLayout",
                "op=palm action=$action eligible=$eligible manipulating=${state.input.manipulating} pane_editing=${state.panes.magnifierMoving}",
            )
        if (!eligible) return
        palm.interaction.lastAction = now
        palm.pressed = action
        palm.feedbackAt = now
        clickView.playSoundEffect(SoundEffectConstants.CLICK)
        run(action)
    }

    private fun run(action: PalmAction) {
        when (action) {
            PalmAction.EDIT -> startEditing()
            PalmAction.FOLLOW -> toggleFollow()
            PalmAction.RESET -> state.resetDesk()
            PalmAction.TAP_TO_FOCUS -> saveEdit { it.copy(tapToFocus = !it.tapToFocus) }
            PalmAction.DRAG_TO_MOVE -> saveEdit { it.copy(dragToMove = !it.dragToMove) }
            PalmAction.HANDS_OFF -> toggleHandsOff()
            PalmAction.SEARCH -> {
                connection.disconnect()
                connection.start(context)
            }
            PalmAction.SETTINGS -> {
                session?.scene?.requestFullSpace()
                state.toggleDisplays()
            }
            PalmAction.HAND_MOUSE -> saveEdit { it.copy(handMouse = !it.handMouse) }
            PalmAction.LAYOUT -> {
                enterLayout()
                switchLayoutMode(done = false)
            }
            PalmAction.DONE -> switchLayoutMode(done = true)
            PalmAction.RESET_ORIGIN -> resetOrigin()
            PalmAction.ALIGN_AXES,
            PalmAction.SNAP_OBJECTS,
            PalmAction.FACE_USER,
            PalmAction.AUTO_ADJUST,
            PalmAction.RESET_SUPPORT,
            PalmAction.UNDO,
            PalmAction.REDO,
            PalmAction.SAVE_1,
            PalmAction.SAVE_2,
            PalmAction.SAVE_3,
            PalmAction.LOAD_1,
            PalmAction.LOAD_2,
            PalmAction.LOAD_3 -> runLayoutCommand(action)
            PalmAction.PANELS -> saveEdit { it.copy(magnifySystemPanels = !it.magnifySystemPanels) }
            PalmAction.REFERENCE -> saveEdit { it.copy(desktopReference = !it.desktopReference) }
            PalmAction.WARP -> toggleWarp()
            PalmAction.DIAGNOSTICS -> saveEdit { it.copy(viewDetailDebug = !it.viewDetailDebug) }
            PalmAction.AIM_MAGNIFY -> saveEdit { it.copy(aimToMagnify = !it.aimToMagnify) }
            PalmAction.MAGNIFY_FOCUSED -> saveEdit { it.copy(magnifyFocused = !it.magnifyFocused) }
            PalmAction.GAZE_FOCUS -> saveEdit { it.copy(gazeToFocus = !it.gazeToFocus) }
            PalmAction.MAGNIFIER -> saveEdit { nextMagnifier(it) }
            PalmAction.MOUSE_SPACES -> saveEdit { it.copy(cursorRemap = !it.cursorRemap) }
        }
    }

    private inline fun saveEdit(change: (WorkspaceFile) -> WorkspaceFile) {
        state.workspace = change(state.workspace)
        store.save(state.workspace)
    }

    private fun startEditing() {
        palm.interaction.panel?.let { panel ->
            palm.palmEdit =
                PalmEditSession(panel, panel.customLayout ?: PalmCustomLayout.defaults(panel.page))
        }
        palm.interaction.clearPoke()
    }

    private fun toggleFollow() {
        state.follow.latched = !state.follow.latched
        state.follow.suppressFist = true
        state.follow.generation += 1
    }

    private fun toggleHandsOff() {
        state.workspace = state.workspace.copy(handsOff = !state.workspace.handsOff)
        if (state.workspace.handsOff) {
            state.follow.holdingFist = false
            state.follow.suppressFist = true
        }
        store.save(state.workspace)
    }

    /** Leave temporary focus framing, which Layout must not turn into an authored placement. */
    private fun enterLayout() {
        val workspace = state.workspace
        val view = state.magnifierViewer.get() ?: state.displayHead.get()
        // Files from before focus framing was kept separately only show it by an off-center view.
        val legacyFocus =
            workspace.unfocusedDesktop == null &&
                workspace.monitorAt(0)?.let { it.viewCenterU != .5f || it.viewCenterV != .5f } ==
                    true
        state.workspace =
            if (legacyFocus && view != null)
                workspace.restoreDesktopFraming(
                    state.monitorSizes(),
                    view,
                    state.viewHalfAngles.get(),
                    state.handTracking.unitsPerMeter,
                )
            else workspace.withoutDesktopFocus()
        state.focus.clear()
        store.recordLayout(state.workspace, "enter layout")
    }

    private fun switchLayoutMode(done: Boolean) {
        state.cancelGrabs()
        state.input.originInteraction.clear()
        state.input.pointerControl.clear()
        state.input.manipulating = false
        state.focus.pendingMonitor = null
        state.toolbarUi.close()
        state.follow.latched = false
        connection.cancelGazeFocus()
        state.workspace = state.workspace.copy(layoutMode = !done)
        palm.interaction.panel =
            if (done) null else palm.interaction.panel?.copy(page = PalmPage.LAYOUT)
        store.save(state.workspace)
    }

    /** Move the origin to the desktop's center and level its axes for the saved seat. */
    private fun resetOrigin() {
        val desktop = state.workspace.monitorAt(0)?.pose
        val units = state.handTracking.unitsPerMeter
        val origin = desktop?.let { state.workspace.levelOriginAt(it.position, units) }
        if (origin != null && state.workspace.layoutOrigin != null) {
            state.rebaseOrigin(origin, units)
            store.recordLayout(state.workspace, "reset origin")
        }
    }

    private fun runLayoutCommand(action: PalmAction) {
        executeLayoutCommand(
            action,
            state.workspace,
            state.input.manipulating || state.panes.magnifierMoving,
            store,
            connection,
            state.panes.submittedSurfaces,
            state.handTracking.unitsPerMeter,
            state.magnifierViewer.get() ?: state.displayHead.get(),
            state.layoutPlacementRevision,
            includePane = state::includeSubmittedPane,
            onAdjusted = { next, reason, reset ->
                state.workspace = next
                if (reset) state.layoutPlacementRevision++
                state.panes.systemPlacements.clear()
                store.recordLayout(state.workspace, reason)
            },
            onRestored = state::applyRestoredLayout,
            onPreviews = { state.savedLayoutPreviews = it },
        )
    }

    private fun toggleWarp() {
        state.cancelGrabs()
        state.input.manipulating = false
        state.follow.generation += 1
        saveEdit {
            it.copy(sphericalWarp = RenderPolicy.SphericalDesktop && !it.sphericalWarp)
        }
    }
}
