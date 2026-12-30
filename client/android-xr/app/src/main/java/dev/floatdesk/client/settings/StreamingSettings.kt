package dev.floatdesk.client.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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
import dev.floatdesk.client.workspace.WorkspaceFile
import java.util.Locale
import kotlin.math.roundToInt

/** Streaming quality, sound and diagnostics controls. */
@Composable
internal fun StreamingSettingsPage(
    quality: WorkspaceFile,
    onQuality: (WorkspaceFile) -> Unit,
    viewDebug: Boolean,
    onViewDebug: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.Switch(
            checked = viewDebug,
            onCheckedChange = onViewDebug,
        )
        Text("Show diagnostics", color = Color.White)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.Switch(
            checked = quality.desktopAudio,
            onCheckedChange = { onQuality(quality.copy(desktopAudio = it)) },
        )
        Text("Play desktop sound", color = Color.White)
    }
    StreamingSettings(quality, onQuality)
}

/** Encoder effort, bit rate, sharpening and the switch for live resources. */
@Composable
private fun StreamingSettings(
    value: WorkspaceFile,
    onApply: (WorkspaceFile) -> Unit,
) {
    Text("Encoder effort", color = Color.White, fontSize = 18.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Fast", "Balanced", "Quality").forEachIndexed { i, label ->
            Button(onClick = { onApply(value.copy(encoderQuality = i)) }) {
                Text(if (value.encoderQuality == i) "✓ $label" else label)
            }
        }
    }
    var rate by remember(value.encoderMbps) { mutableStateOf(value.encoderMbps.toString()) }
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.OutlinedTextField(
            rate,
            { rate = it },
            Modifier.weight(1f),
            label = { Text("Bitrate (Mbps) · 0 = host default") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        val parsed = rate.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..200f }
        Button(
            enabled = parsed != null,
            onClick = { parsed?.let { onApply(value.copy(encoderMbps = it)) } },
        ) {
            Text("Apply")
        }
    }
    var sharp by remember(value.sharpening) { mutableStateOf(value.sharpening) }
    Text(String.format(Locale.ROOT, "Sharpening %.2f", sharp), color = Color.White)
    androidx.compose.material3.Slider(
        value = sharp,
        onValueChange = { sharp = (it * 20).roundToInt() / 20f },
        onValueChangeFinished = { onApply(value.copy(sharpening = sharp)) },
        valueRange = 0f..1.5f,
        steps = 29,
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.Switch(
            checked = value.showResources,
            onCheckedChange = { onApply(value.copy(showResources = it)) },
        )
        Text("Live resources", color = Color.White)
    }
}
