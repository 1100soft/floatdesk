// The settings of the gestures that pan and zoom the view, and of the gaze check.
package dev.floatdesk.client.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.floatdesk.client.input.ViewGestureSettings
import java.util.Locale
import kotlin.math.roundToInt

/** Sensitivity and direction of pan and zoom, and how near to the gaze a pinch must aim. */
@Composable
internal fun PanZoomSettings(
    value: ViewGestureSettings,
    onChange: (ViewGestureSettings) -> Unit,
) {
    Text(
        "Pinch the desktop with your ring finger to drag it, and pull closer or push away to " +
            "zoom. This also works while Hand mouse is on. While it is off, an index pinch drags " +
            "and a middle pinch zooms. A quick ring or middle pinch returns to the normal view.",
        color = Color(0xFFB8D9EA),
        fontSize = 13.sp,
    )
    SettingSwitch("Pan and zoom with ring pinch", value.ringPinch) {
        onChange(value.copy(ringPinch = it))
    }
    SpeedSlider("Pan speed", value.panSpeed) { onChange(value.copy(panSpeed = it)) }
    SettingSwitch("Reverse pan direction", value.reversePan) {
        onChange(value.copy(reversePan = it))
    }
    SpeedSlider("Zoom speed", value.zoomSpeed) { onChange(value.copy(zoomSpeed = it)) }
    SettingSwitch("Push to zoom in, pull to zoom out", value.pushToZoomIn) {
        onChange(value.copy(pushToZoomIn = it))
    }
    SettingSwitch("Zoom with index pinch too", value.zoomWithIndex) {
        onChange(value.copy(zoomWithIndex = it))
    }
    if (value.zoomWithIndex)
        Text(
            "An index pinch then drags and zooms at the same time. For one without the other, " +
                "turn this off and zoom with the middle finger.",
            color = Color(0xFFB8D9EA),
            fontSize = 13.sp,
        )
    Text("Gaze check", color = Color.White, fontSize = 18.sp)
    Text(
        "Ignores pinches that aim far from where you look, also with Hand mouse. For the palm " +
            "menu, look at your palm to open it. When aiming is checked, only a hand that aims near " +
            "where you look moves the mouse cursor, magnifies windows and shows their menu marks.",
        color = Color(0xFFB8D9EA),
        fontSize = 13.sp,
    )
    SettingSwitch("Check gaze when a pinch starts", value.gazeCheck) {
        onChange(value.copy(gazeCheck = it))
    }
    SettingSwitch("Check gaze when the palm menu opens", value.gazeCheckPalm) {
        onChange(value.copy(gazeCheckPalm = it))
    }
    SettingSwitch("Check gaze when aiming", value.gazeCheckAim) {
        onChange(value.copy(gazeCheckAim = it))
    }
    if (value.gazeCheck || value.gazeCheckPalm || value.gazeCheckAim)
        SettingSlider(
            value.gazeCheckDegrees,
            ViewGestureSettings.GazeCheckRange,
            step = 1f,
            label = { "Allowed distance from gaze: ${it.roundToInt()}°" },
        ) {
            onChange(value.copy(gazeCheckDegrees = it))
        }
    Button(onClick = { onChange(ViewGestureSettings()) }) { Text("Reset to defaults") }
}

/** A speed as a multiple of the normal one, faster to the right. */
@Composable
private fun SpeedSlider(name: String, value: Float, onChange: (Float) -> Unit) {
    SettingSlider(
        value,
        ViewGestureSettings.SpeedRange,
        step = .05f,
        label = { String.format(Locale.ROOT, "%s: %.2f×", name, it) },
        onChange = onChange,
    )
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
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
private fun SettingSlider(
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
