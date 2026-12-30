package dev.floatdesk.client.palm

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.workspace.WorkspaceFile

/**
 * A palm page in its default arrangement. The round menu and the row of mode buttons below it are
 * separate panels: [modePanel] selects which one this draws.
 */
@Composable
internal fun PalmControls(
    page: PalmPage,
    workspace: WorkspaceFile,
    info: WorkspaceInfo?,
    latched: Boolean,
    focused: PalmAction?,
    pressed: PalmAction?,
    onHover: (PalmAction?) -> Unit,
    onAction: (PalmAction) -> Unit,
    previews: List<FloatArray?> = emptyList(),
    modePanel: Boolean = false,
) {
    MaterialTheme(colorScheme = darkColorScheme()) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp(0f)) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val fraction = PalmMenuLayout.circleFraction(page)
                Canvas(Modifier.fillMaxSize()) {
                    if (modePanel)
                        drawRoundRect(
                            Color(0xFF293F52),
                            Offset(size.width * .16f, 0f),
                            Size(size.width * .68f, size.height),
                            CornerRadius(size.height * .22f),
                        )
                    else {
                        drawCircle(
                            if (page.isLayout) Color(0xFF28344F) else Color(0xFF202D3B),
                            size.height / 2,
                        )
                        for (group in PalmMenuLayout.clusters(page)) {
                            for (item in group.items) {
                                drawCircle(
                                    Color(0xFF34465D),
                                    size.width *
                                        (PalmMenuLayout.buttonM / PalmMenuLayout.widthM * .5f),
                                    Offset(item.x * size.width, item.y * size.height),
                                )
                            }
                        }
                    }
                }
                if (!modePanel)
                    for (group in PalmMenuLayout.clusters(page)) {
                        if (group.label.isNotEmpty())
                            Text(
                                group.label,
                                Modifier.offset(maxWidth * group.x, maxHeight * group.y),
                                color = Color(0xFFD3E3F4),
                                fontSize = 11.sp,
                            )
                    }
                for (button in PalmMenuLayout.buttons(page)) {
                    if ((button.y >= fraction) != modePanel) continue
                    val buttonY =
                        if (modePanel) (button.y - fraction) / (1f - fraction)
                        else button.y / fraction
                    val action = button.action
                    val slot = action.ordinal - PalmAction.LOAD_1.ordinal
                    val loadSlot = slot in 0..2
                    val preview = if (loadSlot) previews.getOrNull(slot) else null
                    PalmIcon(
                        action,
                        workspace,
                        palmTooltip(action, workspace, latched),
                        maxWidth * button.w,
                        palmActionEnabled(action, workspace, info) &&
                            (!loadSlot || preview != null),
                        palmState(action, workspace, latched),
                        action == focused,
                        action == pressed,
                        { hovering -> onHover(action.takeIf { hovering }) },
                        Modifier.offset(maxWidth * button.x, maxHeight * buttonY),
                        preview,
                    ) {
                        onAction(action)
                    }
                }
            }
        }
    }
}
