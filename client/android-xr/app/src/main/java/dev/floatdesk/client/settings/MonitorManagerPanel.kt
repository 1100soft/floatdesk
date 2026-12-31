package dev.floatdesk.client.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.floatdesk.client.input.PinchThresholds
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.workspace.WorkspaceFile

/** Owns settings navigation, fixed controls and the scroll container for settings pages. */
@Composable
internal fun MonitorManagerPanel(
    connection: DeskConnection,
    spacing: Float,
    onSpacing: (Float) -> Unit,
    onSpacingFinished: () -> Unit,
    onClose: () -> Unit,
    pinches: PinchThresholds,
    onPinches: (PinchThresholds) -> Unit,
    viewDebug: Boolean,
    onViewDebug: (Boolean) -> Unit,
    quality: WorkspaceFile,
    onQuality: (WorkspaceFile) -> Unit,
    onPage: (String) -> Unit = {},
    onAddFixed: () -> Unit = {},
    onViewingDistances: (Float, Float, Boolean) -> Unit = { _, _, _ -> },
) {
    val info by connection.workspaceInfo
    var section by remember { mutableStateOf("Settings") }
    androidx.compose.runtime.SideEffect { onPage(section) }
    androidx.compose.runtime.LaunchedEffect(section) {
        if (section == "Workspace") connection.requestDisplays()
    }
    MaterialTheme(colorScheme = darkColorScheme()) {
        Column(
            Modifier.fillMaxSize().background(Color(0xF01C2430)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (section != "Settings")
                    Button(onClick = { section = "Settings" }) { Text("‹ Back") }
                Text(section, color = Color.White, fontSize = 22.sp, modifier = Modifier.weight(1f))
                IconButton(
                    onClick = onClose,
                    modifier =
                        Modifier.background(
                                MaterialTheme.colorScheme.surfaceContainerHighest,
                                CircleShape,
                            )
                            .semantics { contentDescription = "Close workspace" },
                ) {
                    Text("×", fontSize = 30.sp)
                }
            }
            if (section == "Workspace") {
                WorkspaceSettingsPanel(
                    connection,
                    spacing,
                    onSpacing,
                    onSpacingFinished,
                    quality.showResources,
                )
            } else {
                if (section == "Focus & magnification")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Connected mouse spaces", color = Color.White)
                        androidx.compose.material3.Switch(
                            enabled = RenderPolicy.CursorTopology,
                            checked = quality.cursorRemap,
                            onCheckedChange = { onQuality(quality.copy(cursorRemap = it)) },
                        )
                    }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (section == "Settings") {
                        listOf(
                                "Workspace",
                                "Focus & magnification",
                                "Viewing distance",
                                "Streaming",
                                "Pinches",
                                "Pan & zoom",
                                "Gaze check",
                                "Connection",
                                "Virtual screen setup",
                            )
                            .forEach { label ->
                                Button(
                                    onClick = { section = label },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(label)
                                }
                            }
                    }
                    if (section == "Focus & magnification")
                        FocusMagnificationSettings(connection, info, quality, onQuality, onAddFixed)
                    if (section == "Streaming")
                        StreamingSettingsPage(quality, onQuality, viewDebug, onViewDebug)
                    if (section == "Connection") ConnectionSettings(quality, onQuality)
                    if (section == "Viewing distance")
                        ViewingDistanceSettings(quality, onViewingDistances)
                    if (section == "Pinches")
                        PinchSettingsPage(quality, onQuality, pinches, onPinches)
                    if (section == "Pan & zoom")
                        PanZoomSettings(quality.viewGestures) {
                            onQuality(quality.copy(viewGestures = it))
                        }
                    if (section == "Gaze check")
                        GazeCheckSettings(quality.viewGestures) {
                            onQuality(quality.copy(viewGestures = it))
                        }
                    if (section == "Virtual screen setup") VirtualScreenSetupSettings()
                }
            }
        }
    }
}
