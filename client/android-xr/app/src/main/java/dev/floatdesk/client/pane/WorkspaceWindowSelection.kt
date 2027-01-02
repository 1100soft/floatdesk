package dev.floatdesk.client.pane

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.floatdesk.client.input.GazeWindowFocus
import dev.floatdesk.client.input.PointerControl
import dev.floatdesk.client.input.PointerMode
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.input.magnificationContactWindow
import dev.floatdesk.client.input.paneAwareFocusWindow
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.workspace.WorkspaceFile

/**
 * Own the windows selected for gaze focus, magnification and detail patches. The magnified window
 * is the one that was chosen last: by the focus of the host, by gaze or by aim.
 */
internal class WorkspaceWindowSelection(private val connection: DeskConnection) {
    private val gazeWindowFocus = GazeWindowFocus()
    private val gazeDetail = GazeWindowFocus(dwellMs = 300)
    private val magnification = WindowMagnification()
    private val focusedWindow = FocusedWindow()
    private var detailSeenAt = 0L
    var gazeDetailWindow by mutableStateOf<Long?>(null)
        private set

    var inPlaceWindow by mutableStateOf<Long?>(null)
    var lastFixedWindow by mutableStateOf<Long?>(null)
    var magnifierReady by mutableStateOf(false)
    var magnifierFailed by mutableStateOf(false)

    fun beginSession() {
        detailSeenAt = 0L
    }

    fun dismiss(now: Long) {
        magnification.dismiss(now)
    }

    /** Magnify [window], which has just got the focus. It is not raised: focus may not do that. */
    private fun followFocus(now: Long, window: Long, magnifierHands: MagnifierContacts) {
        if (window == (inPlaceWindow ?: lastFixedWindow)) return
        magnification.select(now, window)
        inPlaceWindow = window
        lastFixedWindow = window
        magnifierReady = false
        magnifierHands.clear()
    }

