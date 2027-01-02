// The settings of the gaze check, which covers more than the gestures it is stored with.
package dev.floatdesk.client.settings

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.floatdesk.client.input.ViewGestureSettings
import kotlin.math.roundToInt

/** What a hand may do only near the gaze, and how near that is. */
@Composable
internal fun GazeCheckSettings(
    value: ViewGestureSettings,
    onChange: (ViewGestureSettings) -> Unit,
) {
    SettingNote("A hand that aims far from where you look is ignored for whatever is on here.")
    SettingSwitch("Pinches", value.gazeCheck) { onChange(value.copy(gazeCheck = it)) }
    SettingNote("Starting a click, drag, scroll or zoom.")
    SettingSwitch("Aiming", value.gazeCheckAim) { onChange(value.copy(gazeCheckAim = it)) }
    SettingNote("Moving the mouse cursor, Aim to magnify and the window menu marks.")
    SettingSwitch("Palm menu", value.gazeCheckPalm) { onChange(value.copy(gazeCheckPalm = it)) }
    SettingNote("Opens only while you look near your palm.")
    SettingSwitch("Fist", value.gazeCheckFist) { onChange(value.copy(gazeCheckFist = it)) }
    SettingNote("Follow starts only while you look near your fist.")
    if (value.run { gazeCheck || gazeCheckAim || gazeCheckPalm || gazeCheckFist })
        SettingSlider(
            value.gazeCheckDegrees,
            ViewGestureSettings.GazeCheckRange,
            step = 1f,
            label = { "Allowed distance from gaze: ${it.roundToInt()}°" },
        ) {
            onChange(value.copy(gazeCheckDegrees = it))
        }
    Button(onClick = { onChange(value.withDefaultGazeCheck()) }) { Text("Reset to defaults") }
}
