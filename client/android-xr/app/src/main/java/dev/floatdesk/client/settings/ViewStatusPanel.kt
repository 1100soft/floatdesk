package dev.floatdesk.client.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.desktop.placedPanel
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.workspace.Pose
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.isActive

/** A message 0.65 m in front of the viewer. It follows the head. */
@Composable
internal fun ViewStatusPanel(
    message: String,
    showProgress: Boolean,
    viewer: AtomicReference<Pose?>,
    unitsPerMeter: () -> Float,
    density: Density,
    pixelDensity: PixelDensity,
) {
    var head by remember(viewer) { mutableStateOf(viewer.get()) }
    LaunchedEffect(viewer) {
        while (isActive) withFrameNanos { head = viewer.get() }
    }
    val pose = head ?: return
    val units = unitsPerMeter()
    val center = pose.copy(position = transformPoint(pose, floatArrayOf(0f, 0f, -.65f * units)))
    SpatialPanel(modifier = placedPanel(center, .52f, .16f, density, pixelDensity, scale = units)) {
        Row(
            Modifier.fillMaxSize().background(Color(0xF0212630)).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            if (showProgress)
                CircularProgressIndicator(
                    Modifier.size(24.dp),
                    color = Color(0xFFFFC27A),
                    strokeWidth = 2.dp,
                )
            Text(message, color = Color.White, fontSize = 20.sp)
        }
    }
}
