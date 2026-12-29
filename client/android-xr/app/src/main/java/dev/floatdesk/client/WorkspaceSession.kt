package dev.floatdesk.client

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.xr.runtime.Config
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.scene
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.surface.liveOrNull
import java.util.function.Consumer
import kotlinx.coroutines.delay

/** Whether the XR session runs, and whether the app may show panels and 3D content. */
internal data class WorkspaceSessionState(val resumed: Boolean, val spatialUiAvailable: Boolean)

/** Observe the XR session independently of activity and device wake state. */
@Composable
internal fun observeWorkspaceSession(
    session: Session?,
    activityResumed: Boolean,
    deviceInteractive: Boolean,
    onSession: (Session?) -> Unit,
    onPauseOrStop: () -> Unit,
): WorkspaceSessionState {
    val executor = LocalContext.current.mainExecutor
    val save by rememberUpdatedState(onPauseOrStop)
    var resumed by remember(session) { mutableStateOf(false) }
    var spatialUiAvailable by remember(session) { mutableStateOf(false) }
    val required = remember {
        setOf(SpatialCapability.SPATIAL_UI, SpatialCapability.SPATIAL_3D_CONTENT)
    }
    DisposableEffect(session) {
        onSession(session)
        val lifecycle = session?.lifecycleOwner?.lifecycle
        resumed = lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
        spatialUiAvailable = session?.scene?.spatialCapabilities?.containsAll(required) == true
        WakeTrace.record(
            "session observed present=${session!=null} resumed=$resumed spatial=$spatialUiAvailable"
        )
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) save()
            resumed = lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
        }
        val capabilities =
            Consumer<Set<SpatialCapability>> { spatialUiAvailable = it.containsAll(required) }
        lifecycle?.addObserver(observer)
        session?.scene?.addSpatialCapabilitiesChangedListener(executor, capabilities)
        onDispose {
            lifecycle?.removeObserver(observer)
            session?.scene?.removeSpatialCapabilitiesChangedListener(capabilities)
            onSession(null)
        }
    }
    // Lifecycle and capability listeners may lag or be missed during a long standby.
    // Reconcile only while the Activity is in the foreground and the device is awake.
    LaunchedEffect(session, activityResumed, deviceInteractive, resumed, spatialUiAvailable) {
        val current = session ?: return@LaunchedEffect
        if (!activityResumed || !deviceInteractive) return@LaunchedEffect
        while (true) {
            val lifecycleReady =
                current.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            val available = runCatching {
                current.scene.spatialCapabilities.containsAll(required)
            }
                .getOrNull()
            if (resumed != lifecycleReady || available != null && spatialUiAvailable != available)
                WakeTrace.record(
                    "reconciled XR readiness resumed=$lifecycleReady spatial=$available"
                )
            resumed = lifecycleReady
            if (available != null) spatialUiAvailable = available
            if (lifecycleReady && available == true) break
            delay(1000)
        }
    }
    return WorkspaceSessionState(resumed, spatialUiAvailable)
}

/** Coordinate XR readiness, Full Space recovery and reuse of an attached workspace root. */
@Composable
internal fun CoordinateWorkspaceWake(
    session: Session?,
    deviceInteractive: Boolean,
    activityResumed: Boolean,
    xrResumed: Boolean,
    spatialUiAvailable: Boolean,
    connection: DeskConnection,
    sceneActive: () -> Boolean,
    onSuspended: () -> Unit,
    onSceneActive: (Boolean) -> Unit,
    generation: () -> Int,
    desktopRoot: () -> Entity?,
    onDetachedRoot: () -> Unit,
) {
    LaunchedEffect(deviceInteractive, activityResumed, xrResumed) {
        if (!deviceInteractive || !activityResumed || !xrResumed) onSuspended()
    }
    LaunchedEffect(deviceInteractive, activityResumed, xrResumed, spatialUiAvailable) {
        val ready = deviceInteractive && activityResumed && xrResumed && spatialUiAvailable
        if (ready) delay(350) // Full Space capabilities can briefly flap during transition.
        WakeTrace.record(
            "ready=$ready interactive=$deviceInteractive activity_resumed=$activityResumed xr_resumed=$xrResumed spatial_available=$spatialUiAvailable"
        )
        onSceneActive(ready)
        connection.setRenderingActive(ready)
    }
    LaunchedEffect(session, deviceInteractive, activityResumed, spatialUiAvailable) {
        val current = session ?: return@LaunchedEffect
        if (!deviceInteractive || !activityResumed) return@LaunchedEffect
        // A resumed session can still be showing the Home Space panel.
        var attempts = 0
        while (!sceneActive() || !spatialUiAvailable) {
            if (attempts++ % 5 == 0) WakeTrace.record("request Full Space attempt=$attempts")
            runCatching { current.scene.requestFullSpace() }
                .onFailure { Log.w("Floatdesk", "Full-space recovery request failed", it) }
            delay(1000)
        }
    }
    LaunchedEffect(session, sceneActive()) {
        val current = session ?: return@LaunchedEffect
        if (!sceneActive()) return@LaunchedEffect
        Log.i("Floatdesk", "scene recovery generation=${generation()}")
        WakeTrace.record("scene recovery generation=${generation()}")
        connection.recoverRenderingOutputs()
        val hands = runCatching {
            current.configure(
                Config.Builder(current.config).setHandTracking(HandTrackingMode.BOTH).build()
            )
        }
        val head = runCatching {
            current.configure(
                Config.Builder(current.config).setDeviceTracking(DeviceTrackingMode.SPATIAL).build()
            )
        }
        Log.i("Floatdesk", "tracking activation hands=$hands head=$head")
        // Preserve native parents and materials when the original root survives.
        delay(2500)
        val root = desktopRoot().liveOrNull()
        val attached = root != null && runCatching { root.getScale(Space.ACTIVITY) }.isSuccess
        WakeTrace.record("scene recovery root_attached=$attached generation=${generation()}")
        if (!attached) {
            onDetachedRoot()
            Log.w(
                "Floatdesk",
                "Rebuilding detached XR workspace after wake generation=${generation()}",
            )
            connection.recoverRenderingOutputs()
        }
    }
}
