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
import dev.floatdesk.client.input.PinchThresholds
import dev.floatdesk.client.workspace.WorkspaceFile

/** Mouse scrolling direction and shared pinch thresholds in millimeters. */
@Composable
internal fun PinchSettingsPage(
    quality: WorkspaceFile,
    onQuality: (WorkspaceFile) -> Unit,
    pinches: PinchThresholds,
    onPinches: (PinchThresholds) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.Switch(
            checked = quality.reverseHandScroll,
            onCheckedChange = {
                onQuality(quality.copy(reverseHandScroll = it))
            },
        )
        Text("Reverse hand scrolling", color = Color.White)
    }
    PinchSettings(pinches, onPinches)
}

/** Fields for the four pinch thresholds. They apply together and only while all are valid. */
@Composable
private fun PinchSettings(value: PinchThresholds, onApply: (PinchThresholds) -> Unit) {
    Text("Pinch thresholds", color = Color.White, fontSize = 18.sp)
    var leftIndex by remember(value) { mutableStateOf(value.leftIndexMm.toString()) }
    var rightIndex by remember(value) { mutableStateOf(value.rightIndexMm.toString()) }
    var leftMiddle by remember(value) { mutableStateOf(value.leftMiddleMm.toString()) }
    var rightMiddle by remember(value) { mutableStateOf(value.rightMiddleMm.toString()) }
    Text(
        "Contact distance (mm) · larger is easier, smaller is firmer",
        color = Color.White,
        fontSize = 13.sp,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        androidx.compose.material3.OutlinedTextField(
            leftIndex,
            { leftIndex = it },
            Modifier.weight(1f),
            label = { Text("Left index") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        androidx.compose.material3.OutlinedTextField(
            rightIndex,
            { rightIndex = it },
            Modifier.weight(1f),
            label = { Text("Right index") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        androidx.compose.material3.OutlinedTextField(
            leftMiddle,
            { leftMiddle = it },
            Modifier.weight(1f),
            label = { Text("Left middle") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        androidx.compose.material3.OutlinedTextField(
            rightMiddle,
            { rightMiddle = it },
            Modifier.weight(1f),
            label = { Text("Right middle") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
    }
    val parsed = listOf(leftIndex, rightIndex, leftMiddle, rightMiddle).map { it.toFloatOrNull() }
    val next =
        if (parsed.all { it != null })
            PinchThresholds(parsed[0]!!, parsed[1]!!, parsed[2]!!, parsed[3]!!).takeIf {
                it.valid()
            }
        else null
    Button(enabled = next != null, onClick = { next?.let(onApply) }) {
        Text("Apply to mouse, focus and grab")
    }
}
