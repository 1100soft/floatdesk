package dev.floatdesk.client.palm

import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.workspace.WorkspaceFile

/** Whether [action] can be used now. */
internal fun palmActionEnabled(
    action: PalmAction,
    workspace: WorkspaceFile,
    info: WorkspaceInfo?,
): Boolean {
    if (action == PalmAction.EDIT) return true
    if (workspace.layoutModeActive) return action in PalmMenuLayout.layoutActions
    if (action !in PalmMenuLayout.sharedActions && action in PalmMenuLayout.layoutActions)
        return false
    return when (action) {
        PalmAction.WARP -> RenderPolicy.SphericalDesktop
        PalmAction.GAZE_FOCUS -> info?.windowMagnify == true || workspace.gazeToFocus
        PalmAction.AIM_MAGNIFY -> info?.windowMagnify == true || workspace.aimToMagnify
        PalmAction.MAGNIFY_FOCUSED -> info?.windowMagnify == true || workspace.magnifyFocused
        PalmAction.MAGNIFIER -> info?.windowMagnify == true || workspace.magnifyWindow
        PalmAction.MOUSE_SPACES -> RenderPolicy.CursorTopology
        else -> true
    }
}

/**
 * Toggles are a single state slot, multi-mode buttons have one slot per mode; immediate actions
 * have none.
 */
internal data class PalmState(val slots: Int, val current: Int) {
    val toggleOn
        get() = slots == 1 && current == 0
}

/** The state that the button shows, or null for a button that only acts. */
internal fun palmState(action: PalmAction, workspace: WorkspaceFile, latched: Boolean): PalmState? {
    fun toggle(on: Boolean) = PalmState(1, if (on) 0 else -1)
    return when (action) {
        PalmAction.FOLLOW -> toggle(latched)
        PalmAction.HAND_MOUSE -> toggle(workspace.handMouse)
        PalmAction.TAP_TO_FOCUS -> toggle(workspace.tapToFocus)
        PalmAction.DRAG_TO_MOVE -> toggle(workspace.dragToMove)
        PalmAction.HANDS_OFF -> toggle(workspace.handsOff)
        PalmAction.REFERENCE -> toggle(workspace.desktopReference)
        PalmAction.PANELS -> toggle(workspace.magnifySystemPanels)
        PalmAction.DIAGNOSTICS -> toggle(workspace.viewDetailDebug)
        PalmAction.GAZE_FOCUS -> toggle(workspace.gazeToFocus)
        PalmAction.AIM_MAGNIFY -> toggle(workspace.aimToMagnify)
        PalmAction.MAGNIFY_FOCUSED -> toggle(workspace.magnifyFocused)
        PalmAction.MOUSE_SPACES -> toggle(workspace.cursorRemap)
        PalmAction.WARP -> PalmState(2, if (workspace.sphericalWarp) 1 else 0)
        PalmAction.MAGNIFIER -> toggle(workspace.magnifyWindow)
        else -> null
    }
}

/** The workspace with the magnifier switched on or off. */
internal fun nextMagnifier(workspace: WorkspaceFile) =
    workspace.copy(magnifyWindow = !workspace.magnifyWindow)

/** The label of a button. For a switch it tells the current state. */
internal fun palmTooltip(action: PalmAction, workspace: WorkspaceFile, latched: Boolean): String =
    when (action) {
        PalmAction.SETTINGS -> "Settings"
        PalmAction.RESET -> "Reset desktop"
        PalmAction.FOLLOW -> if (latched) "Following · tap to stop" else "Follow"
        PalmAction.WARP ->
            when {
                !RenderPolicy.SphericalDesktop -> "Spherical view unavailable"
                workspace.sphericalWarp -> "Spherical · tap for flat"
                else -> "Flat · tap for spherical"
            }
        PalmAction.DIAGNOSTICS ->
            if (workspace.viewDetailDebug) "Hide diagnostics" else "Show diagnostics"
        PalmAction.HAND_MOUSE -> "Hand mouse"
        PalmAction.TAP_TO_FOCUS -> "Tap to focus"
        PalmAction.DRAG_TO_MOVE -> "Drag to move"
        PalmAction.HANDS_OFF -> "Hands off"
        PalmAction.REFERENCE -> "Desktop reference"
        PalmAction.PANELS ->
            if (workspace.magnifySystemPanels) "Magnified panels on" else "Magnified panels off"
        PalmAction.RESET_SUPPORT -> "Reset support objects"
        PalmAction.SEARCH -> "Reconnect"
        PalmAction.GAZE_FOCUS ->
            if (workspace.gazeToFocus) "Gaze to magnify on" else "Gaze to magnify off"
        PalmAction.AIM_MAGNIFY ->
            if (workspace.aimToMagnify) "Aim to magnify on" else "Aim to magnify off"
        PalmAction.MAGNIFY_FOCUSED ->
            if (workspace.magnifyFocused) "Magnify focused window on"
            else "Magnify focused window off"
        PalmAction.MAGNIFIER -> if (workspace.magnifyWindow) "Magnifier on" else "Magnifier off"
        PalmAction.MOUSE_SPACES ->
            if (workspace.cursorRemap) "Mouse spaces connected" else "Mouse spaces separate"
        PalmAction.LAYOUT -> "Layout"
        PalmAction.ALIGN_AXES -> "Align with axes"
        PalmAction.SNAP_OBJECTS -> "Snap to objects"
        PalmAction.FACE_USER -> "Face the user"
        PalmAction.AUTO_ADJUST -> "Auto adjust"
        PalmAction.RESET_ORIGIN -> "Reset origin"
        PalmAction.LOAD_1,
        PalmAction.LOAD_2,
        PalmAction.LOAD_3 -> "Load layout ${action.ordinal-PalmAction.LOAD_1.ordinal+1}"
        PalmAction.SAVE_1,
        PalmAction.SAVE_2,
        PalmAction.SAVE_3 -> "Save layout ${action.ordinal-PalmAction.SAVE_1.ordinal+1}"
        PalmAction.UNDO -> "Undo layout change"
        PalmAction.REDO -> "Redo layout change"
        PalmAction.EDIT -> "Edit palm menu"
        PalmAction.DONE -> "Done"
    }
