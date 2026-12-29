package dev.floatdesk.client.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.layout.SpatialRoundedCornerShape
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.palm.EditablePalmControls
import dev.floatdesk.client.palm.PalmAction
import dev.floatdesk.client.palm.PalmControls
import dev.floatdesk.client.palm.PalmCustomLayout
import dev.floatdesk.client.palm.PalmEditorControlsHeightM
import dev.floatdesk.client.palm.PalmMenuLayout
import dev.floatdesk.client.palm.PalmPage
import dev.floatdesk.client.palm.PalmPanelState
import dev.floatdesk.client.palm.palmTooltip
import dev.floatdesk.client.palm.palmTooltipPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile

/**
 * The palm menu on its panels, and the name of the button under the finger.
 *
 * The standard menu is a round panel with a separate one for the modes below it. While the menu is
 * edited, or when it has been rearranged, everything is on one panel instead. The sizes of the menu
 * are in meters and [PalmPanelState.unitsPerMeter] converts them to scene units.
 */
@Composable
@NonRestartableComposable
internal fun DeskPalmPanels(
    panel: PalmPanelState,
    connection: DeskConnection,
    workspace: WorkspaceFile,
    density: Density,
    pixelDensity: PixelDensity,
    latchedFollow: Boolean,
    editing: Boolean,
    focused: PalmAction?,
    pressed: PalmAction?,
    savedLayoutPreviews: List<FloatArray?>,
    onAction: (PalmAction) -> Unit,
    onDraft: (PalmCustomLayout) -> Unit,
    onEdited: (PalmPage, PalmCustomLayout?) -> Unit,
) {
    val unit = panel.unitsPerMeter
    var hovered by remember(panel.page) { mutableStateOf<PalmAction?>(null) }
    val shape = SpatialRoundedCornerShape(CornerSize(0.dp))
    if (editing || panel.customLayout != null) {
        val editHeight = if (editing) PalmEditorControlsHeightM else 0f
        SpatialPanel(
            modifier =
                placedPanel(
                    panel.shifted(-editHeight * unit / 2),
                    panel.widthM * unit,
                    (panel.heightM + editHeight) * unit,
                    density,
                    pixelDensity,
                ),
            shape = shape,
        ) {
            EditablePalmControls(
                panel.page,
                panel.customLayout,
                workspace,
                connection.workspaceInfo.value,
                latchedFollow,
                editing,
                focused,
                pressed,
                savedLayoutPreviews,
                panel.heightM / (panel.heightM + editHeight),
                { hovered = it },
                onAction,
                onDraft,
            ) { layout ->
                onEdited(panel.page, layout)
            }
        }
    } else {
        // A layout page has no modes, so its circle is centered on the palm.
        val circleOnly = panel.page.isLayout
        SpatialPanel(
            modifier =
                placedPanel(
                    if (circleOnly) panel.pose
                    else panel.shifted(PalmMenuLayout.modesHeight * unit / 2),
                    panel.widthM * unit,
                    PalmMenuLayout.circleM * unit,
                    density,
                    pixelDensity,
                ),
            shape = shape,
        ) {
            PalmControls(
                panel.page,
                workspace,
                connection.workspaceInfo.value,
                latchedFollow,
                focused,
                pressed,
                { hovered = it },
                onAction,
                savedLayoutPreviews,
            )
        }
        if (!circleOnly)
            SpatialPanel(
                modifier =
                    placedPanel(
                        panel.shifted(-PalmMenuLayout.circleM * unit / 2),
                        panel.widthM * unit,
                        PalmMenuLayout.modesHeight * unit,
                        density,
                        pixelDensity,
                    ),
                shape = shape,
            ) {
                PalmControls(
                    panel.page,
                    workspace,
                    connection.workspaceInfo.value,
                    latchedFollow,
                    focused,
                    pressed,
                    { hovered = it },
                    onAction,
                    modePanel = true,
                )
            }
    }
    if (!editing)
        panel.buttons
            .firstOrNull { it.action == (hovered ?: focused) }
            ?.let { button ->
                val label = palmTooltip(button.action, workspace, latchedFollow)
                val tip = palmTooltipPlacement(panel, button, label)
                SpatialPanel(
                    modifier = placedPanel(tip.pose, tip.width, tip.height, density, pixelDensity)
                ) {
                    PalmTooltip(label)
                }
            }
}

/** The pose of the menu, moved by [dy] scene units along its own upward axis. */
private fun PalmPanelState.shifted(dy: Float): Pose =
    pose.copy(position = transformPoint(pose, floatArrayOf(0f, dy, 0f)))

/** The name of the palm button under the finger. */
@Composable
private fun PalmTooltip(label: String) {
    Box(
        Modifier.fillMaxSize().background(Color(0xFF18232E)),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            label,
            Modifier.padding(horizontal = 6.dp),
            style = TextStyle(color = Color.White),
            maxLines = 1,
            softWrap = false,
            autoSize =
                TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = 14.sp, stepSize = .5.sp),
        )
    }
}
