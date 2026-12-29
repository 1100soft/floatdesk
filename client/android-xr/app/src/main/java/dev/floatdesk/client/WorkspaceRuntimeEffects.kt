// The runtime's effects besides the frame loop. FloatdeskApp calls them in registration order.
//
// None of them is restartable, by annotation or because it returns a value. Their state reads
// belong
// to FloatdeskApp, which recomposes as one unit. Several values it passes on, such as the latest
// viewer pose, are not Compose state and are refreshed only by that recomposition.
package dev.floatdesk.client

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import android.view.SoundEffectConstants
import android.view.View
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.xr.runtime.Session
import androidx.xr.scenecore.PanelClippingConfig
import androidx.xr.scenecore.scene
import dev.floatdesk.client.desktop.focusReplyBounds
import dev.floatdesk.client.input.FocusResult
import dev.floatdesk.client.manipulation.GrabGuideRenderer
import dev.floatdesk.client.net.sendWakeOnLan
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.workspace.focusDesktopRegion
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.monitorPlaced
import dev.floatdesk.client.workspace.reconcileMonitors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal const val EyeTrackingPermission = "android.permission.EYE_TRACKING_FINE"

internal fun Context.eyeTrackingAllowed(): Boolean =
    checkSelfPermission(EyeTrackingPermission) == PackageManager.PERMISSION_GRANTED

internal fun Session.isResumed(): Boolean =
    lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

/** Keep the connection open while the app is composed, and wake the host once at startup. */
@Composable
@NonRestartableComposable
internal fun ConnectWorkspace(state: WorkspaceRuntimeState, context: Context) {
    val connection = state.connection
    LaunchedEffect(connection) { connection.start(context) }
    DisposableEffect(connection) { onDispose { connection.disconnect() } }
    val startupWakeMac = remember { state.workspace.wakeMac }
    LaunchedEffect(startupWakeMac) {
        if (startupWakeMac.isNotEmpty())
            withContext(Dispatchers.IO) { sendWakeOnLan(startupWakeMac) }
    }
}

/** Send changed presentation, sound and encoder settings to the connection. */
@Composable
@NonRestartableComposable
internal fun ConfigureWorkspaceStream(state: WorkspaceRuntimeState) {
    val connection = state.connection
    LaunchedEffect(state.workspace.screenSpacing) {
        connection.configurePresentation(state.workspace.screenSpacing)
    }
    LaunchedEffect(state.workspace.desktopAudio) {
        connection.configureAudio(state.workspace.desktopAudio)
    }
    LaunchedEffect(
        state.workspace.encoderQuality,
        state.workspace.encoderMbps,
        state.workspace.sharpening,
        state.workspace.detailTargetFps,
    ) {
        connection.configureVideo(
            state.workspace.encoderQuality,
            state.workspace.encoderMbps,
            state.workspace.sharpening,
            state.workspace.detailTargetFps,
        )
    }
}

/** End the pressed look of a palm button shortly after the press. */
@Composable
@NonRestartableComposable
internal fun ClearPalmFeedback(palm: PalmRuntimeState) {
    LaunchedEffect(palm.feedbackAt) {
        if (palm.feedbackAt > 0) {
            delay(180)
            palm.pressed = null
        }
    }
}

/** Ask for eye tracking whenever an enabled feature or the host's window detail can use it. */
@Composable
internal fun rememberEyeTrackingPermission(
    state: WorkspaceRuntimeState,
    context: Context,
): ActivityResultLauncher<String> {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted)
                Toast.makeText(
                        context,
                        "Gaze permission was not granted. Hand pointing remains available.",
                        Toast.LENGTH_LONG,
                    )
                    .show()
        }
    val windowDetailAvailable = state.connection.workspaceInfo.value?.windowMagnify == true
    LaunchedEffect(
        state.workspace.sphericalWarp,
        state.workspace.gazeToFocus,
        state.workspace.magnifyWindow,
        windowDetailAvailable,
    ) {
        if (
            (state.workspace.sphericalWarp ||
                state.workspace.gazeToFocus ||
                state.workspace.magnifyWindow ||
                windowDetailAvailable) && !context.eyeTrackingAllowed()
        )
            launcher.launch(EyeTrackingPermission)
    }
    return launcher
}

