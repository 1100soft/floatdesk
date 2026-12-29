package dev.floatdesk.client.palm

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.workspace.WorkspaceFile

/** Height of the row below the menu with the label, cancel and save buttons. */
internal const val PalmEditorControlsHeightM = .06f

/** A palm page being edited. The [panel] stays where it was opened. */
internal data class PalmEditSession(val panel: PalmPanelState, val draft: PalmCustomLayout)

/**
 * A palm page in its custom arrangement. While [editing], buttons and labels are dragged on the
 * grid and do not act, and tapping a label edits its text.
 *
 * [saved] is the draft or the saved layout, or null for the default. [bodyFraction] is the part of
 * the panel height that the page takes. The rest is for the editor's buttons. [onFinish] receives
 * null after Cancel.
 */
@Composable
internal fun EditablePalmControls(
    page: PalmPage,
    saved: PalmCustomLayout?,
    workspace: WorkspaceFile,
    info: WorkspaceInfo?,
    latched: Boolean,
    editing: Boolean,
    focused: PalmAction?,
    pressed: PalmAction?,
    previews: List<FloatArray?>,
    bodyFraction: Float,
    onHover: (PalmAction?) -> Unit,
    onAction: (PalmAction) -> Unit,
    onDraft: (PalmCustomLayout) -> Unit,
    onFinish: (PalmCustomLayout?) -> Unit,
) {
    var selectedLabel by remember(page, editing) { mutableStateOf<PalmGridPoint?>(null) }
    var keyboardRequest by remember(page, editing) { mutableStateOf(0) }
    var labelText by remember(page, editing) { mutableStateOf("") }
    var dragged by remember(page, editing) { mutableStateOf<PalmDragItem?>(null) }
    var displacement by remember(page, editing) { mutableStateOf(Offset.Zero) }
    val chosen = saved ?: remember(page) { PalmCustomLayout.defaults(page) }
    val currentLayout = rememberUpdatedState(chosen)
    val changeDraft = rememberUpdatedState(onDraft)
    val activeLabel = rememberUpdatedState(selectedLabel)
    val heightM = PalmMenuLayout.heightM(page)
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun editLabel(point: PalmGridPoint) {
        labelText = currentLayout.value.labels.firstOrNull { it.point == point }?.text.orEmpty()
        selectedLabel = point
        keyboardRequest++
    }
    MaterialTheme(colorScheme = darkColorScheme()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val bodyHeight = maxHeight * bodyFraction
            val width = maxWidth
            val density = androidx.compose.ui.platform.LocalDensity.current
            var plane = Modifier.fillMaxWidth().height(bodyHeight).background(Color(0xFF202D3B))
            if (editing)
                plane =
                    plane.pointerInput(page) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val u = down.position.x / size.width
                            val v = down.position.y / size.height
                            val layout = currentLayout.value
                            val item = layout.itemAt(page, u, v) ?: return@awaitEachGesture
                            val button =
                                (item as? PalmDragItem.Button)?.let { picked ->
                                    layout.buttons(page).first { it.action == picked.action }
                                }
                            if (item == activeLabel.value?.let { PalmDragItem.Label(it) })
                                return@awaitEachGesture
                            down.consume()
                            displacement = Offset.Zero
                            try {
                                while (true) {
                                    val change =
                                        awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                            ?: break
                                    if (change.isConsumed) break
                                    val delta = change.position - down.position
                                    if (
                                        delta.getDistance() > viewConfiguration.touchSlop &&
                                            dragged == null
                                    )
                                        dragged = item
                                    if (!change.pressed) {
                                        change.consume()
                                        val latest = currentLayout.value
                                        if (dragged != null) {
                                            val dx = delta.x / size.width * PalmMenuLayout.widthM
                                            val dy = delta.y / size.height * heightM
                                            latest
                                                .dropped(page, item, button, dx, dy)
                                                ?.let(changeDraft.value)
                                        } else if (item is PalmDragItem.Label) editLabel(item.point)
                                        break
                                    }
                                    if (dragged != null) displacement = delta
                                    change.consume()
                                }
                            } finally {
                                dragged = null
                                displacement = Offset.Zero
                            }
                        }
                    }
            Box(plane) {
                if (editing)
                    Canvas(Modifier.fillMaxSize()) {
                        val dx = size.width * PalmGridM / PalmMenuLayout.widthM
                        val dy = size.height * PalmGridM / heightM
                        for (i in 1..PalmCustomLayout.columns) drawLine(
                            Color(0xFF43627C),
                            Offset(i * dx, 0f),
                            Offset(i * dx, size.height),
                        )
                        for (i in 1..PalmCustomLayout.rows(page)) drawLine(
                            Color(0xFF43627C),
                            Offset(0f, i * dy),
                            Offset(size.width, i * dy),
                        )
                    }
                val labelRows =
                    (chosen.labels.map { it.point } + listOfNotNull(selectedLabel)).distinct()
                val rowHeight = bodyHeight * (PalmGridM / heightM)
                for (point in labelRows) {
                    val label = chosen.labels.firstOrNull { it.point == point }
                    val delta =
                        if (dragged == PalmDragItem.Label(point)) displacement else Offset.Zero
                    val x = width * (point.x / PalmMenuLayout.widthM)
                    val y = bodyHeight * (point.y / heightM)
                    Box(
                        Modifier.offset(
                                x + with(density) { delta.x.toDp() },
                                y + with(density) { delta.y.toDp() },
                            )
                            .widthIn(max = width - x)
                            .height(rowHeight)
                            .clipToBounds(),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (editing && selectedLabel == point) {
                            LaunchedEffect(keyboardRequest) {
                                focus.requestFocus()
                                keyboard?.show()
                            }
                            val labelSize = 11.sp
                            BasicTextField(
                                labelText,
                                { labelText = it.take(32) },
                                Modifier.focusRequester(focus)
                                    .background(Color(0xFF21475D))
                                    .fillMaxWidth(),
                                textStyle =
                                    TextStyle(
                                        color = Color.White,
                                        fontSize = labelSize,
                                        lineHeight = labelSize,
                                    ),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions =
                                    KeyboardActions(
                                        onDone = {
                                            onDraft(currentLayout.value.label(point, labelText))
                                            selectedLabel = null
                                            keyboard?.hide()
                                        }
                                    ),
                            )
                        } else if (label != null) {
                            Text(
                                label.text,
                                color = Color(0xFFD3E3F4),
                                maxLines = 1,
                                softWrap = false,
                                fontSize = 11.sp,
                                lineHeight = 11.sp,
                            )
                        }
                    }
                }
                for (button in chosen.buttons(page)) {
                    val action = button.action
                    val delta =
                        if (dragged == PalmDragItem.Button(action)) displacement else Offset.Zero
                    val slot = action.ordinal - PalmAction.LOAD_1.ordinal
                    val preview = previews.getOrNull(slot.takeIf { it in 0..2 } ?: -1)
                    PalmIcon(
                        action,
                        workspace,
                        palmTooltip(action, workspace, latched),
                        width * button.w,
                        editing ||
                            palmActionEnabled(action, workspace, info) &&
                                (slot !in 0..2 || preview != null),
                        palmState(action, workspace, latched),
                        !editing && action == focused,
                        !editing && action == pressed,
                        { if (!editing) onHover(action.takeIf { _ -> it }) },
                        Modifier.offset(
                            width * button.x + with(density) { delta.x.toDp() },
                            bodyHeight * button.y + with(density) { delta.y.toDp() },
                        ),
                        preview,
                        interactive = !editing,
                    ) {
                        onAction(action)
                    }
                }
            }
            if (editing)
                Column(
                    Modifier.offset(y = bodyHeight)
                        .fillMaxWidth()
                        .background(Color(0xFF16232F))
                        .padding(horizontal = 6.dp)
                ) {
                    Row {
                        TextButton(
                            onClick = {
                                chosen.freePoint(page)?.let(::editLabel)
                            }
                        ) {
                            Text("Add label")
                        }
                        TextButton(onClick = { onFinish(null) }) { Text("Cancel") }
                        TextButton(onClick = { onFinish(chosen) }) { Text("Save") }
                    }
                }
        }
    }
}
