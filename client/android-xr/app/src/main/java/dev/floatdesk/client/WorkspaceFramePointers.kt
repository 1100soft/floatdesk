// The aiming steps of one frame: what each hand and the gaze point at, and who may use it.
package dev.floatdesk.client

import android.util.Log
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import dev.floatdesk.client.desktop.pointerWorldPoint
import dev.floatdesk.client.input.FocusHover
import dev.floatdesk.client.input.GazeView
import dev.floatdesk.client.input.HandAimPose
import dev.floatdesk.client.input.HandMouseAim
import dev.floatdesk.client.input.MouseAimResult
import dev.floatdesk.client.input.PointerChoice
import dev.floatdesk.client.input.PointerMode
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.input.WorkspaceGazeFrame
import dev.floatdesk.client.input.focusAimContacts
import dev.floatdesk.client.input.resolveWorkspaceMouseAim
import dev.floatdesk.client.input.workspaceGazeFrame
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.pane.magnifierHandTargets
import dev.floatdesk.client.pane.magnifierPointerTarget
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.deskPose
import dev.floatdesk.client.surface.toArray
import dev.floatdesk.client.toolbar.gazeOver
import dev.floatdesk.client.toolbar.paneHoverNearGaze
import dev.floatdesk.client.toolbar.updateHover
import dev.floatdesk.client.toolbar.updatePresence
import dev.floatdesk.client.tracking.WorkspaceHandFrame
import dev.floatdesk.client.tracking.frameConversion
import dev.floatdesk.client.tracking.recoverGestureFrame

/** Everything that one frame aims at, resolved against the surfaces presented at that moment. */
internal class PointerFrame(
    /** Native hover on the desktop by hand, whether or not a pane also has that hand. */
    val hoverHands: Map<String, PointerTarget>,
    val desktopHands: Map<String, PointerTarget>,
    val panelHands: Map<String, PointerTarget>,
    val desktops: Map<Int, SubmittedDesktop>,
    val panes: List<Pair<String, MagnifiedWindow>>,
    /** The presented desktop reference, also when the current mode excludes it from [panes]. */
    val reference: MagnifiedWindow?,
    val gaze: WorkspaceGazeFrame,
    val nativeFocusGazeEnabled: Boolean,
    /** A two-hand or origin manipulation run by the app. */
    val monitorGrab: Boolean,
    /** A manipulation run by a native handle. */
    val nativeManipulation: Boolean,
    val choice: PointerChoice,
    val aimWasHeld: Boolean,
    val aim: MouseAimResult,
) {
    /** The point in desk space where `hit` touches the presented desktop. */
    fun desktopContact(hit: PointerTarget): FloatArray? =
        desktops[hit.monitor]?.pointerWorldPoint(hit)
}

/** Contacts on the desktop reference, which select windows to focus or to drag. */
internal class FocusFrame(
    val enabled: Boolean,
    val referenceHands: Map<String, PointerTarget>,
    /** Contacts measured now, by hand or by gaze. */
    val liveContacts: Map<String, PointerTarget>,
    /** The live contacts, replaced by the held contact during a window drag. */
    val contacts: Map<String, PointerTarget>,
    val dragPoses: Map<String, HandAimPose>,
    val heldDragContact: Pair<String, PointerTarget>?,
    val mapping: ScreenPresentation?,
    /** The held drag contact in desktop UV. It may lie outside 0 to 1. */
    val dragPoint: Pair<Float, Float>?,
    val hover: Map<String, FocusHover>,
)

/** Name of the contact of Hand Mouse in the gaze check. The hands have the names of their sides. */
internal const val MouseContact = "MOUSE"

/** Start of the names of the open palms in the gaze check. The side of the hand follows. */
private const val PalmContact = "PALM_"

/** Goes before the side in the name of the contact that stands for a fist. */
private const val FistContact = "FIST_"