    /** [pinnedWindows] are the windows that magnifiers are pinned to. */
    fun update(
        now: Long,
        workspace: WorkspaceFile,
        focusInfo: WorkspaceInfo?,
        pinnedWindows: Collection<Long>,
        capturedChildren: Map<Long, List<DesktopWindow>>,
        paneGaze: Triple<MagnifiedWindow, Pair<Float, Float>, String>?,
        paneOwner: Long?,
        popupGaze: Boolean,
        handChild: Long?,
        shellGaze: Boolean,
        rawGazeTarget: PointerTarget?,
        rawDesktopGazeTarget: PointerTarget?,
        pointerControl: PointerControl,
        magnifierHands: MagnifierContacts,
        desktopHands: Map<String, PointerTarget>,
        panelHands: Map<String, PointerTarget>,
        pointerMode: PointerMode,
        hasEyeRays: Boolean,
        toolbarGaze: Boolean,
        toolbarEngaged: Boolean,
        windowGrabbing: Boolean,
        mouseEngaged: Boolean,
        typingLocked: Boolean,
        hudReading: Boolean,
        magnifierMoving: Boolean,
        reliable: Boolean,
        resumed: Boolean,
        displaysOpen: Boolean,
        palmOpen: Boolean,
        monitorGrab: Boolean,
        nativeManipulation: Boolean,
    ) {
        val gazeBlockedByPane = paneGaze != null
        val autoFocusBlocked =
            workspace.layoutModeActive ||
                connection.thermalPaused.value ||
                windowGrabbing ||
                shellGaze ||
                hudReading ||
                typingLocked ||
                magnifierMoving ||
                toolbarEngaged ||
                !reliable ||
                !resumed ||
                displaysOpen ||
                palmOpen ||
                pointerMode.reservesDesktop ||
                monitorGrab ||
                nativeManipulation ||
                mouseEngaged ||
                connection.focusBusy.value ||
                focusInfo?.gazeFocus != true
        val autoFocusWindow =
            if (!autoFocusBlocked && workspace.gazeToFocus)
                paneAwareFocusWindow(
                    handChild,
                    paneGaze?.first?.id,
                    { id -> focusInfo?.windows?.any { it.id == id } == true },
                ) {
                    rawGazeTarget
                        ?.takeIf { it.monitor == 0 }
                        ?.let { hit ->
                            connection.desktopPoint(hit.monitor, hit.u, hit.v)?.let { (u, v) ->
                                focusInfo?.hover(u, v, capturedChildren)?.window?.windowId
                            }
                        }
                }
            else null
        gazeWindowFocus.update(now, workspace.gazeToFocus, autoFocusBlocked, autoFocusWindow)?.let {
            connection.requestGazeFocus(it)
        }
        if (autoFocusBlocked || !workspace.gazeToFocus) connection.cancelGazeFocus()
        fun windowAtMagnificationContact(hit: PointerTarget): Long? {
            val point = connection.desktopPoint(hit.monitor, hit.u, hit.v)
            return point?.let { (u, v) ->
                focusInfo?.hover(u, v, capturedChildren)?.window?.windowId
            }
        }
        val gazeMagnifyTarget =
            if (!gazeBlockedByPane && !toolbarGaze)
                rawDesktopGazeTarget?.let(::windowAtMagnificationContact)
            else null
        val aimingContacts =
            if (workspace.aimToMagnify && !toolbarEngaged)
                pointerControl.focusHands(desktopHands) +
                    panelHands.filterValues { it.spaceKey == PaneKeys.Reference }
            else emptyMap()
        val magnifyTarget =
            magnificationContactWindow(
                aimingContacts,
                gazeMagnifyTarget,
                workspace.gazeToFocus,
                { side, hit ->
                    if (hit.spaceKey == PaneKeys.Reference) magnifierHands.contactTime(side) ?: 0L
                    else pointerControl.contactTime(side) ?: 0L
                },
                ::windowAtMagnificationContact,
                { focusInfo?.magnificationOwner(it) },
            )
        val detailTarget =
            (paneOwner?.takeIf { id -> focusInfo?.windows?.any { it.id == id } == true }
                    ?: gazeMagnifyTarget)
                .takeIf {
                    reliable &&
                        resumed &&
                        !displaysOpen &&
                        !palmOpen &&
                        !hudReading &&
                        !monitorGrab &&
                        !nativeManipulation &&
                        !windowGrabbing &&
                        !magnifierMoving
                }
        val canPatchByGaze =
            !workspace.layoutModeActive &&
                !connection.thermalPaused.value &&
                focusInfo?.windowMagnify == true &&
                resumed &&
                !displaysOpen &&
                !connection.reloading.value
        if (detailTarget == gazeDetailWindow && detailTarget != null) detailSeenAt = now
        gazeDetail.update(now, canPatchByGaze, false, detailTarget)?.let {
            gazeDetailWindow = it
            detailSeenAt = now
        }
        if (!canPatchByGaze || now - detailSeenAt > 500) gazeDetailWindow = null
        // A held object would be dropped if its magnifier started to show another window.
        val holdsObject =
            workspace.layoutModeActive ||
                windowGrabbing ||
                mouseEngaged ||
                magnifierMoving ||
                toolbarEngaged ||
                monitorGrab ||
                nativeManipulation
        if (workspace.magnifyFocused)
            focusedWindow.update(focusInfo, pinnedWindows, holdsObject)?.let {
                followFocus(now, it, magnifierHands)
            }
        else focusedWindow.forget()
        val currentMagnifier = inPlaceWindow
        val magnifierChanged =
            currentMagnifier?.let { id -> focusInfo?.windows?.none { it.id == id } ?: true } == true
        val magnifyBlocked =
            (typingLocked && currentMagnifier == null) ||
                magnifierChanged ||
                (currentMagnifier == null && (pointerMode.reservesDesktop || mouseEngaged)) ||
                !resumed ||
                !reliable ||
                displaysOpen ||
                palmOpen ||
                monitorGrab ||
                nativeManipulation ||
                magnifierFailed ||
                focusInfo?.windowMagnify != true
        val aimingAtMagnification =
            workspace.aimToMagnify &&
                currentMagnifier != null &&
                magnifierHands.keys.any { side ->
                    val id = magnifierHands.window(side)
                    id == currentMagnifier ||
                        id?.let {
                            focusInfo?.magnificationOwner(connection.windowCaptures.owner(it))
                        } == currentMagnifier
                }
        val activeMagnifier =
            if (workspace.layoutModeActive) currentMagnifier
            else
                magnification.update(
                    now,
                    workspace.magnifyWindow && (workspace.gazeToFocus || workspace.aimToMagnify),
                    magnifyBlocked,
                    magnifyTarget,
                    aimingAtMagnification || magnifyTarget == currentMagnifier,
                    magnifierReady,
                    windowGrabbing ||
                        popupGaze ||
                        handChild != null ||
                        shellGaze ||
                        hudReading ||
                        mouseEngaged ||
                        typingLocked ||
                        magnifierMoving ||
                        toolbarEngaged,
                    workspace.aimToMagnify || workspace.gazeToFocus && hasEyeRays,
                    retain = true,
                )
        if (activeMagnifier != currentMagnifier) {
            inPlaceWindow = activeMagnifier
            activeMagnifier?.let { connection.windowAction(it, "raise") }
            if (
                activeMagnifier != null &&
                    workspace.gazeToFocus &&
                    !autoFocusBlocked &&
                    !gazeBlockedByPane &&
                    handChild == null
            )
                connection.requestGazeFocus(activeMagnifier)
            magnifierReady = false
            magnifierHands.clear()
        }
        if (activeMagnifier != null) lastFixedWindow = activeMagnifier
        if (
            lastFixedWindow != null &&
                focusInfo != null &&
                focusInfo.windows.none { it.id == lastFixedWindow }
        ) {
            lastFixedWindow = null
            focusedWindow.forget()
        }
        magnifierFailed = false
    }
}
