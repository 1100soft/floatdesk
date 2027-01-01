package dev.floatdesk.client.desktop

import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.xr.compose.subspace.SpatialExternalSurface
import androidx.xr.compose.subspace.StereoMode
import androidx.xr.compose.subspace.SuperSamplingPattern
import androidx.xr.compose.subspace.draw.scale
import androidx.xr.compose.subspace.layout.pointerHoverIcon
import androidx.xr.runtime.Session
import androidx.xr.scenecore.SpatialPointerIcon
import dev.floatdesk.client.manipulation.TwoHandManipulation
import dev.floatdesk.client.pane.PaneCornerResize
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.monitorAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation

/**
 * One desktop: its native surface, its frame loop and its input.
 *
 * Compose owns the flat surface and its [placement]. [MonitorWarp] adds the curved canvas next to
 * it. The caller has to put this in a `key` with the source and pixel size of the desktop, so that
 * another desktop never takes over a surface. The function is part of its caller's recompose scope,
 * exactly as if it were written there.
 *
 * A [preview] of a zoom takes the place of the pose, and scales the surface instead of resizing it.
 */
@Composable
@NonRestartableComposable
internal fun DesktopMonitor(
    scope: DesktopScope,
    index: Int,
    placement: MonitorPlacement,
    preview: DesktopPreview?,
    session: Session?,
    grabs: MutableMap<Int, TwoHandManipulation>,
    controlsOpen: Boolean,
) {
    val hands = remember(index) { grabs.getOrPut(index) { TwoHandManipulation() } }
    val state = remember(index) { DesktopMonitorState(index) }
    val warp =
        remember(index, session) {
            MonitorWarp(
                "desktop:$index",
                detachOutput = { output -> scope.connection.detachSurface(index, output) },
                retireSurface = scope.connection::queueVideoRetirement,
            )
        }
    val handles = remember(index, session) { PaneCornerResize() }
    DisposableEffect(handles) {
        onDispose {
            handles.close()
            scope.pointerControl.nativeManipulation(index, false)
        }
    }
    LaunchedEffect(index, session) {
        val current = session ?: return@LaunchedEffect
        DesktopFrameLoop(scope, state, hands, warp, handles, current).run()
    }
    LaunchedEffect(hands.engaged, session) {
        val current = session ?: return@LaunchedEffect
        if (hands.engaged) showFrozen(scope, state, hands, warp, current, placement)
    }
    if (!controlsOpen)
        state.frozen?.let { frozen -> SideEffect { frozen.update(placement, warp.mesh) } }
    val inputPolicy = remember(index) { DesktopInputPolicy(scope, state, hands, warp) }
    // Debug SpatialPanels intercept the system rays. Keep the video as the only hit target.
    SpatialExternalSurface(
        stereoMode = StereoMode.Mono,
        superSamplingPattern = SuperSamplingPattern.None,
        modifier =
            placedPanel(
                    pose = preview?.pose ?: placement.pose,
                    widthM = placement.physicalWidthM,
                    heightM = placement.physicalHeightM,
                    density = scope.density,
                    pixelDensity = scope.pixelDensity,
                )
                // Always present: Compose does not restore the scale when the modifier goes away.
                .scale(preview?.scale ?: 1f)
                .pointerHoverIcon(SpatialPointerIcon.NONE),
    ) {
        onSurfaceCreated { surface ->
            if (session != null)
                attachDesktop(scope, state, warp, session, surface, placement, inputPolicy)
        }
        onSurfaceDestroyed { releaseDesktop(scope, state, hands, warp, handles) }
    }
}

/**
 * Replace the video by a still image until the calling effect is cancelled, which happens when the
 * grab ends. The image follows the hands without waiting for the decoder.
 */
private suspend fun showFrozen(
    scope: DesktopScope,
    state: DesktopMonitorState,
    hands: TwoHandManipulation,
    warp: MonitorWarp,
    session: Session,
    placement: MonitorPlacement,
) {
    val surface = state.surface.get() ?: return
    var frozen: FrozenMonitor? = null
    try {
        if (!RenderPolicy.CustomMeshes) return
        frozen =
            FrozenMonitor.create(
                session,
                surface,
                placement.pixelWidth,
                placement.pixelHeight,
                hands.frozenMesh,
                dynamic = scope.workspace.value.sphericalWarp,
                submitModel = scope.connection::tryAuxiliaryModelUpdate,
                retire = scope.connection::queueVideoRetirement,
            )
        // The hands have moved on while the image was made.
        val latest = scope.workspace.value.monitorAt(state.index) ?: return
        frozen.update(latest, warp.mesh)
        state.frozen = frozen
        Log.i("Floatdesk", "frozen native monitor active index=${state.index}")
        awaitCancellation()
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        Log.e("Floatdesk", "Could not freeze monitor for manipulation", failure)
    } finally {
        state.frozen = null
        frozen?.close()
    }
}

/** Take over the flat [surface] that Compose has created, and let the decoder draw on it. */
private fun attachDesktop(
    scope: DesktopScope,
    state: DesktopMonitorState,
    warp: MonitorWarp,
    session: Session,
    surface: Surface,
    placement: MonitorPlacement,
    inputPolicy: DesktopInputPolicy,
) {
    val index = state.index
    scope.submittedSurfaces.withdrawDesktop(index, warp)
    detachOutput(scope, state, warp)
    val display =
        warp.attach(
            session,
            surface,
            scope.workspace.value.monitorAt(index) ?: placement,
            scope.pixelDensity,
            inputPolicy::onInputEvent,
            onHover = { side, point, flat, width, height ->
                scope.pointerControl.hover(
                    index,
                    side,
                    point,
                    flat,
                    width,
                    height,
                    SystemClock.uptimeMillis(),
                )
            },
            onHandRay = { side, ray, press ->
                scope.handTracking.rays.update(side, ray, press, SystemClock.uptimeMillis())
            },
            forwardGaze = { scope.workspace.value.layoutModeActive },
            hideHandMarker = { scope.connection.cursorLocation?.key == "desktop" },
        )
    warp.coordinateParent?.let(scope.onDeskRoot)
    state.surface.set(display)
    warp.setVisible(!scope.controlsOpen.value)
    scope.connection.attachSurface(index, display)
}

/** Compose has destroyed the flat surface: end every edit and release what depends on it. */
private fun releaseDesktop(
    scope: DesktopScope,
    state: DesktopMonitorState,
    hands: TwoHandManipulation,
    warp: MonitorWarp,
    handles: PaneCornerResize,
) {
    scope.submittedSurfaces.withdrawDesktop(state.index, warp)
    handles.cancel()
    state.moving = false
    state.resizing = false
    state.clearDrag()
    state.geometryPending = false
    scope.onManipulate(false)
    detachOutput(scope, state, warp)
    hands.cancel()
    warp.close()
    scope.pointerControl.clearMonitor(state.index)
}

/** Stop the decoder before its surface goes away. */
private fun detachOutput(scope: DesktopScope, state: DesktopMonitorState, warp: MonitorWarp) {
    val previous = state.surface.getAndSet(null) ?: return
    scope.connection.detachSurface(state.index, previous)
    warp.noteOutputDetached(previous)
}
