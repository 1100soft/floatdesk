// The settings of the gestures that pan and zoom the view.
package dev.floatdesk.client.settings

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.floatdesk.client.input.ViewGestureSettings
import java.util.Locale

/** What each finger does to the desktop, and the speed and direction of both movements. */
@Composable
internal fun PanZoomSettings(
    value: ViewGestureSettings,
    onChange: (ViewGestureSettings) -> Unit,
) {
    SettingHeading("Pinches on the desktop")
    SettingChoice("Ring finger", "Off" to "Drag & zoom", value.ringPinch) {
        onChange(value.copy(ringPinch = it))
    }
    SettingNote("Works with Hand mouse on or off.")
    SettingChoice("Index finger", "Drag" to "Drag & zoom", value.zoomWithIndex) {
        onChange(value.copy(zoomWithIndex = it))
    }
    Text("Middle finger: zoom", color = Color.White)
    SettingNote(
        "Index and middle work only while Hand mouse is off. A quick middle or ring pinch returns " +
            "to the normal view."
    )
    SettingHeading("Dragging")
    SpeedSlider(value.panSpeed) { onChange(value.copy(panSpeed = it)) }
    SettingSwitch("Reverse direction", value.reversePan) { onChange(value.copy(reversePan = it)) }
    SettingHeading("Zooming")
    SpeedSlider(value.zoomSpeed) { onChange(value.copy(zoomSpeed = it)) }
    SettingSwitch("Push to zoom in, pull to zoom out", value.pushToZoomIn) {
        onChange(value.copy(pushToZoomIn = it))
    }
    Button(onClick = { onChange(value.withDefaultMovement()) }) { Text("Reset to defaults") }
}

/** A speed as a multiple of the normal one, faster to the right. */
@Composable
private fun SpeedSlider(value: Float, onChange: (Float) -> Unit) {
    SettingSlider(
        value,
        ViewGestureSettings.SpeedRange,
        step = .05f,
        label = { String.format(Locale.ROOT, "Speed: %.2f×", it) },
        onChange = onChange,
    )
}
