// The top of the app: creates the runtime state, starts its effects and composes the scene.
package dev.floatdesk.client

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.compose.spatial.Subspace
import androidx.xr.runtime.Session
import androidx.xr.scenecore.PixelDensity
import androidx.xr.scenecore.scene
import dev.floatdesk.client.desktop.ControlPanel
import dev.floatdesk.client.desktop.DeskContent
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.workspace.WorkspaceStore
import java.io.File

/**
 * Compose the whole workspace, or the flat [ControlPanel] while there is no XR session.
 *
 * [WorkspaceRuntimeState] is remembered for the life of the composition. `store` belongs to the
 * activity and never changes. Effects keyed by the session restart when it is replaced.
 *
 * The calls below register effects in a fixed order, and none of them has a restart scope of its
 * own. State read by any of them recomposes this function as a whole.
 */
@Composable
internal fun FloatdeskApp(
    store: WorkspaceStore,
    dumpFile: File?,
    activityResumed: Boolean,
    onSession: (Session?) -> Unit,
) {
    val state = remember { WorkspaceRuntimeState(store, DeskConnection(dumpFile)) }
    val context = LocalContext.current
    val clickView = LocalView.current
    val deviceInteractive by rememberDeviceInteractive(context)
    ConnectWorkspace(state, context)
    val session = LocalSession.current
    ObserveSessionAndWake(state, session, activityResumed, deviceInteractive, onSession)
    ConfigureWorkspaceStream(state)
    state.applyViewingDistances()
    state.input.composeThresholds(state.workspace.pinchThresholds)
    ClearPalmFeedback(state.palm)
    val eyePermission = rememberEyeTrackingPermission(state, context)
    val spatial = LocalSpatialCapabilities.current.isSpatialUiEnabled
    val following =
        state.workspace.followRequested(
            state.follow.latched,
            state.follow.holdingFist,
            state.follow.suppressFist,
        )
    CancelGesturesOnOriginChange(state, session)
    EnsureFixedMagnifier(state)
    ApplyFocusReplies(state, clickView)
    ApplySceneVisibility(state)
    RedrawAimEachFrame(state, session)
    val guideRenderer = rememberGuideRenderer(session)
    val palmLayouts = remember(context) { PalmLayoutPreferences(context) }
    val palmActions =
        remember(session, context, clickView) {
            WorkspacePalmActions(state, session, context, clickView)
        }
    // The frame loop outlives a change of the context or view, so it looks the actions up.
    val currentPalmActions = rememberUpdatedState(palmActions)
    val density = LocalDensity.current
    val pixelDensity = session?.scene?.virtualPixelDensity
    LaunchedEffect(session) {
        runWorkspaceFrames(
            session ?: return@LaunchedEffect,
            context,
            clickView,
            state,
            palmLayouts.layouts,
            guideRenderer,
            onPalmAction = { currentPalmActions.value.perform(it) },
            requestEyePermission = { eyePermission.launch(EyeTrackingPermission) },
        )
    }
    ReconcileMonitorChanges(state)

    if (session != null && pixelDensity != null) {
        val actionEpoch = state.palm.inputEpoch.generation
        key(state.sceneEpoch) {
            Subspace {
                WorkspaceDesk(state, palmLayouts, palmActions, actionEpoch, density, pixelDensity)
            }
        }
        WorkspacePanes(state, session, density, pixelDensity)
    } else {
        SessionlessControls(state, session, context, spatial, following)
    }
}

