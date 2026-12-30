package dev.floatdesk.client.pane

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.workspaceSeat
import java.util.concurrent.atomic.AtomicReference

/**
 * The small copy of the whole desktop. Without a saved placement it starts below and to the right
 * of the viewer's centre, and that is saved.
 */
@Composable
internal fun WorkspaceReferencePane(
    session: Session,
    root: Entity,
    layoutBasis: MonitorPlacement,
    fixedViewer: Pose,
    viewer: AtomicReference<Pose?>,
    connection: DeskConnection,
    workspace: WorkspaceFile,
    previous: MagnifiedWindow?,
    sceneReady: () -> Boolean,
    displaysOpen: Boolean,
    placementRevision: Int,
    tracking: GrabTracking,
    submissions: SubmittedSurfaces,
    contacts: MagnifierContacts,
    ink: () -> VideoAim,
    saveInitialPlacement: (FixedMagnifierPlacement) -> Unit,
    onPlacement: (MagnifiedWindow, Boolean, Float) -> Unit,
    onMoving: (Boolean) -> Unit,
    onPointerHover: (Boolean, Boolean) -> Unit,
) {
    val enabled = magnifierSurfacesAllowed(workspace.desktopReference, sceneReady(), displaysOpen)
    val unit = tracking.unitsPerMeter
    val record =
        workspace.referencePlacement
            ?: run {
                val origin =
                    Pose(
                        transformPoint(
                            fixedViewer,
                            floatArrayOf(.32f * unit, -.22f * unit, -MagnifierDistanceM * unit),
                        ),
                        fixedViewer.rotation,
                    )
                val initial =
                    MagnifiedWindow(
                        -1,
                        origin,
                        .42f * unit,
                        .25f * unit,
                        layoutBasis.pixelWidth,
                        layoutBasis.pixelHeight,
                    )
                saveFixedMagnifier(PaneKeys.Reference, initial, layoutBasis, unit)
            }
    if (enabled && workspace.referencePlacement == null) SideEffect { saveInitialPlacement(record) }
    val display = workspace.monitorAt(0) ?: layoutBasis
    val source = DesktopWindow(-1, 0, 0, display.pixelWidth, display.pixelHeight)
    val pane =
        fixedMagnifier(
            record,
            layoutBasis,
            source,
            fixedViewer,
            unit,
            workspace.sphericalWarp && RenderPolicy.CustomMeshes,
            previous,
            updateGeometry = false,
        )
    WindowMagnifierPanel(
        session,
        root,
        pane.takeIf { enabled },
        connection,
        false,
        viewer,
        { tracking.unitsPerMeter },
        tracking,
        submissions,
        onReady = {},
        onError = { Log.w("Floatdesk", it) },
        onHover = { side, uv, contact ->
            contacts.update(
                PaneKeys.Reference,
                side,
                uv,
                -1,
                now = SystemClock.uptimeMillis(),
                beamContact = contact,
            )
        },
        onPlacement = { next, changed -> onPlacement(next, changed, unit) },
        onMoving = onMoving,
        onPointerHover = onPointerHover,
        topologyKey = PaneKeys.Reference,
        showFrame = false,
        allowManipulation = workspace.layoutModeActive,
        freeManipulation = workspace.layoutModeActive,
        desktopMirror = true,
        projectionMode = workspace.sphericalWarp,
        mirrorOverlay = ink,
        placementOrigin = workspace.workspaceSeat(unit),
        placementRevision = placementRevision,
    )
}