/** When the system moves the activity's origin, cancel gestures and seat the layout again. */
@Composable
@NonRestartableComposable
internal fun CancelGesturesOnOriginChange(state: WorkspaceRuntimeState, session: Session?) {
    DisposableEffect(session) {
        session?.scene?.panelClippingConfig = PanelClippingConfig(isDepthTestEnabled = false)
        val listener = Runnable {
            Log.w("Floatdesk", "XR activity origin changed; cancelling gestures")
            if (state.pendingOriginSeat == null) state.pendingOriginSeat = "xr_origin_change"
            state.cancelGrabs()
            state.input.manipulating = false
            state.follow.suppressFist = true
            state.follow.generation += 1
        }
        session?.scene?.activitySpace?.addOriginChangedListener(listener)
        onDispose {
            runCatching { session?.scene?.activitySpace?.removeOriginChangedListener(listener) }
        }
    }
}

/** Drop the current magnifier when magnification changes, and make sure that one exists. */
@Composable
@NonRestartableComposable
internal fun EnsureFixedMagnifier(state: WorkspaceRuntimeState) {
    val windowSelection = state.windowSelection
    LaunchedEffect(state.workspace.magnifyWindow, state.workspace.fixedMagnifiers.isEmpty()) {
        windowSelection.dismiss(SystemClock.uptimeMillis())
        windowSelection.inPlaceWindow = null
        windowSelection.magnifierReady = false
        if (state.workspace.magnifyWindow) {
            while (
                state.workspace.fixedMagnifiers.isEmpty() &&
                    (state.workspace.monitorAt(0) == null || state.magnifierViewer.get() == null)
            ) delay(100)
            if (state.workspace.fixedMagnifiers.isEmpty()) {
                delay(100)
                if (state.workspace.fixedMagnifiers.isEmpty()) state.addFixedMagnifier()
            }
        }
    }
}

/** Frame the region that the host reports for the pending focus request. */
@Composable
@NonRestartableComposable
internal fun ApplyFocusReplies(state: WorkspaceRuntimeState, clickView: View) {
    val focusReply by state.connection.focusResult
    LaunchedEffect(focusReply) {
        val reply = focusReply ?: return@LaunchedEffect
        if (state.applyFocusReply(reply)) clickView.playSoundEffect(SoundEffectConstants.CLICK)
    }
}

/**
 * Fit the focused region into the central view. The framing is temporary: the authored desktop is
 * kept aside, and nothing is saved. Returns whether the desktop was framed.
 */
private fun WorkspaceRuntimeState.applyFocusReply(reply: FocusResult): Boolean {
    val index = focus.pendingMonitor ?: return false
    focus.pendingMonitor = null
    val selectedWindow = focus.pendingWindow
    focus.pendingWindow = null
    if (workspace.layoutModeActive) return false
    val rect = reply.rect
    if (!reply.ok || rect == null) {
        gestureNote = reply.message.ifEmpty { "Could not focus target" }
        return false
    }
    val bounds =
        focusReplyBounds(rect, panes.submittedSurfaces.desktop(index)) {
            connection.directDesktopMapping(index)
        } ?: return false
    val screen = workspace.monitorAt(index) ?: return false
    val head = store.viewerReference ?: displayHead.get() ?: return false
    val viewer = viewerAt(head)
    val angles = viewHalfAngles.get()
    cancelGrabs()
    input.pointerControl.clear()
    input.manipulating = false
    val authored = workspace.unfocusedDesktop ?: screen
    val fitted =
        focusDesktopRegion(
            screen,
            bounds,
            viewer,
            angles[0],
            angles[1],
            handTracking.unitsPerMeter,
            workspace.sphericalWarp,
            workspace.desktopHome ?: authored.pose,
            authored,
        )
    if (workspace.layoutOrigin == null || workspace.desktopHome == null)
        workspace =
            workspace.copy(
                layoutOrigin = workspace.layoutOrigin ?: screen.pose,
                desktopHome = workspace.desktopHome ?: screen.pose,
            )
    workspace =
        workspace.copy(unfocusedDesktop = authored).monitorPlaced(index, fitted, store, false)
    focus.detailWindow = selectedWindow
    gestureNote = ""
    pendingOriginSeat = null
    follow.suppressFist = true
    follow.generation += 1
    return true
}

