package dev.floatdesk.client.palm

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.xr.arcore.Hand
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import dev.floatdesk.client.input.FingerPinch
import dev.floatdesk.client.input.PanelButtonArea
import dev.floatdesk.client.input.PanelGazeInput
import dev.floatdesk.client.surface.toRuntimePose
import dev.floatdesk.client.surface.toWorkspacePose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile

/** Own the palm menu's visible host, poke state and gaze activation. */
internal class WorkspacePalmInteraction {
    private val poke = PalmPoke()
    private val panelInput = PanelGazeInput()
    private val opening = PalmOpening()
    var panel by mutableStateOf<PalmPanelState?>(null)
    var focused by mutableStateOf<PalmAction?>(null)
        private set

    var lastAction by mutableStateOf(0L)
    var hostSide: String? = null
        private set

    private var lastPalmSeen = 0L

    fun beginSession() {
        hostSide = null
        lastPalmSeen = 0L
    }

    fun clearPoke() {
        poke.clear()
    }

    /**
     * Show, keep or hide the menu. [mayOpen] decides for a side whether its open palm may open it.
     */
    fun updateVisibility(
        hands: List<Pair<String, Hand>>,
        palmCandidates: MutableMap<String, PalmPanelState>,
        overlapping: Boolean,
        head: Pose?,
        unitsPerMeter: Float,
        layoutMode: Boolean,
        editing: Boolean,
        layouts: Map<PalmPage, PalmCustomLayout>,
        fingerTips: Map<String, FloatArray>,
        mayOpen: (String) -> Boolean,
        onAction: (PalmAction) -> Unit,
    ) {
        if (overlapping) palmCandidates.clear()
        val now = SystemClock.uptimeMillis()
        // An edited menu stays open without a hand, so a returning palm does not open it.
        val candidate =
            opening.choose(palmCandidates, hostSide, now) { panel != null || mayOpen(it) }
        if (candidate == null) {
            val hostTracked = hands.any { (side, hand) ->
                side == hostSide && hand.state.value.trackingState == TrackingState.TRACKING
            }
            // Brief joint dropouts should not repeatedly destroy/recreate the Android panel.
            // A tracked hand turning away still hides it immediately. Never poke a stale pose.
            if (hostTracked || now - lastPalmSeen > 120) {
                hostSide = null
                if (!editing) panel = null
            }
            poke.clear()
        } else {
            if (hostSide != candidate.side) poke.clear()
            if (panel == null)
                Log.i(
                    "Floatdesk",
                    "palm panel shown side=${candidate.side} unitsPerMeter=${candidate.unitsPerMeter} pose=${candidate.pose.toRuntimePose()}",
                )
            hostSide = candidate.side
            lastPalmSeen = now
            opening.shown(candidate.side, now)
            val centered =
                candidate.copy(
                    page = if (layoutMode) PalmPage.LAYOUT else PalmPage.MAIN,
                    pose =
                        panel?.pose
                            ?: (head ?: candidate.pose.toRuntimePose())
                                .compose(
                                    Pose(
                                        Vector3(
                                            0f,
                                            0f,
                                            -ViewLayers.PalmMenuDistanceM * unitsPerMeter,
                                        )
                                    )
                                )
                                .toWorkspacePose(),
                )
            panel = centered.copy(customLayout = layouts[centered.page])
            val other = if (candidate.side == "LEFT") "RIGHT" else "LEFT"
            if (!editing)
                poke
                    .update(centered.copy(customLayout = layouts[centered.page]), fingerTips[other])
                    ?.let { onAction(it) }
            // A platform click may arrive on release after our direct-contact press.
            if (poke.latchedContact) lastAction = SystemClock.uptimeMillis()
        }
    }

    fun updateGaze(
        now: Long,
        workspace: WorkspaceFile,
        latchedFollow: Boolean,
        editing: Boolean,
        contentEyeRays: List<Pair<FloatArray, FloatArray>>,
        mouseSamples: Map<String, FingerPinch>,
        onAction: (PalmAction) -> Unit,
        onDiagnostics: (Int) -> Unit,
    ) {
        val activePanel = panel.takeUnless { editing }
        val focusedButton = activePanel?.buttons?.firstOrNull { it.action == focused }
        val palmTip =
            if (activePanel != null && focusedButton != null)
                palmTooltipPlacement(
                    activePanel,
                    focusedButton,
                    palmTooltip(focusedButton.action, workspace, latchedFollow),
                )
            else null
        val panelHits =
            if (activePanel == null) emptyList()
            else
                contentEyeRays.mapNotNull { (origin, direction) ->
                    if (focusedButton != null && palmTip?.contains(origin, direction) == true)
                        floatArrayOf(
                            focusedButton.x + focusedButton.w * .5f,
                            focusedButton.y + focusedButton.h * .5f,
                        )
                    else palmRayPoint(activePanel, origin, direction)
                }
        val panelGaze =
            if (panelHits.isEmpty()) null
            else
                floatArrayOf(
                    panelHits.map { it[0] }.average().toFloat(),
                    panelHits.map { it[1] }.average().toFloat(),
                )
        val activate =
            panelInput.update(
                now,
                activePanel?.side,
                panelGaze,
                activePanel?.let { mouseSamples[it.side]?.middleMetres },
                activePanel?.buttons.orEmpty().map {
                    PanelButtonArea(it.action.ordinal, it.x, it.y, it.w, it.h)
                },
            )
        focused = panelInput.focused?.let { PalmAction.entries.getOrNull(it) }
        if (activate != null) PalmAction.entries.getOrNull(activate)?.let { onAction(it) }
        if (activePanel != null) onDiagnostics(panelHits.size)
    }
}
