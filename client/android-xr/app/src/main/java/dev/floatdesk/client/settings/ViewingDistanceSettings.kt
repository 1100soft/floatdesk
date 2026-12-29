package dev.floatdesk.client.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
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
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import java.util.Locale
import kotlin.math.roundToInt

/** Viewing range controls in meters, with live preview and explicit persistence. */
@Composable
internal fun ViewingDistanceSettings(
    value: WorkspaceFile,
    onChange: (Float, Float, Boolean) -> Unit,
) {
    val layers = ViewLayers
    Text(
        "Floating objects sit between these distances; the desktop is farthest. Changes keep each object's apparent size.",
        color = Color(0xFFB8D9EA),
        fontSize = 13.sp,
    )
    DistanceControl("Closest", value.nearestDistanceM, layers.MinNearestM, layers.MaxNearestM) {
        nearest,
        persist ->
        onChange(nearest, value.farthestDistanceM, persist)
    }
    DistanceControl(
        "Farthest",
        value.farthestDistanceM,
        value.nearestDistanceM + layers.MinSpanM,
        layers.MaxFarthestM,
    ) { farthest, persist ->
        onChange(value.nearestDistanceM, farthest, persist)
    }
    Button(onClick = { onChange(layers.DefaultNearestM, layers.DefaultFarthestM, true) }) {
        Text("Reset to 0.90 – 1.20 m")
    }
}

/** A slider for one distance in meters. */
@Composable
private fun DistanceControl(
    label: String,
    meters: Float,
    minimum: Float,
    maximum: Float,
    onChange: (Float, Boolean) -> Unit,
) {
    var text by remember(meters) { mutableStateOf(String.format(Locale.ROOT, "%.2f", meters)) }
    Text(
        String.format(Locale.ROOT, "%s: %.2f m · %.2f–%.2f m", label, meters, minimum, maximum),
        color = Color.White,
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (maximum - minimum >= .01f)
            androidx.compose.material3.Slider(
                value = meters.coerceIn(minimum, maximum),
                onValueChange = { onChange((it * 100).roundToInt() / 100f, false) },
                onValueChangeFinished = { onChange(meters, true) },
                valueRange = minimum..maximum,
                modifier = Modifier.weight(1f),
            )
        else Spacer(Modifier.weight(1f))
        androidx.compose.material3.OutlinedTextField(
            text,
            { text = it },
            Modifier.width(96.dp),
            label = { Text("m") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        val parsed =
            text.toFloatOrNull()?.takeIf {
                it.isFinite() && it >= minimum - .0001f && it <= maximum + .0001f
            }
        Button(enabled = parsed != null, onClick = { parsed?.let { onChange(it, true) } }) {
            Text("Set")
        }
    }
}
