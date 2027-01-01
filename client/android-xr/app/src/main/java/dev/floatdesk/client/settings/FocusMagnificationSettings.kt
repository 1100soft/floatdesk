package dev.floatdesk.client.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.workspace.MaxMagnifiers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.canAddMagnifier

/** Focus and magnifier toggles, availability, and typing lock duration. */
@Composable
internal fun FocusMagnificationSettings(
    connection: DeskConnection,
    info: WorkspaceInfo?,
    quality: WorkspaceFile,
    onQuality: (WorkspaceFile) -> Unit,
    onAddFixed: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.Switch(
            checked = quality.gazeToFocus,
            enabled = info?.windowMagnify == true || quality.gazeToFocus,
            onCheckedChange = { onQuality(quality.copy(gazeToFocus = it)) },
        )
        Text("Gaze to magnify", color = Color.White)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.Switch(
            checked = quality.aimToMagnify,
            enabled = info?.windowMagnify == true || quality.aimToMagnify,
            onCheckedChange = { onQuality(quality.copy(aimToMagnify = it)) },
        )
        Text("Aim to magnify", color = Color.White)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.Switch(
            checked = quality.magnifyFocused,
            enabled = info?.windowMagnify == true || quality.magnifyFocused,
            onCheckedChange = { onQuality(quality.copy(magnifyFocused = it)) },
        )
        Text("Magnify focused window", color = Color.White)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.Switch(
            checked = quality.magnifyWindow,
            enabled = info?.windowMagnify == true || quality.magnifyWindow,
            onCheckedChange = { onQuality(quality.copy(magnifyWindow = it)) },
        )
        Text("Magnifier", color = Color.White)
    }

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Panels & system menu", color = Color.White)
        androidx.compose.material3.Switch(
            checked = quality.magnifySystemPanels,
            onCheckedChange = {
                onQuality(quality.copy(magnifySystemPanels = it))
            },
        )
    }
    if (quality.magnifyWindow)
        Button(onClick = onAddFixed, enabled = quality.canAddMagnifier()) {
            Text(
                if (quality.canAddMagnifier()) "Add magnifier"
                else "No more than $MaxMagnifiers magnifiers"
            )
        }
    if (quality.gazeToFocus && connection.gazeFocusError.value.isNotEmpty())
        Text(
            connection.gazeFocusError.value,
            color = Color(0xFFFFB4AB),
            fontSize = 12.sp,
        )
    var quiet by
        remember(quality.typingQuietMs) {
            mutableStateOf((quality.typingQuietMs / 1000f).toString())
        }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.OutlinedTextField(
            quiet,
            { quiet = it },
            Modifier.weight(1f),
            label = { Text("Typing focus lock (seconds)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        val seconds = quiet.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..10f }
        Button(
            enabled = seconds != null,
            onClick = {
                seconds?.let {
                    onQuality(quality.copy(typingQuietMs = (it * 1000).toLong()))
                }
            },
        ) {
            Text("Apply")
        }
    }
}
