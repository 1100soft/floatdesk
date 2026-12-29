package dev.floatdesk.client.manipulation

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.input.pointerSurfacePoint
import dev.floatdesk.client.pane.MagnifierContacts
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.monitorPlaced
import dev.floatdesk.client.workspace.workspaceSeat

/** Move every desktop that is held with both hands, and save the layout when a grab ends. */
internal fun advanceDesktopGrabs(
    enabled: Boolean,
    grabs: Map<Int, TwoHandManipulation>,
    tracking: GrabTracking,
    store: WorkspaceStore,
    workspace: () -> WorkspaceFile,
    onWorkspace: (WorkspaceFile) -> Unit,
    onManipulate: (Boolean) -> Unit,
) {
    if (!enabled) return
    for ((index, grab) in grabs) {
        val file = workspace()
        val placement = file.monitorAt(index) ?: continue
        val frame =
            TwoHandTargetFrame(
                "desktop:$index",
                placement,
                null,
                file.workspaceSeat(tracking.unitsPerMeter),
            )
        val update = grab.advance(frame, tracking)
        update.placement?.let {
            onWorkspace(file.monitorPlaced(index, committedTwoHandPlacement(it), store, false))
        }
        if (update.wasBusy && !update.busy) {
            onManipulate(false)
            store.save(workspace())
        }
    }
}

/** Preview and acquisition use current validated native UV contacts. */
internal fun acquireDesktopGrab(
    enabled: Boolean,
    workspace: WorkspaceFile,
    grabs: Map<Int, TwoHandManipulation>,
    tracking: GrabTracking,
    meshes: Map<Int, MonitorMesh?>,
    hoverHands: Map<String, PointerTarget>,
    magnifierHands: MagnifierContacts,
    contactTimes: Map<String, Long?> = emptyMap(),
    onManipulate: (Boolean) -> Unit,
) {
    val left = hoverHands["LEFT"]
    val right = hoverHands["RIGHT"]
    for ((monitor, grab) in grabs) {
        val leftPinched = "LEFT" in tracking.pinched
        val rightPinched = "RIGHT" in tracking.pinched
        val leftTracked = "LEFT" in tracking.points
        val rightTracked = "RIGHT" in tracking.points
        val leftInPane = "LEFT" in magnifierHands
        val rightInPane = "RIGHT" in magnifierHands
        val sameMonitor = left != null && right != null && left.monitor == right.monitor
        val state =
            "enabled=$enabled busy=${grab.busy} leftPinched=$leftPinched rightPinched=$rightPinched " +
                "leftTracked=$leftTracked rightTracked=$rightTracked leftHover=${left?.monitor} rightHover=${right?.monitor} " +
                "sameMonitor=$sameMonitor leftInPane=$leftInPane rightInPane=$rightInPane"
        fun age(side: String) = contactTimes[side]?.let { tracking.nowMs - it } ?: -1L
        val detail =
            "leftHoverAgeMs=${age("LEFT")} rightHoverAgeMs=${age("RIGHT")} " +
                "leftSpace=${left?.spaceKey} rightSpace=${right?.spaceKey}"
        grab.traceAcquisition(monitor, tracking.nowMs, state, detail)
    }
    if (!enabled || listOf("LEFT", "RIGHT").any { it in magnifierHands || it !in tracking.pinched })
        return
    val pairLeft = left ?: return
    val pairRight = right ?: return
    if (pairLeft.monitor != pairRight.monitor) return
    val placement = workspace.monitorAt(pairLeft.monitor) ?: return
    val grab = grabs[pairLeft.monitor] ?: return
    if (grab.engaged) return
    val mesh = meshes[pairLeft.monitor]
    val frame =
        TwoHandTargetFrame(
            "desktop:${pairLeft.monitor}",
            placement,
            mesh,
            workspace.workspaceSeat(tracking.unitsPerMeter),
        )
    val contacts =
        listOf("LEFT" to pairLeft, "RIGHT" to pairRight).map { (side, hit) ->
            TwoHandContact(
                frame.key,
                side,
                pointerSurfacePoint(hit, placement.physicalWidthM, placement.physicalHeightM, mesh),
            )
        }
    grab.acquire(frame, contacts, tracking)?.let {
        if (it.wasBusy != it.busy) onManipulate(it.busy)
    }
}

/**
 * The guides of the grabs that would start if the hands closed now, by desktop. They use the
 * presented geometry. A hand on a pane takes precedence over the desktop behind it.
 */
internal fun desktopGrabPreviews(
    enabled: Boolean,
    workspace: WorkspaceFile,
    hoverHands: Map<String, PointerTarget>,
    magnifierHands: MagnifierContacts,
    desktops: Map<Int, SubmittedDesktop>,
    tracking: GrabTracking,
): Map<Int, GrabGuide> {
    if (!enabled || hoverHands.keys.any { it in magnifierHands }) return emptyMap()
    return hoverHands.values
        .groupBy { it.monitor }
        .mapNotNull { (index, points) ->
            val left = hoverHands["LEFT"]?.takeIf { it.monitor == index }
            val right = hoverHands["RIGHT"]?.takeIf { it.monitor == index }
            val desktop = desktops[index]
            val placement = workspace.monitorAt(index)
            if (
                points.size != 2 ||
                    left == null ||
                    right == null ||
                    placement == null ||
                    desktop == null
            )
                null
            else previewGrabGuide(placement, desktop, left, right, tracking)?.let { index to it }
        }
        .toMap()
}
