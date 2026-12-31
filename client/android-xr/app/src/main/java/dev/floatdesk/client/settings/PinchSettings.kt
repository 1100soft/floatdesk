package dev.floatdesk.client.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

/** Fields for the pinch thresholds. They apply together and only while all are valid. */
@Composable
private fun PinchSettings(value: PinchThresholds, onApply: (PinchThresholds) -> Unit) {
    Text("Pinch thresholds", color = Color.White, fontSize = 18.sp)
    val leftIndex = remember(value) { mutableStateOf(value.leftIndexMm.toString()) }
    val rightIndex = remember(value) { mutableStateOf(value.rightIndexMm.toString()) }
    val leftMiddle = remember(value) { mutableStateOf(value.leftMiddleMm.toString()) }
    val rightMiddle = remember(value) { mutableStateOf(value.rightMiddleMm.toString()) }
    val leftRing = remember(value) { mutableStateOf(value.leftRingMm.toString()) }
    val rightRing = remember(value) { mutableStateOf(value.rightRingMm.toString()) }
    Text(
        "Contact distance (mm) · larger is easier, smaller is firmer",
        color = Color.White,
        fontSize = 13.sp,
    )
    ThresholdRow("index", leftIndex, rightIndex)
    ThresholdRow("middle", leftMiddle, rightMiddle)
    ThresholdRow("ring", leftRing, rightRing)
    val parsed =
        listOf(leftIndex, rightIndex, leftMiddle, rightMiddle, leftRing, rightRing).mapNotNull {
            it.value.toFloatOrNull()
        }
    val next =
        parsed
            .takeIf { it.size == 6 }
            ?.let { PinchThresholds(it[0], it[1], it[2], it[3], it[4], it[5]) }
            ?.takeIf { it.valid() }
    Button(enabled = next != null, onClick = { next?.let(onApply) }) {
        Text("Apply to all pinches")
    }
}

/** The contact distances of one [finger] on both hands. */
@Composable
private fun ThresholdRow(
    finger: String,
    left: MutableState<String>,
    right: MutableState<String>,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((name, text) in listOf("Left $finger" to left, "Right $finger" to right)) androidx
            .compose
            .material3
            .OutlinedTextField(
                text.value,
                { text.value = it },
                Modifier.weight(1f),
                label = { Text(name) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
    }
}
