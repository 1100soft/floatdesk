package dev.floatdesk.client.pane

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.toolbar.ToolbarTarget
import dev.floatdesk.client.toolbar.WorkspaceToolbarUi
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.workspaceSeat
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay

/** How often an empty place looks whether its surface may be created, in ms. */
private const val PreparePollMs = 250L

/**
 * The magnifiers placed in the scene, each in one of the [slots]. A magnifier shows its pinned
 * window, else the window its open toolbar acts on, else the selected one. Returns the requested
 * panes by record ID.
 *
 * Empty places are composed too. They create their surfaces ahead and keep them.
 */
@Composable
internal fun WorkspaceFixedMagnifiers(
    session: Session,
    root: Entity,
    layoutBasis: MonitorPlacement,
    fixedViewer: Pose,
    viewer: AtomicReference<Pose?>,
    connection: DeskConnection,
    workspace: () -> WorkspaceFile,
    slots: MagnifierSlots,
    fixedRuntime: Map<String, MagnifiedWindow>,
    fixedPins: Map<String, Long>,
    toolbar: WorkspaceToolbarUi,
    selectedWindow: () -> Long?,
    sceneReady: () -> Boolean,
    displaysOpen: Boolean,
    placementRevision: Int,
    tracking: GrabTracking,
    submissions: SubmittedSurfaces,
    contacts: MagnifierContacts,
    onReady: () -> Unit,
    onPlacement: (String, MagnifiedWindow, Boolean) -> Unit,
    onMoving: (String, Boolean) -> Unit,
    onPointerHover: (String, Boolean, Boolean) -> Unit,
): List<Pair<String, MagnifiedWindow>> {
    val rendered = mutableListOf<Pair<String, MagnifiedWindow>>()
    val curved = workspace().sphericalWarp && RenderPolicy.CustomMeshes
    val records = workspace().fixedMagnifiers.associateBy { it.id }
    for (slot in slots.assign(records.keys.toList())) key(slot) {
        val record = slot.record?.let(records::get)
        val id = record?.id
        val source = id?.let {
            magnifierSource(it, connection, fixedRuntime[it], fixedPins, toolbar, selectedWindow)
        }
        val enabled =
            source != null &&
                source.id > 0L &&
                magnifierSurfacesAllowed(workspace().magnifyWindow, sceneReady(), displaysOpen)
        val pane = record?.let {
            magnifierPane(
                it,
                source,
                enabled,
                layoutBasis,
                fixedViewer,
                tracking,
                curved,
                fixedRuntime,
            )
        }
        if (enabled && id != null && pane != null) rendered.add(id to pane)
        PrepareSlot(slot, curved) { sceneReady() && connection.workspaceInfo.value != null }
        WindowMagnifierPanel(
            session,
            root,
            pane?.takeIf { enabled },
            connection,
            id in fixedPins,
            viewer,
            { tracking.unitsPerMeter },
            tracking,
            submissions,
            onReady = onReady,
            onError = { Log.w("Floatdesk", it) },
            onHover = { side, uv, contact ->
                if (id != null && pane != null)
                    contacts.update(
                        id,
                        side,
                        uv,
                        pane.id,
                        now = SystemClock.uptimeMillis(),
                        beamContact = contact,
                    )
            },
            onPlacement = { next, manipulated ->
                if (id != null) onPlacement(id, next, manipulated)
            },
            onMoving = { if (id != null) onMoving(id, it) },
            onPointerHover = { hands, gaze -> if (id != null) onPointerHover(id, hands, gaze) },
            allowManipulation = workspace().layoutModeActive,
            freeManipulation = workspace().layoutModeActive,
            topologyKey = slot.key,
            projectionMode = workspace().sphericalWarp,
            retainLastFrame = true,
            savedPaneSize = record?.let { it.widthM to it.heightM },
            placementOrigin = workspace().workspaceSeat(tracking.unitsPerMeter),
            placementRevision = placementRevision,
            slot = slot,
        )
    }
    return rendered
}

/** Let an empty place create its surface once [ready], and forget that when the scene goes. */
@Composable
private fun PrepareSlot(slot: MagnifierSlot, curved: Boolean, ready: () -> Boolean) {
    LaunchedEffect(slot, curved) {
        if (!curved) return@LaunchedEffect
        while (!ready()) delay(PreparePollMs)
        slot.prepare = true
    }
    DisposableEffect(slot) { onDispose { slot.release() } }
}

/** The window that the magnifier [id] shows, or null before the host has named any. */
private fun magnifierSource(
    id: String,
    connection: DeskConnection,
    previous: MagnifiedWindow?,
    fixedPins: Map<String, Long>,
    toolbar: WorkspaceToolbarUi,
    selectedWindow: () -> Long?,
): DesktopWindow? {
    val info = connection.workspaceInfo.value
    val selected =
        fixedPins[id]
            ?: toolbar.window?.takeIf { (toolbar.target as? ToolbarTarget.Magnifier)?.key == id }
            ?: selectedWindow()
            ?: info?.windows?.firstOrNull()?.id
    val capture = selected?.let { info?.magnificationOwner(it) ?: it }
    return connection.windowCaptures.source(capture)
        ?: previous
            ?.takeIf { it.id == capture }
            ?.let { DesktopWindow(it.id, 0, 0, it.sourceWidth, it.sourceHeight) }
}

/** The pane for [record]. While it is not [enabled] it stays what it was last. */
private fun magnifierPane(
    record: FixedMagnifierPlacement,
    source: DesktopWindow?,
    enabled: Boolean,
    layoutBasis: MonitorPlacement,
    fixedViewer: Pose,
    tracking: GrabTracking,
    curved: Boolean,
    fixedRuntime: Map<String, MagnifiedWindow>,
): MagnifiedWindow {
    val previous = fixedRuntime[record.id]
    val units = tracking.unitsPerMeter
    return if (enabled)
        fixedMagnifier(
            record,
            layoutBasis,
            source,
            fixedViewer,
            units,
            curved,
            previous = previous,
            updateGeometry = false,
        )
    else previous ?: fixedMagnifier(record, layoutBasis, source, fixedViewer, units, false)
}
