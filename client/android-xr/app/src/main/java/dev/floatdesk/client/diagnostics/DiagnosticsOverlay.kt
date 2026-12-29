package dev.floatdesk.client.diagnostics

import android.graphics.Canvas
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.xr.compose.subspace.draw.scale
import androidx.xr.compose.subspace.layout.pointerHoverIcon
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.scene
import dev.floatdesk.client.desktop.placedPanel
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.workspace.ViewLayers
import kotlinx.coroutines.isActive

/** One foreground UI group. Child surfaces stay outside the central aiming area. */
@androidx.compose.runtime.Composable
internal fun DiagnosticsPanel(
    connection: DeskConnection,
    viewer: java.util.concurrent.atomic.AtomicReference<dev.floatdesk.client.workspace.Pose?>,
    units: () -> Float,
    angles: () -> FloatArray,
    resources: Boolean,
    qualityDebug: Boolean,
    spherical: Boolean,
    layoutMap: Boolean,
) {
    if (!qualityDebug && !layoutMap) return
    val thermalPaused by connection.thermalPaused
    if (thermalPaused) return
    val session = androidx.xr.compose.platform.LocalSession.current ?: return
    val density = androidx.compose.ui.platform.LocalDensity.current
    val pixelDensity = session.scene.virtualPixelDensity
    var head by
        androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(viewer.get()) }
    var snapshot by
        androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf(connection.diagnosticSnapshot())
        }
    var stamp by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(connection, viewer) {
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            androidx.compose.runtime.withFrameNanos {
                head = viewer.get()
                val now = SystemClock.uptimeMillis()
                if (now - stamp >= if (connection.limitOptionalRendering) 1000 else 500) {
                    snapshot = connection.diagnosticSnapshot()
                    stamp = now
                }
            }
        }
    }
    val pose = head ?: return
    val fov = angles()
    val h = kotlin.math.round(fov[0] * 100f) / 100f
    val v = kotlin.math.round(fov[1] * 100f) / 100f
    val patches =
        androidx.compose.runtime.remember(h, v, spherical, ViewLayers.DiagnosticsDistanceM) {
            hudForegroundPatches(h, v, ViewLayers.DiagnosticsDistanceM, spherical)
        }
    val state =
        androidx.compose.runtime.remember(snapshot, resources, qualityDebug) {
            snapshot.copy(
                state = snapshot.state.copy(showOverlay = qualityDebug, showResources = resources)
            )
        }
    val unit = units().takeIf { it.isFinite() && it > 0f } ?: 1f
    // Only this parent follows the head. Text refreshes never update individual block poses.
    androidx.xr.compose.subspace.SpatialBox(
        modifier = placedPanel(pose, unit, unit, density, pixelDensity)
    ) {
        for ((index, patch) in patches.withIndex()) {
            if (!qualityDebug && index != 3 || qualityDebug && index < 2 && !resources) continue
            androidx.compose.runtime.key(index) {
                val texture = androidx.compose.runtime.remember { HudGlyphTexture() }
                androidx.compose.runtime.DisposableEffect(texture) { onDispose { texture.close() } }
                val q =
                    androidx.xr.runtime.math.Quaternion.fromLookTowards(
                        Vector3(patch.normal[0], patch.normal[1], patch.normal[2]),
                        Vector3(patch.up[0], patch.up[1], patch.up[2]),
                    )
                val local =
                    dev.floatdesk.client.workspace.Pose(
                        FloatArray(3) { patch.position[it] * unit },
                        floatArrayOf(q.x, q.y, q.z, q.w),
                    )
                // The text source is 800 × 400. Allocating a larger backing panel adds no detail.
                val supersample =
                    minOf(
                            6f,
                            800f / pixelDensity.convertMetersToPixels(patch.width * unit),
                            400f / pixelDensity.convertMetersToPixels(patch.height * unit),
                        )
                        .coerceAtLeast(1f)
                androidx.xr.compose.subspace.SpatialPanel(
                    modifier =
                        placedPanel(
                                local,
                                patch.width * unit * supersample,
                                patch.height * unit * supersample,
                                density,
                                pixelDensity,
                            )
                            .scale(1f / supersample)
                            .pointerHoverIcon(androidx.xr.scenecore.SpatialPointerIcon.NONE),
                    shape =
                        androidx.xr.compose.subspace.layout.SpatialRoundedCornerShape(
                            androidx.compose.foundation.shape.CornerSize(
                                androidx.compose.ui.unit.Dp(0f)
                            )
                        ),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        androidx.compose.foundation.Canvas(
                            androidx.compose.ui.Modifier.fillMaxSize().pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent().changes.forEach { it.consume() }
                                    }
                                }
                            }
                        ) {
                            drawIntoCanvas { target ->
                                val c = target.nativeCanvas
                                val saved = c.save()
                                c.scale(size.width / 800f, size.height / 400f)
                                texture.topology =
                                    if (layoutMap)
                                        connection.layoutMapDebug + connection.layoutMapProposal
                                    else connection.cursorMapDebug
                                texture.draw(
                                    c,
                                    state,
                                    connection.presentation().rects,
                                    stamp,
                                    index,
                                    patch.columns,
                                    patch.rows,
                                    patch.vertices,
                                    !qualityDebug || layoutMap && index == 3,
                                )
                                c.restoreToCount(saved)
                            }
                        }
                    }
                }
            }
        }
    }
}
