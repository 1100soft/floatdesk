package dev.floatdesk.client.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.floatdesk.client.input.PinchThresholds
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.normalizeWakeMac
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import java.util.Locale
import kotlin.math.roundToInt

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
                    if (section == "Focus & magnification") {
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
                            Button(onClick = onAddFixed) { Text("Add magnifier") }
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
                                keyboardOptions =
                                    KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            )
                            val seconds =
                                quiet.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..10f }
                            Button(
                                enabled = seconds != null,
                                onClick = {
                                    seconds?.let {
                                        onQuality(
                                            quality.copy(typingQuietMs = (it * 1000).toLong())
                                        )
                                    }
                                },
                            ) {
                                Text("Apply")
                            }
                        }
                    }
                    if (section == "Streaming") {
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
                        StreamingSettings(quality, onQuality)
                    }
                    if (section == "Connection") {
                        var address by remember(quality.wakeMac) { mutableStateOf(quality.wakeMac) }
                        androidx.compose.material3.OutlinedTextField(
                            address,
                            { address = it },
                            Modifier.fillMaxWidth(),
                            label = { Text("Wake on LAN MAC address") },
                            singleLine = true,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val mac = normalizeWakeMac(address)
                            Button(
                                enabled = mac != null && mac != quality.wakeMac,
                                onClick = { mac?.let { onQuality(quality.copy(wakeMac = it)) } },
                            ) {
                                Text("Save")
                            }
                            Button(
                                enabled = quality.wakeMac.isNotEmpty(),
                                onClick = { onQuality(quality.copy(wakeMac = "")) },
                            ) {
                                Text("Disable")
                            }
                        }
                    }
                    if (section == "Viewing distance")
                        ViewingDistanceSettings(quality, onViewingDistances)
                    if (section == "Pinches") {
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
                    if (section == "Virtual screen setup") {
                        Text("Virtual screen setup", color = Color.White, fontSize = 18.sp)
                        Text(
                            "On the computer, run: python3 scripts/virtual-display-setup.py --check\nIf no pool is available, use --write-bundle to prepare installation files. A compatible VKMS configfs kernel, administrator setup and a graphical-session restart are required. Existing pools are reused; Floatdesk never rebuilds kernel topology during use.",
                            color = Color(0xFFB8D9EA),
                            fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewingDistanceSettings(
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
