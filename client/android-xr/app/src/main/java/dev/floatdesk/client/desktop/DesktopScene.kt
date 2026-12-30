package dev.floatdesk.client.desktop

import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.subspace.SpatialExternalSurface
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.StereoMode
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.PixelDensity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.scene
import dev.floatdesk.client.WakeTrace
import dev.floatdesk.client.diagnostics.DiagnosticsPanel
import dev.floatdesk.client.input.PointerControl
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.manipulation.TwoHandManipulation
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.MonitorHello
import dev.floatdesk.client.palm.PalmAction
import dev.floatdesk.client.palm.PalmCustomLayout
import dev.floatdesk.client.palm.PalmPage
import dev.floatdesk.client.palm.PalmPanelState
import dev.floatdesk.client.settings.MonitorManagerPanel
import dev.floatdesk.client.settings.ViewStatusPanel
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.surface.liveOrNull
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore
import dev.floatdesk.client.workspace.hasUsableGeometry
import dev.floatdesk.client.workspace.reconcileMonitors
import dev.floatdesk.client.workspace.withViewingDistances
import dev.floatdesk.client.workspace.workspaceSeat
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay

/**
 * The desktops of the active layout with the panels that belong to the workspace itself: resource
 * values, Settings, connection messages and the palm menu. Panes of single windows are elsewhere.
 *
 * [viewer] is the head pose in the space of the workspace root. [onDeskRoot] reports the entity of
 * that space whenever it may have changed.
 *
 * The parts below are functions only to be readable. They are not restartable, so they recompose
 * together with this function, and the order of the calls is the order of the native scene.
 */
@Composable
internal fun DeskContent(
    connection: DeskConnection,
    onDeskRoot: (Entity) -> Unit,
    viewer: AtomicReference<Pose?>,
    sceneActive: Boolean,
    viewerAngles: AtomicReference<FloatArray>,
    workspace: WorkspaceFile,
    desktopPreview: DesktopPreview?,
    onWorkspace: (WorkspaceFile) -> Unit,
    monitors: List<MonitorHello>,
    store: WorkspaceStore,
    density: Density,
    pixelDensity: PixelDensity,
    palmPanel: PalmPanelState?,
    latchedFollow: Boolean,
    onPalmAction: (PalmAction) -> Unit,
    handInputAllowed: Boolean,
    displayControlsOpen: Boolean,
    displayControlsPose: Pose,
    onCloseDisplays: () -> Unit,
    onAddFixed: () -> Unit,
    grabs: MutableMap<Int, TwoHandManipulation>,
    handTracking: GrabTracking,
    submittedSurfaces: SubmittedSurfaces,
    pointerControl: PointerControl,
    dimPointer: Boolean,
    panelFocused: PalmAction?,
    panelPressed: PalmAction?,
    onManipulate: (Boolean) -> Unit,
    savedLayoutPreviews: List<FloatArray?>,
    palmEditing: Boolean,
    onPalmDraft: (PalmCustomLayout) -> Unit,
    onPalmEdited: (PalmPage, PalmCustomLayout?) -> Unit,
) {
    val session = LocalSession.current
    val latest = rememberUpdatedState(workspace)
    val handInputNow = rememberUpdatedState(handInputAllowed)
    val layout =
        workspace
            .reconcileMonitors(monitors.map { Triple(it.name, it.width, it.height) })
            .layouts[workspace.activeLayout]
            .orEmpty()
    DiagnosticsPanel(
        connection,
        viewer,
        { handTracking.unitsPerMeter },
        { viewerAngles.get() },
        workspace.showResources,
        workspace.viewDetailDebug,
        workspace.sphericalWarp,
        workspace.layoutModeActive,
    )
    DeskSettingsPanel(
        displayControlsOpen,
        displayControlsPose,
        connection,
        workspace,
        latest,
        store,
        handTracking,
        density,
        pixelDensity,
        onWorkspace,
        onCloseDisplays,
        onAddFixed,
    )
    if (sceneActive) DeskStatusPanel(connection, viewer, handTracking, density, pixelDensity)
    palmPanel
        ?.takeIf { handInputAllowed || palmEditing }
        ?.let { panel ->
            DeskPalmPanels(
                panel,
                connection,
                workspace,
                density,
                pixelDensity,
                latchedFollow,
                palmEditing,
                panelFocused,
                panelPressed,
                savedLayoutPreviews,
                onPalmAction,
                onPalmDraft,
                onPalmEdited,
            )
        }
    if (session != null) DeskRootProbe(session, sceneActive, density, pixelDensity, onDeskRoot)
    val controlsOpenNow = rememberUpdatedState(displayControlsOpen)
    val previewNow = rememberUpdatedState(desktopPreview)
    val scope =
        remember(
            connection,
            store,
            submittedSurfaces,
            pointerControl,
            handTracking,
            viewer,
            density,
            pixelDensity,
            onWorkspace,
            onManipulate,
            onDeskRoot,
        ) {
            DesktopScope(
                connection,
                store,
                submittedSurfaces,
                pointerControl,
                handTracking,
                viewer,
                density,
                pixelDensity,
                latest,
                handInputNow,
                controlsOpenNow,
                previewNow,
                onWorkspace,
                onManipulate,
                onDeskRoot,
            )
        }
    layout.forEachIndexed { index, placement ->
        val units = workspace.referenceUnitsPerMeter ?: handTracking.unitsPerMeter
        if (!placement.hasUsableGeometry(workspace.workspaceSeat(units) ?: Pose(), units))
            return@forEachIndexed
        key(placement.hostSourceId, placement.pixelWidth, placement.pixelHeight) {
            val preview = desktopPreview.takeIf { index == 0 }
            DesktopMonitor(scope, index, placement, preview, session, grabs, displayControlsOpen)
        }
    }
}

