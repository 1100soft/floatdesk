package dev.floatdesk.client.settings

import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.floatdesk.client.net.DeskConnection
import java.util.Locale
import kotlin.math.roundToInt

/** The workspace editor and its controls share one page and one connector order. */
@Composable
internal fun ColumnScope.WorkspaceSettingsPanel(
    connection: DeskConnection,
    spacing: Float,
    onSpacing: (Float) -> Unit,
    onSpacingFinished: () -> Unit,
    showResources: Boolean,
) {
    val monitors by connection.monitors
    val state by connection.displayState
    val busy by connection.displayBusy
    val info by connection.workspaceInfo
    val screens = info?.screens
    val sizes = screens?.map { it.width to it.height } ?: state.screens
    val positions = screens?.map { it.x to it.y } ?: state.positions
    val available = info?.available ?: state.available
    val names =
        sizes.indices.map {
            screens?.getOrNull(it)?.name ?: state.names.getOrNull(it) ?: "Screen ${it+1}"
        }
    fun role(index: Int) = screens?.getOrNull(index)?.role ?: state.roles.getOrNull(index)
    val removable =
        sizes.indices.map { index ->
            val output = screens?.getOrNull(index)
            val named = output != null || state.names.getOrNull(index) != null
            named &&
                (if (output != null) output.managed || output.role == 1
                else role(index) == 1 || (state.owned and (1 shl index)) != 0)
        }
    var selectedName by remember { mutableStateOf<String?>(null) }
    val index =
        names.indexOf(selectedName).takeIf { it >= 0 }
            ?: sizes.indices.firstOrNull { role(it) == 1 }
            ?: 0
    val name = names.getOrNull(index)
    val output = screens?.getOrNull(index)
    LaunchedEffect(names, sizes, positions, state.requestId) {
        Log.i(
            "Floatdesk",
            "workspace picker rows=$names sizes=$sizes positions=$positions monitor_status=${state.names} status_sizes=${state.screens} status_positions=${state.positions} request=${state.requestId}",
        )
    }
    Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ScreenArrangementEditor(
            sizes,
            positions,
            names,
            removable,
            busy,
            screens?.indexOfFirst { it.primary }?.coerceAtLeast(0)
                ?: if (state.primary == 0) 0 else Integer.numberOfTrailingZeros(state.primary),
            info?.limits ?: (32767 to 32767),
            selectedName = name,
            onSelect = { selectedName = it },
            onRemove = connection::requestRemoveDisplay,
            onApply = connection::requestArrangement,
            modifier = Modifier.fillMaxWidth().weight(1f),
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                if (busy) "Updating screens…" else "${sizes.size} screens · $available available",
                color = Color.White,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            Button(
                enabled = !busy && available > 0,
                onClick = { connection.requestDisplays(1) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text("Add")
            }
            OutlinedButton(
                enabled = !busy,
                onClick = { connection.requestDisplays() },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text("Refresh")
            }
            OutlinedButton(
                enabled = !busy && info != null,
                onClick = {
                    connection.requestDisplays(if (info?.virtualScreensDisabled == true) 7 else 6)
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    if (info?.virtualScreensDisabled == true) "Restore virtual"
                    else "Disable virtual"
                )
            }
        }
        if (name != null) {
            // Every connector remains visible, even if the selected screen is covered in the
            // arrangement.
            names.indices.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.forEach { i ->
                        val kind =
                            when (role(i)) {
                                3 -> "Built-in"
                                2 -> "Physical"
                                1 -> "Virtual"
                                else -> "Display"
                            }
                        OutlinedButton(
                            onClick = { selectedName = names[i] },
                            modifier = Modifier.weight(1f),
                            colors =
                                if (index == i)
                                    ButtonDefaults.outlinedButtonColors(
                                        containerColor =
                                            MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor =
                                            MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                else ButtonDefaults.outlinedButtonColors(),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "${i+1} · ${names[i]}",
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(kind, fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            val current = sizes[index]
            if (removable[index])
                key(name) {
                    WorkspaceResolutionControls(
                        current,
                        output?.modes.orEmpty(),
                        !busy,
                        onChoose = { (w, h) -> connection.requestDisplays(3, index, w, h) },
                        onRemove = { connection.requestRemoveDisplay(name) },
                    )
                }
            else
                Text(
                    "${current.first} × ${current.second} · Physical display",
                    color = Color.White,
                    fontSize = 13.sp,
                )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    String.format(Locale.ROOT, "Spacing %.1f%%", spacing * 100),
                    color = Color.White,
                    fontSize = 13.sp,
                )
                Slider(
                    value = spacing,
                    onValueChange = { onSpacing((it * 1000).roundToInt() / 1000f) },
                    onValueChangeFinished = onSpacingFinished,
                    valueRange = 0f..0.15f,
                    steps = 149,
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                )
                output?.refreshHz?.let { hz ->
                    Text(
                        String.format(Locale.ROOT, "%.3f Hz", hz),
                        color = Color(0xFFB8D9EA),
                        fontSize = 12.sp,
                    )
                }
            }
        }
        val pixels = sizes.sumOf { it.first.toLong() * it.second }
        val sourceWidth =
            if (sizes.isEmpty()) 0
            else
                sizes.indices.maxOf { positions[it].first + sizes[it].first } -
                    positions.minOf { it.first }
        val sourceHeight =
            if (sizes.isEmpty()) 0
            else
                sizes.indices.maxOf { positions[it].second + sizes[it].second } -
                    positions.minOf { it.second }
        val capturePixels = sourceWidth.toLong() * sourceHeight
        val stream = monitors.firstOrNull()
        val streamText =
            stream
                ?.let {
                    " · Stream ${it.width} × ${it.height} (${(100f*it.width/sourceWidth.coerceAtLeast(1)).roundToInt()}%)"
                }
                .orEmpty()
        Text(
            String.format(
                Locale.ROOT,
                "%,d active pixels · %.2f MP capture",
                pixels,
                capturePixels / 1e6,
            ) + streamText,
            color = Color(0xFFB8D9EA),
            fontSize = 12.sp,
        )
        if (showResources)
            Text(
                connection.resourceStatus.value,
                color = Color(0xFFB8D9EA),
                fontSize = 11.sp,
                maxLines = 3,
            )
        if (info?.setupRequired == true)
            Text(
                "Virtual screen setup is required on the host.",
                color = Color(0xFFFFD69A),
                fontSize = 12.sp,
            )
        if (!state.ok) Text(state.message, color = Color(0xFFFFB4AB), fontSize = 12.sp)
    }
}

/** Choosing the resolution of a virtual screen. */
@Composable
private fun WorkspaceResolutionControls(
    current: Pair<Int, Int>,
    modes: List<Pair<Int, Int>>,
    enabled: Boolean,
    onChoose: (Pair<Int, Int>) -> Unit,
    onRemove: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var width by remember(current) { mutableStateOf(current.first.toString()) }
    var height by remember(current) { mutableStateOf(current.second.toString()) }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            OutlinedButton(
                enabled = enabled,
                onClick = { expanded = true },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Column {
                    Text("Resolution ▾", fontSize = 11.sp)
                    Text("${current.first} × ${current.second}", fontSize = 13.sp)
                }
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                (modes + current)
                    .distinct()
                    .sortedBy { it.first.toLong() * it.second }
                    .forEach { mode ->
                        DropdownMenuItem(
                            text = { Text("${mode.first} × ${mode.second}") },
                            onClick = {
                                expanded = false
                                onChoose(mode)
                            },
                        )
                    }
            }
        }
        OutlinedTextField(
            width,
            { width = it.filter(Char::isDigit) },
            Modifier.weight(1f),
            label = { Text("Width") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            enabled = enabled,
        )
        OutlinedTextField(
            height,
            { height = it.filter(Char::isDigit) },
            Modifier.weight(1f),
            label = { Text("Height") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            enabled = enabled,
        )
        val w = width.toIntOrNull()
        val h = height.toIntOrNull()
        Button(
            enabled = enabled && w != null && h != null && w in 1..65535 && h in 1..65535,
            onClick = { onChoose(w!! to h!!) },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text("Set")
        }
        OutlinedButton(
            enabled = enabled,
            onClick = onRemove,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text("Remove")
        }
    }
}
