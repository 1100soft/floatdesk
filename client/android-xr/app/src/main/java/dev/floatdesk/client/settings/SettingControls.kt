// The headings, notes, switches, choices and sliders that the gesture settings are made of.
package dev.floatdesk.client.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** The title of a group of settings. */
@Composable
internal fun SettingHeading(text: String) = Text(text, color = Color.White, fontSize = 18.sp)

/** An explanation in small print. */
@Composable
internal fun SettingNote(text: String) = Text(text, color = Color(0xFFB8D9EA), fontSize = 13.sp)

/** One of two [options] for [label], the second when [second] is set. */
@Composable
internal fun SettingChoice(
    label: String,
    options: Pair<String, String>,
    second: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color.White, modifier = Modifier.weight(1f))
        Button(onClick = { onChange(false) }) {
            Text(if (second) options.first else "✓ ${options.first}")
        }
        Button(onClick = { onChange(true) }) {
            Text(if (second) "✓ ${options.second}" else options.second)
        }
    }
}

@Composable
internal fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Switch(checked = checked, onCheckedChange = onChange)
        Text(label, color = Color.White)
    }
}

/** A slider that applies its value when it is let go, because every change is saved. */
@Composable
internal fun SettingSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    label: (Float) -> String,
    onChange: (Float) -> Unit,
) {
    var shown by remember(value) { mutableFloatStateOf(value) }
    Text(label(shown), color = Color.White)
    Slider(
        value = shown,
        onValueChange = {
            shown = ((it / step).roundToInt() * step).coerceIn(range.start, range.endInclusive)
        },
        onValueChangeFinished = { onChange(shown) },
        valueRange = range,
    )
}