/** Follow the XR session, and bring the scene back after the headset has slept. */
@Composable
@NonRestartableComposable
private fun ObserveSessionAndWake(
    state: WorkspaceRuntimeState,
    session: Session?,
    activityResumed: Boolean,
    deviceInteractive: Boolean,
    onSession: (Session?) -> Unit,
) {
    val (xrResumed, spatialUiAvailable) =
        observeWorkspaceSession(session, activityResumed, deviceInteractive, onSession) {
            state.store.save(state.workspace)
        }
    CoordinateWorkspaceWake(
        session,
        deviceInteractive,
        activityResumed,
        xrResumed,
        spatialUiAvailable,
        state.connection,
        sceneActive = { state.sceneActive },
        onSuspended = { if (state.pendingOriginSeat == null) state.pendingOriginSeat = "wake" },
        onSceneActive = { state.sceneActive = it },
        generation = { state.sceneEpoch },
        desktopRoot = state.deskSpace::get,
        onDetachedRoot = {
            state.deskSpace.set(null)
            state.deskRootVersion++
            state.sceneEpoch++
        },
    )
}

/**
 * The desktop, the palm menu and the Workspace page, inside the scene's subspace.
 *
 * `actionEpoch` is the input epoch of the composition that calls this. A touch that began before
 * hand input was lost carries an older epoch and is ignored.
 */
@Composable
@NonRestartableComposable
private fun WorkspaceDesk(
    state: WorkspaceRuntimeState,
    palmLayouts: PalmLayoutPreferences,
    palmActions: WorkspacePalmActions,
    actionEpoch: Int,
    density: Density,
    pixelDensity: PixelDensity,
) {
    val palm = state.palm
    DeskContent(
        connection = state.connection,
        onDeskRoot = { root ->
            if (state.deskSpace.getAndSet(root) !== root) state.deskRootVersion++
        },
        viewer = state.displayHead,
        sceneActive = state.sceneActive,
        viewerAngles = state.viewHalfAngles,
        workspace = state.workspace,
        desktopPreview = state.input.desktopPreview,
        onWorkspace = {
            state.workspace = it
            state.follow.generation += 1
        },
        monitors = state.monitors,
        store = state.store,
        density = density,
        pixelDensity = pixelDensity,
        palmPanel =
            palm.palmEdit?.let { it.panel.copy(customLayout = it.draft) } ?: palm.interaction.panel,
        latchedFollow = state.follow.latched,
        onPalmAction = { action ->
            if (palm.inputEpoch.accepts(actionEpoch)) palmActions.perform(action)
        },
        handInputAllowed = palm.inputEpoch.allowed,
        displayControlsOpen = state.displayControlsOpen,
        displayControlsPose = state.displayControlsPose,
        onCloseDisplays = { state.displayControlsOpen = false },
        onAddFixed = { state.addFixedMagnifier() },
        grabs = state.input.grabs,
        handTracking = state.handTracking,
        submittedSurfaces = state.panes.submittedSurfaces,
        pointerControl = state.input.pointerControl,
        dimPointer = state.input.dimPointer,
        panelFocused = palm.interaction.focused,
        panelPressed = palm.pressed,
        onManipulate = { state.updateManipulation(it) },
        savedLayoutPreviews = state.savedLayoutPreviews,
        palmEditing = palm.palmEditing(),
        onPalmDraft = { draft -> palm.palmEdit = palm.palmEdit?.copy(draft = draft) },
        onPalmEdited = { page, layout ->
            palm.palmEdit = null
            if (layout != null) {
                palmLayouts.save(page, layout)
                palm.interaction.panel = palm.interaction.panel?.copy(customLayout = layout)
            }
        },
    )
}

/** Connection controls on a flat panel, for when the app runs without an XR session. */
@Composable
private fun SessionlessControls(
    state: WorkspaceRuntimeState,
    session: Session?,
    context: Context,
    spatial: Boolean,
    following: Boolean,
) {
    val connection = state.connection
    ControlPanel(
        status = connection.status.value,
        spatial = spatial,
        onDisconnect = {
            connection.disconnect()
            connection.start(context)
        },
        onOpenWorkspace = {
            session?.scene?.requestFullSpace()
            state.toggleDisplays()
        },
        onReset = { state.resetDesk() },
        headLocked = following,
        latchedFollow = state.follow.latched,
        gestureNote = state.gestureNote,
        onToggleHead = {
            state.follow.latched = !state.follow.latched
            state.follow.suppressFist = false
            state.follow.generation += 1
        },
    )
}