/** Stop desktop video behind the Workspace page, and close toolbars that have lost their scene. */
@Composable
@NonRestartableComposable
internal fun ApplySceneVisibility(state: WorkspaceRuntimeState) {
    LaunchedEffect(state.displayControlsOpen, state.sceneActive) {
        state.connection.setDesktopVisible(!state.displayControlsOpen)
        if (state.displayControlsOpen || !state.sceneActive) {
            state.toolbarUi.selection.clear()
            state.toolbarUi.target = null
        }
    }
}

/** Redraw the aiming beams on every display frame, which is more often than the frame loop runs. */
@Composable
@NonRestartableComposable
internal fun RedrawAimEachFrame(state: WorkspaceRuntimeState, session: Session?) {
    LaunchedEffect(session) {
        var frames = 0
        var began = SystemClock.uptimeMillis()
        while (isActive) {
            if (!state.connection.isRenderingActive() || session?.isResumed() != true) {
                delay(100)
                continue
            }
            withFrameNanos {}
            frames++
            val now = SystemClock.uptimeMillis()
            if (now - began >= 5000) {
                Log.i("Floatdesk", "ray display frames=$frames windowMs=${now-began}")
                frames = 0
                began = now
            }
            runCatching { state.input.redrawAim.get().invoke() }
                .onFailure { Log.w("Floatdesk", "Ray frame update failed", it) }
        }
    }
}

/**
 * Load the guide models for `session` and close them with it. The state is null until they are
 * loaded, and again after the frame loop has discarded a renderer that failed.
 */
@Composable
internal fun rememberGuideRenderer(session: Session?): MutableState<GrabGuideRenderer?> {
    val guideRenderer = remember(session) { mutableStateOf<GrabGuideRenderer?>(null) }
    LaunchedEffect(session) {
        if (!RenderPolicy.GrabGuides) return@LaunchedEffect
        val current = session ?: return@LaunchedEffect
        val renderer =
            try {
                GrabGuideRenderer.create(current)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                Log.e("Floatdesk", "Could not load grab guide meshes", failure)
                return@LaunchedEffect
            }
        guideRenderer.value = renderer
        try {
            awaitCancellation()
        } finally {
            guideRenderer.value = null
            renderer.close()
        }
    }
    DisposableEffect(guideRenderer.value) {
        val renderer = guideRenderer.value
        onDispose { renderer?.close() }
    }
    return guideRenderer
}

/** Follow the host's screen arrangement, keeping the placement of screens that remain. */
@Composable
@NonRestartableComposable
internal fun ReconcileMonitorChanges(state: WorkspaceRuntimeState) {
    LaunchedEffect(state.monitors) {
        if (state.monitors.isNotEmpty()) {
            state.cancelGrabs()
            state.input.pointerControl.clear()
            val reconciled = state.workspace.reconcileMonitors(state.monitorSizes())
            val first = reconciled.monitorAt(0)
            val savedCenter =
                if (first != null && (first.viewCenterU != .5f || first.viewCenterV != .5f))
                    reconciled.layoutOrigin ?: first.pose
                else first?.pose
            val next =
                reconciled.copy(
                    layoutOrigin = reconciled.layoutOrigin ?: first?.pose,
                    desktopHome = reconciled.desktopHome ?: savedCenter,
                )
            if (next != state.workspace) {
                state.workspace = next
                state.store.save(next)
            }
        }
    }
}