/** Height of the Settings panel for each of its pages, for a panel at 0.9 scene units. */
private fun settingsPageHeight(page: String) =
    when (page) {
        "Settings" -> .49f
        "Focus & magnification" -> .40f
        "Pinches" -> .48f
        "Pan & zoom" -> .56f
        "Gaze check" -> .42f
        "Viewing distance" -> .42f
        "Virtual screen setup" -> .38f
        else -> .65f
    }

/** The Settings panel. The chosen page is remembered while the panel is closed. */
@Composable
@NonRestartableComposable
private fun DeskSettingsPanel(
    open: Boolean,
    pose: Pose,
    connection: DeskConnection,
    workspace: WorkspaceFile,
    latest: State<WorkspaceFile>,
    store: WorkspaceStore,
    handTracking: GrabTracking,
    density: Density,
    pixelDensity: PixelDensity,
    onWorkspace: (WorkspaceFile) -> Unit,
    onClose: () -> Unit,
    onAddFixed: () -> Unit,
) {
    var page by remember { mutableStateOf("Settings") }
    // The panel keeps its size while it is open, even if the scale of the scene is corrected.
    val scale = remember(pose) { settingsPanelScale(handTracking.unitsPerMeter) }
    if (!open) return
    SpatialPanel(
        modifier =
            placedPanel(
                pose,
                if (page == "Workspace") .60f else .52f,
                settingsPageHeight(page),
                density,
                pixelDensity,
                scale = scale,
            )
    ) {
        MonitorManagerPanel(
            connection,
            workspace.screenSpacing,
            { onWorkspace(workspace.copy(screenSpacing = it)) },
            { store.save(latest.value) },
            onClose,
            workspace.pinchThresholds,
            { profile ->
                val next = latest.value.copy(pinchThresholds = profile)
                onWorkspace(next)
                store.save(next)
            },
            workspace.viewDetailDebug,
            { enabled ->
                val next = latest.value.copy(viewDetailDebug = enabled)
                onWorkspace(next)
                store.save(next)
            },
            workspace,
            { next ->
                store.save(next)
                onWorkspace(next)
            },
            onPage = { page = it },
            onAddFixed = onAddFixed,
            onViewingDistances = { nearest, farthest, persist ->
                val next = latest.value.withViewingDistances(nearest, farthest)
                ViewLayers.configure(next.nearestDistanceM, next.farthestDistanceM)
                onWorkspace(next)
                if (persist) store.save(next)
            },
        )
    }
}

/** Says why there is no video, while something keeps it away. */
@Composable
@NonRestartableComposable
private fun DeskStatusPanel(
    connection: DeskConnection,
    viewer: AtomicReference<Pose?>,
    handTracking: GrabTracking,
    density: Density,
    pixelDensity: PixelDensity,
) {
    val thermalPaused by connection.thermalPaused
    val reloading by connection.reloading
    val connectionProblem by connection.problem
    val message =
        when {
            thermalPaused -> "Video paused while headset cools"
            connectionProblem != null -> connectionProblem
            reloading -> "Updating screens…"
            else -> null
        }
    if (message != null)
        ViewStatusPanel(
            message,
            !thermalPaused,
            viewer,
            { handTracking.unitsPerMeter },
            density,
            pixelDensity,
        )
}

/**
 * Finds the entity that Compose places the workspace in, with a tiny surface that is always there.
 *
 * The palm menu and hand tracking need that space even before the host sends video, so they cannot
 * wait for a desktop to provide it.
 */
@Composable
@NonRestartableComposable
private fun DeskRootProbe(
    session: Session,
    sceneActive: Boolean,
    density: Density,
    pixelDensity: PixelDensity,
    onDeskRoot: (Entity) -> Unit,
) {
    var probe by remember(session) { mutableStateOf<Surface?>(null) }
    val rootCallback = rememberUpdatedState(onDeskRoot)
    LaunchedEffect(session, probe, sceneActive) {
        val surface = probe ?: return@LaunchedEffect
        if (!sceneActive) return@LaunchedEffect
        // On a remount the surface callback can precede SceneCore parenting.
        // Re-resolve the actual parent after wake even if the probe Surface was retained.
        while (surface.isValid) {
            val parent = probeParent(session, surface)
            if (parent != null && runCatching { parent.getScale(Space.ACTIVITY) }.isSuccess) {
                rootCallback.value(parent)
                WakeTrace.record("workspace probe parent=${System.identityHashCode(parent)}")
                break
            }
            delay(50)
        }
    }
    SpatialExternalSurface(
        stereoMode = StereoMode.Mono,
        modifier = placedPanel(Pose(floatArrayOf(0f, 0f, 1f)), .002f, .002f, density, pixelDensity),
    ) {
        onSurfaceCreated { probe = it }
        onSurfaceDestroyed { probe = null }
    }
}

/** The parent of the entity that shows [surface], or null while SceneCore has not placed it yet. */
private fun probeParent(session: Session, surface: Surface): Entity? = runCatching {
    session.scene
        .getEntitiesOfType(SurfaceEntity::class.java)
        .firstOrNull { it.getSurface() === surface }
        ?.parent
        .liveOrNull()
}
    .getOrNull()
