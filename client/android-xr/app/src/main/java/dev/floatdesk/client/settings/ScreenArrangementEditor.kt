package dev.floatdesk.client.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/**
 * A map of the host screens in which they can be dragged. Nothing changes on the host until the
 * arrangement is applied.
 */
@Composable
internal fun ScreenArrangementEditor(
    sizes: List<Pair<Int, Int>>,
    positions: List<Pair<Int, Int>>,
    names: List<String>,
    removable: List<Boolean>,
    busy: Boolean,
    primary: Int = 0,
    limits: Pair<Int, Int> = 32767 to 32767,
    selectedName: String?,
    onSelect: (String) -> Unit,
    onRemove: (String) -> Unit,
    onApply: (List<Pair<Int, Int>>) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth().height(220.dp),
) {
    if (sizes.isEmpty() || sizes.size != positions.size) return
    val original =
        remember(sizes, positions) {
            sizes.mapIndexed { i, (w, h) ->
                DesktopScreen(positions[i].first, positions[i].second, w, h)
            }
        }
    var screens by remember(original) { mutableStateOf(original) }
    val dropHistory = remember(screens) { ArrangementDropHistory() }
    var dragging by remember(screens) { mutableIntStateOf(-1) }
    var raw by remember(screens) { mutableStateOf(0f to 0f) }
    var preview by remember(screens) { mutableStateOf<DesktopScreen?>(null) }
    var pointer by remember(screens, names) { mutableStateOf(0f to 0f) }
    val connected = connectedScreens(screens, primary)
    val overlaps = overlappingScreens(screens)
    val validPreview =
        preview?.let {
            dragging in screens.indices && canMoveScreen(screens, dragging, it, primary, limits)
        } ?: true
    val density = LocalDensity.current.density
    if (overlaps.any { it })
        Text(
            "Overlapping screens: move them apart or drop an unused virtual screen in the trash.",
            color = Color(0xFFFFB4AB),
            fontSize = 13.sp,
        )
    if (connected.any { !it })
        Text(
            "Disconnected screens: reconnect them to the main group.",
            color = Color(0xFFFFB4AB),
            fontSize = 13.sp,
        )
    BoxWithConstraints(modifier.clipToBounds().background(Color(0xFF101720))) {
        val viewport = arrangementViewport(screens, maxWidth.value, (maxHeight - 64.dp).value)
        val scale = viewport.scale
        val trashLeft = 8f * density
        val trashTop = (maxHeight.value - 52f) * density
        fun overTrash(point: Pair<Float, Float>) =
            point.first in trashLeft..(trashLeft + 100f * density) &&
                point.second in trashTop..(trashTop + 44f * density)
        val trashActive = !busy && removable.getOrNull(dragging) == true && overTrash(pointer)
        screens.forEachIndexed { index, screen ->
            val interaction = remember(index) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val shown = if (dragging == index) preview ?: screen else screen
            Box(
                Modifier.offset {
                        IntOffset(
                            ((viewport.offsetX + shown.x * scale) * density).roundToInt(),
                            ((viewport.offsetY + shown.y * scale) * density).roundToInt(),
                        )
                    }
                    .size((shown.width * scale).dp, (shown.height * scale).dp)
                    .zIndex(
                        if (dragging == index) 1f else if (names[index] == selectedName) .5f else 0f
                    )
                    .background(
                        if (dragging == index || hovered) Color(0xFF205976) else Color(0xFF293A50)
                    )
                    .border(
                        2.dp,
                        if (
                            dragging == index && !validPreview ||
                                dragging != index && (!connected[index] || overlaps[index])
                        )
                            Color(0xFFFF6B6B)
                        else if (dragging == index || hovered) Color.Cyan else Color(0xFF8DAAC6),
                    )
                    .hoverable(interaction)
                    .clickable(enabled = !busy) { onSelect(names[index]) }
                    .pointerInput(screens, names, removable, busy, scale, trashTop) {
                        if (!busy)
                            detectDragGestures(
                                orientationLock = null,
                                onDragStart = { _, start, overSlop ->
                                    dragging = index
                                    raw = screen.x.toFloat() to screen.y.toFloat()
                                    pointer =
                                        (viewport.offsetX + screen.x * scale) * density +
                                            start.position.x - overSlop.x to
                                            (viewport.offsetY + screen.y * scale) * density +
                                                start.position.y - overSlop.y
                                    preview = screen
                                    dropHistory.begin(screen, start.uptimeMillis)
                                },
                                onDragCancel = {
                                    dragging = -1
                                    preview = null
                                    dropHistory.clear()
                                },
                                onDragEnd = { release ->
                                    val moved = dropHistory.finish(release.uptimeMillis)
                                    dropHistory.clear()
                                    val inTrash = removable.any { it } && overTrash(pointer)
                                    dragging = -1
                                    preview = null
                                    if (inTrash) {
                                        if (removable[index]) onRemove(names[index])
                                    } else if (moved != null)
                                        screens = screens.mapIndexed { i, value ->
                                            if (i == index) moved else value
                                        }
                                },
                                onDrag = { change, delta ->
                                    change.consume()
                                    pointer =
                                        (pointer.first + delta.x) to (pointer.second + delta.y)
                                    raw =
                                        (raw.first + delta.x / density / scale) to
                                            (raw.second + delta.y / density / scale)
                                    preview =
                                        snapScreen(
                                            screen.copy(
                                                x = raw.first.roundToInt(),
                                                y = raw.second.roundToInt(),
                                            ),
                                            screens.filterIndexed { i, _ -> i != index },
                                            (14f / scale).roundToInt().coerceIn(24, 160),
                                        )
                                    preview?.let { dropHistory.record(it, change.uptimeMillis) }
                                },
                            )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "${index+1} · ${names[index]}",
                    color = Color.White,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        if (removable.any { it })
            Box(
                Modifier.align(Alignment.BottomStart)
                    .padding(8.dp)
                    .size(100.dp, 44.dp)
                    .zIndex(2f)
                    .background(if (trashActive) Color(0xFF963F42) else Color(0xF01C2430))
                    .border(1.dp, if (trashActive) Color(0xFFFFB4AB) else Color(0xFF8DAAC6)),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Canvas(Modifier.size(16.dp)) {
                        val stroke = 1.5.dp.toPx()
                        drawLine(
                            Color.White,
                            Offset(size.width * .12f, size.height * .26f),
                            Offset(size.width * .88f, size.height * .26f),
                            stroke,
                        )
                        drawLine(
                            Color.White,
                            Offset(size.width * .39f, size.height * .1f),
                            Offset(size.width * .61f, size.height * .1f),
                            stroke,
                        )
                        drawRect(
                            Color.White,
                            Offset(size.width * .22f, size.height * .36f),
                            Size(size.width * .56f, size.height * .54f),
                            style = Stroke(stroke),
                        )
                    }
                    Text("Trash", color = Color.White, fontSize = 13.sp)
                }
            }
        Row(
            Modifier.align(Alignment.BottomEnd)
                .padding(8.dp)
                .zIndex(2f)
                .background(Color(0xF01C2430))
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                enabled =
                    !busy &&
                        screens != original &&
                        canApplyArrangement(screens, primary, limits) &&
                        dragging < 0,
                onClick = { onApply(screens.map { it.x to it.y }) },
            ) {
                Text("Apply")
            }
            TextButton(
                enabled = !busy && screens != original,
                onClick = {
                    screens = original
                    preview = null
                    dragging = -1
                },
            ) {
                Text("Revert")
            }
        }
    }
    Text(
        preview?.let {
            if (validPreview) "Screen ${dragging+1}: ${it.x}, ${it.y}"
            else "Screens must share an edge without overlapping."
        } ?: "Drag to arrange · Select a screen to edit",
        color =
            if (preview == null) Color(0xFFB8D9EA)
            else if (validPreview) Color.Cyan else Color(0xFFFF6B6B),
        fontSize = 12.sp,
        maxLines = 1,
    )
}