/** Resolves pointers for the frame loop. A failed conversion returns null, as in tracking. */
internal class WorkspaceFramePointers(
    private val session: Session,
    private val state: WorkspaceRuntimeState,
    private val handMouseAim: HandMouseAim,
    private val onSkipped: () -> Unit,
) {
    private val connection = state.connection
    private val handTracking = state.handTracking
    private val input = state.input
    private val pointerControl = state.input.pointerControl
    private val magnifierHands = state.panes.magnifierHands
    private val submittedSurfaces = state.panes.submittedSurfaces
    private var lastPointerMode: PointerMode? = null

    /** The contacts asked about in every frame whose refusal is in the log already. */
    private val refused = mutableSetOf<String>()

    fun resolve(frame: TrackedFrame, hoverHands: Map<String, PointerTarget>): PointerFrame {
        val workspace = state.workspace
        val reference = submittedSurfaces.pane(PaneKeys.Reference)?.geometry
        val desktopHands = hoverHands.filterKeys { it !in magnifierHands }
        val panelHands = magnifierHandTargets(magnifierHands, reference != null, ::magnifiedTarget)
        val contextHands =
            if (workspace.handMouseActive)
                desktopHands + panelHands.filterValues { it.spaceKey != PaneKeys.Reference }
            else emptyMap()
        val nativeFocusGazeEnabled =
            (workspace.focusMode || workspace.windowGrabMode) && pointerControl.systemGazeEnabled
        val desktops = submittedSurfaces.visibleDesktops()
        val panes = state.visiblePanes()
        val gaze =
            workspaceGazeFrame(
                frame.contentEyeRays,
                desktops,
                panes,
                frame.unitsPerMeter,
                frame.reliable,
                nativeFocusGazeEnabled ||
                    connection.workspaceInfo.value?.windowMagnify == true ||
                    workspace.gazeToFocus,
                nativeFocusGazeEnabled,
                frame.hudReading,
                contextHands.isEmpty(),
                pointerControl.systemGaze(),
                input.gazeStabilizer,
                handTracking.nowMs,
                connection::desktopPoint,
                ::magnifiedTarget,
                toolbarGaze = { state.toolbarUi.gazeOver(frame.contentEyeRays) },
            )
        val monitorGrab = input.originInteraction.active || input.grabs.values.any { it.engaged }
        val nativeManipulation = pointerControl.nativeManipulating
        val choice =
            pointerControl.choose(
                nativeFocusGazeEnabled,
                gaze.pointerTarget,
                contextHands,
                monitorGrab || nativeManipulation,
                handTracking.nowMs,
                previewHands = desktopHands.takeIf { workspace.layoutModeActive }.orEmpty(),
            )
        if (choice.mode != lastPointerMode) {
            Log.i(
                "Floatdesk",
                "mouse source=${choice.mode} hands=${hoverHands.mapValues {it.value.monitor}} eyes=${gaze.desktopHitCount} native=$nativeManipulation palm=${state.palm.interaction.panel!=null}",
            )
            lastPointerMode = choice.mode
        }
        input.dimPointer = workspace.handMouseActive && choice.mode == PointerMode.HAND
        measureHands(frame, desktopHands, desktops)
        val aimWasHeld = input.mouseGestures.engaged
        val aim =
            resolveWorkspaceMouseAim(
                handMouseAim,
                workspace.handMouseActive,
                aimWasHeld,
                choice.mode,
                input.mouseGestures.heldTarget,
                contextHands,
                handTracking.nowMs,
                submittedSurfaces,
                panes,
                magnifierHands,
                pointerControl,
                ::magnifiedTarget,
                ray = { side -> handTracking.rays.fresh(side, handTracking.nowMs) },
                mayMove = ::gazeAllowsAim,
            )
        return PointerFrame(
            hoverHands,
            desktopHands,
            panelHands,
            desktops,
            panes,
            reference,
            gaze,
            nativeFocusGazeEnabled,
            monitorGrab,
            nativeManipulation,
            choice,
            aimWasHeld,
            aim,
        )
    }

    /**
     * Compare what the hands aim at with where the wearer looks. It comes before Hand Mouse aims,
     * so that a hand that appears far from the gaze does not move the cursor for even one frame.
     */
    private fun measureHands(
        frame: TrackedFrame,
        desktopHands: Map<String, PointerTarget>,
        desktops: Map<Int, SubmittedDesktop>,
    ) {
        val contacts = buildMap {
            for (side in magnifierHands.keys) magnifierHands.beamContact(side)?.let {
                put(side, it)
            }
            for ((side, hit) in desktopHands) desktops[hit.monitor]?.pointerWorldPoint(hit)?.let {
                put(side, it)
            }
        }
        measureGaze(frame, contacts)
    }

    /** Compare the point of Hand Mouse with where the wearer looks. */
    fun measureMouse(frame: TrackedFrame, pointers: PointerFrame) {
        val target = pointers.aim.target ?: return
        val contact =
            if (target.spaceKey == "desktop") pointers.desktopContact(target)
            else handMouseAim.side?.let(magnifierHands::beamContact)
        measureGaze(frame, mapOf(MouseContact to (contact ?: return)))
    }

    /**
     * Compare where the open [palms] and the [fists] are, both by side, with where the wearer
     * looks.
     */
    fun updateHandGazeCheck(
        frame: TrackedFrame,
        palms: Map<String, FloatArray>,
        fists: Map<String, FloatArray>,
    ) {
        val contacts =
            palms.mapKeys { (side, _) -> PalmContact + side } +
                fists.mapKeys { (side, _) -> FistContact + side }
        refused.removeAll {
            (it.startsWith(PalmContact) || it.startsWith(FistContact)) && it !in contacts
        }
        measureGaze(frame, contacts)
    }

    private fun measureGaze(frame: TrackedFrame, contacts: Map<String, FloatArray>) {
        val points = handTracking.points
        input.gazeCheck.update(
            handTracking.nowMs,
            contacts,
            GazeView(
                frame.contentEyeRays,
                points["VIEWER"] ?: points["HEAD"],
                points["VIEW_DIRECTION"],
                state.viewHalfAngles.get()[0],
            ),
            state.workspace.viewGestures,
        )
    }

    /** Whether a pinch with this contact is close enough to the gaze. Ask once per pinch. */
    fun gazeAllows(contact: String): Boolean {
        val settings = state.workspace.viewGestures
        val allowed = input.gazeCheck.allows(contact, handTracking.nowMs, settings.gazeCheck)
        logGaze(contact, "pinch", settings.gazeCheck, allowed)
        return allowed
    }

    /**
     * Whether the open palm on this [side] is close enough to the gaze to open the palm menu. Ask
     * in every frame until it is.
     */
    fun gazeAllowsPalm(side: String): Boolean =
        gazeAllowsNow(PalmContact + side, "palm", state.workspace.viewGestures.gazeCheckPalm)

    /** Whether the fist on this [side] is close enough to the gaze to start Follow. */
    fun gazeAllowsFist(side: String): Boolean =
        gazeAllowsNow(FistContact + side, "fist", state.workspace.viewGestures.gazeCheckFist)

    /**
     * Whether the hand on this [side] may move the cursor or bring something up by aiming alone in
     * this frame.
     */
    private fun gazeAllowsAim(side: String): Boolean =
        gazeAllowsNow(side, "aim", state.workspace.viewGestures.gazeCheckAim)

    /** The check for what is asked in every frame. Only changes are logged. */
    private fun gazeAllowsNow(contact: String, use: String, on: Boolean): Boolean {
        val allowed = input.gazeCheck.allows(contact, handTracking.nowMs, on)
        if (if (allowed) refused.remove(contact) else refused.add(contact))
            logGaze(contact, use, on, allowed)
        return allowed
    }

    private fun logGaze(contact: String, use: String, on: Boolean, allowed: Boolean) =
        Log.i(
            "FloatdeskPinch",
            "gaze check contact=$contact use=$use degrees=${input.gazeCheck.degrees(contact)} " +
                "limit=${state.workspace.viewGestures.gazeCheckDegrees} on=$on allowed=$allowed",
        )

    /** The wrist of the hand on this [side] in desk space. A failed conversion drops the frame. */
    fun wrist(frame: TrackedFrame, hands: WorkspaceHandFrame, side: String): FloatArray? =
        recoverGestureFrame(onSkipped) {
            hands.aimPoses[side]?.position?.let { wristInDesk(frame, it) }
        }

    /**
     * Update the typing lock, the toolbar's presence and the windows chosen by gaze or aim. Returns
     * whether the toolbar currently claims the contact.
     */
    fun updateSelection(
        frame: TrackedFrame,
        pointers: PointerFrame,
        focusInfo: WorkspaceInfo?,
        capturedChildren: Map<Long, List<DesktopWindow>>,
    ): Boolean {
        val workspace = state.workspace
        val windowGrab = input.windowGrab
        val paneGaze = pointers.gaze.paneGaze
        connection.typingQuietMs = workspace.typingQuietMs
        if (!windowGrab.engaged && (workspace.gazeToFocus || focusInfo?.windowMagnify == true))
            connection.pollTyping(handTracking.nowMs)
        input.typingLocked = connection.typingLocked(handTracking.nowMs)
        val paneOwner = paneGaze?.first?.id?.let { connection.windowCaptures.owner(it) }
        val popupGaze = paneGaze?.third?.let(PaneKeys::isMenu) == true
        val handChild =
            pointers.panelHands.keys.firstNotNullOfOrNull { side ->
                val key = pointers.panelHands[side]?.spaceKey
                pointers.panes
                    .firstOrNull { it.first == key && PaneKeys.isMenu(it.first) }
                    ?.second
                    ?.id
            }
        val shellGaze =
            paneOwner?.let { id -> focusInfo?.systemWindows?.any { it.id == id } } == true
        val toolbarEngaged =
            state.toolbarUi.updatePresence(
                handTracking.nowMs,
                frame.contentEyeRays,
                pointers.desktopHands,
                handTracking.points,
                pointers::desktopContact,
                pointers.gaze.toolbarGaze,
            )
        state.windowSelection.update(
            handTracking.nowMs,
            workspace,
            focusInfo,
            state.panes.fixedPins.values,
            capturedChildren,
            paneGaze,
            paneOwner,
            popupGaze,
            handChild,
            shellGaze,
            pointers.gaze.rawTarget,
            pointers.gaze.desktopTarget,
            pointerControl,
            magnifierHands,
            pointers.desktopHands.filterKeys(::gazeAllowsAim),
            pointers.panelHands.filterKeys(::gazeAllowsAim),
            pointerMode = pointers.choice.mode,
            hasEyeRays = frame.eyeRays.isNotEmpty(),
            toolbarGaze = pointers.gaze.toolbarGaze,
            toolbarEngaged = toolbarEngaged,
            windowGrabbing = windowGrab.engaged,
            mouseEngaged = input.mouseGestures.engaged || handTracking.viewHeld,
            typingLocked = input.typingLocked,
            hudReading = frame.hudReading,
            magnifierMoving = state.panes.magnifierMoving,
            reliable = frame.reliable,
            // The frame loop abandons a paused frame before it aims.
            resumed = true,
            displaysOpen = state.displayControlsOpen,
            palmOpen = state.palm.interaction.panel != null,
            monitorGrab = pointers.monitorGrab,
            nativeManipulation = pointers.nativeManipulation,
        )
        return toolbarEngaged
    }

    /** Resolve contacts on the desktop reference, continuing a held window drag if there is one. */
    fun resolveFocus(
        frame: TrackedFrame,
        pointers: PointerFrame,
        focusInfo: WorkspaceInfo?,
        capturedChildren: Map<Long, List<DesktopWindow>>,
    ): FocusFrame {
        val enabled = state.workspace.focusMode || state.workspace.windowGrabMode
        val referenceHands =
            if (enabled) pointers.panelHands.filterValues { it.spaceKey == PaneKeys.Reference }
            else emptyMap()
        val referenceGaze =
            pointers.gaze.paneGaze
                ?.takeIf { enabled && it.third == PaneKeys.Reference }
                ?.second
                ?.let { uv ->
                    PointerTarget(
                        0,
                        uv.first,
                        uv.second,
                        floatArrayOf(0f, 0f, 0f),
                        PaneKeys.Reference,
                    )
                }
        val liveContacts =
            focusAimContacts(
                referenceHands,
                if (pointers.nativeFocusGazeEnabled && !frame.hudReading) referenceGaze else null,
            )
        val dragPoses =
            handTracking.points
                .filterKeys { it == "LEFT" || it == "RIGHT" }
                .mapValues { (_, point) -> HandAimPose(point, floatArrayOf(0f, 0f, 0f, 1f)) }
        val heldDragContact =
            if (input.windowGrab.engaged) input.windowDragRay.point(dragPoses, handTracking.nowMs)
            else null
        val contacts = heldDragContact?.let { mapOf(it) } ?: liveContacts
        val mapping = submittedSurfaces.pane(PaneKeys.Reference)?.sourceMapping
        val dragPoint =
            heldDragContact?.second?.let { hit -> mapping?.extendedDesktopPoint(hit.u, hit.v) }
        val hover =
            if (enabled && focusInfo != null)
                contacts
                    .mapNotNull { (side, hit) ->
                        if (hit.monitor != 0) return@mapNotNull null
                        mapping
                            ?.desktopPoint(hit.u, hit.v)
                            ?.let { (u, v) -> focusInfo.hover(u, v, capturedChildren) }
                            ?.let { side to it }
                    }
                    .toMap()
            else emptyMap()
        return FocusFrame(
            enabled,
            referenceHands,
            liveContacts,
            contacts,
            dragPoses,
            heldDragContact,
            mapping,
            dragPoint,
            hover,
        )
    }

    /** Choose the window whose menu or menu indicator is shown. */
    fun updateToolbarHover(
        frame: TrackedFrame,
        pointers: PointerFrame,
        focusInfo: WorkspaceInfo?,
        capturedChildren: Map<Long, List<DesktopWindow>>,
        toolbarEngaged: Boolean,
    ) {
        state.toolbarUi.updateHover(
            handTracking.nowMs,
            state.workspace,
            focusInfo,
            capturedChildren,
            pointerControl,
            pointers.gaze.paneGaze,
            pointers.panelHands.filterKeys(::gazeAllowsAim),
            pointers.hoverHands.filterKeys(::gazeAllowsAim),
            magnifierHands,
            paneHoverNearGaze(
                state.panes.pointerHover,
                magnifierHands.keys.associateWith(magnifierHands::paneKey),
                ::gazeAllowsAim,
            ),
            pointers.gaze.desktopTarget,
            frame.hudReading,
            frame.contentEyeRays,
            handTracking.points["VIEWER"] ?: handTracking.points["HEAD"],
            pointers::desktopContact,
            connection::desktopPoint,
            toolbarEngaged,
            input.windowGrab.engaged ||
                handTracking.viewHeld ||
                state.panes.magnifierMoving ||
                pointers.monitorGrab ||
                pointers.nativeManipulation ||
                state.displayControlsOpen ||
                state.palm.interaction.panel != null ||
                !state.sceneActive,
            submittedSurfaces,
            state::toolbarStripFor,
        )
    }

    private fun magnifiedTarget(
        uv: Pair<Float, Float>,
        windowId: Long?,
        key: String,
    ): PointerTarget? {
        val bounds = connection.workspaceInfo.value?.bounds()
        return magnifierPointerTarget(
            uv,
            windowId,
            key,
            submittedSurfaces,
            bounds,
            connection.presentation(),
        )
    }

    /** Convert a wrist position from perception space. */
    private fun wristInDesk(frame: TrackedFrame, point: FloatArray): FloatArray = frameConversion {
        deskPose(session, frame.root, Pose(Vector3(point[0], point[1], point[2])))
    }
        .translation
        .toArray()
}
