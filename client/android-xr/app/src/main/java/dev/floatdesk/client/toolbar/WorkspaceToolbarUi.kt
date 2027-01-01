package dev.floatdesk.client.toolbar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.layout.SpatialRoundedCornerShape
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.desktop.placedPanel
import dev.floatdesk.client.input.FocusTarget
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.surface.meters
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.canAddMagnifier
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay

/**
 * The state of the one window toolbar. [target] is its owner and [strip] its place, fixed when it
 * opened. [window] is the host window it acts on, and [expanded] tells whether the snap grid is
 * open.
 *
 * [panels] and [gridSurface] are what is shown. The frame loop reads them for gaze and aim, so they
 * are set only after a composition is applied.
 */
internal class WorkspaceToolbarUi {
    val selection = HoverToolbarState()
    var target by mutableStateOf<ToolbarTarget?>(null)
    var strip by mutableStateOf<ToolbarStrip?>(null)
    val highlight = mutableStateOf<ToolbarStrip?>(null)
    var window by mutableStateOf<Long?>(null)
    var hovered by mutableStateOf(false)
    var gridHovered by mutableStateOf(false)
    var gridDragging by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    val gridPresence = SnapGridPresence()
    val panels = AtomicReference<List<ToolbarStrip>>(emptyList())
    val gridSurface = AtomicReference<ToolbarStrip?>(null)

    fun close() {
        selection.clear()
        target = null
        strip = null
        window = null
    }
}

/** Wire window actions to the toolbar's currently presented owner. */
@Composable
internal fun WorkspaceWindowToolbar(
    toolbarUi: WorkspaceToolbarUi,
    workspace: WorkspaceFile,
    info: WorkspaceInfo?,
    density: Density,
    pixelDensity: PixelDensity,
    units: () -> Float,
    viewerPose: () -> Pose?,
    desktopRadius: () -> Float?,
    submissions: SubmittedSurfaces,
    occluders: () -> List<MagnifiedWindow>,
    connection: DeskConnection,
    fixedPins: MutableMap<String, Long>,
    requestFocus: (FocusTarget) -> Unit,
    onAdd: (String?) -> Unit,
    onRemove: (String?) -> Unit,
    onReferenceReset: () -> Unit,
    onReferenceGrid: (Int, Int) -> Unit,
) {
    val toolbarWindow = toolbarUi.window
    val toolbarSource = info?.windows?.firstOrNull { it.id == toolbarWindow }
    val toolbarMagnifier = (toolbarUi.target as? ToolbarTarget.Magnifier)?.key
    val reference = toolbarMagnifier == PaneKeys.Reference
    WorkspaceToolbarPanels(
        toolbarUi,
        workspace.layoutModeActive,
        density,
        pixelDensity,
        units,
        viewerPose,
        desktopRadius,
        owner = {
            (toolbarMagnifier ?: (toolbarUi.target as? ToolbarTarget.Window)?.paneKey)
                ?.let(submissions::pane)
                ?.geometry
        },
        occluders = occluders,
        snap = {
            if (reference && workspace.dragGridColumns > 0 && workspace.dragGridRows > 0)
                SnapCell(workspace.dragGridColumns, workspace.dragGridRows, 0, 0)
            else toolbarSource?.let { source -> info?.let { currentSnapCell(source, it) } }
        },
        reference = reference,
        pinned = toolbarMagnifier in fixedPins,
        lastMagnifier = workspace.fixedMagnifiers.size <= 1,
        onAction = { action ->
            if (action == "reset-size") onReferenceReset()
            else if (action == "reset-grid") onReferenceGrid(0, 0)
            else if (action == "focus") toolbarFocusTarget(toolbarSource, info)?.let(requestFocus)
            else toolbarWindow?.let { connection.windowAction(it, action) }
            toolbarUi.close()
        },
        canAdd = workspace.canAddMagnifier(),
        onAdd = { onAdd(toolbarMagnifier) },
        onPin = {
            if (toolbarMagnifier != null) {
                if (toolbarMagnifier in fixedPins) fixedPins.remove(toolbarMagnifier)
                else toolbarWindow?.let { fixedPins[toolbarMagnifier] = it }
            }
            toolbarUi.close()
        },
        onRemove = {
            onRemove((toolbarUi.target as? ToolbarTarget.Magnifier)?.key)
            toolbarUi.close()
        },
        onSnap = { range ->
            if (reference) onReferenceGrid(range.columns, range.rows)
            else
                toolbarSnapMove(toolbarWindow, toolbarSource, info, range)?.let {
                    connection.windowAction(it.id, "geometry", it)
                }
        },
    )
}

/**
 * The toolbar with its snap grid and tooltip. [desktopRadius] is the viewing distance of the
 * desktop in scene units. [owner] is the pane that the toolbar belongs to, and [occluders] are
 * panes that must not cover the menu.
 */
@Composable
internal fun WorkspaceToolbarPanels(
    toolbarUi: WorkspaceToolbarUi,
    layoutMode: Boolean,
    density: Density,
    pixelDensity: PixelDensity,
    units: () -> Float,
    viewerPose: () -> Pose?,
    desktopRadius: () -> Float?,
    owner: () -> MagnifiedWindow?,
    occluders: () -> List<MagnifiedWindow>,
    snap: () -> SnapCell?,
    pinned: Boolean,
    lastMagnifier: Boolean,
    reference: Boolean,
    onAction: (String) -> Unit,
    canAdd: Boolean,
    onAdd: () -> Unit,
    onPin: () -> Unit,
    onRemove: () -> Unit,
    onSnap: (SnapCell) -> Unit,
) {
    val toolbarWindow = toolbarUi.window
    var hoveredToolbarTooltip by
        remember(toolbarUi.target) { mutableStateOf<WindowToolbarTooltip?>(null) }
    var toolbarTooltip by remember(toolbarUi.target) { mutableStateOf<WindowToolbarTooltip?>(null) }
    var tooltipPanelHovered by remember(toolbarUi.target) { mutableStateOf(false) }
    LaunchedEffect(hoveredToolbarTooltip, tooltipPanelHovered) {
        val label = hoveredToolbarTooltip
        if (label != null) toolbarTooltip = label
        else if (!tooltipPanelHovered) {
            delay(180)
            toolbarTooltip = null
        }
    }
    var snapButtonHovered by remember(toolbarUi.target) { mutableStateOf(false) }
    LaunchedEffect(toolbarUi.target) {
        toolbarUi.hovered = false
        toolbarUi.gridHovered = false
        toolbarUi.gridDragging = false
        toolbarUi.expanded = false
    }
    LaunchedEffect(snapButtonHovered) {
        if (snapButtonHovered) toolbarUi.expanded = true
    }
    WindowToolbarIndicator(toolbarUi.highlight, density, pixelDensity)
    val toolbarStrip = toolbarUi.strip.takeIf { toolbarUi.target != null && !layoutMode }
    val shownPanels = mutableListOf<ToolbarStrip>()
    var shownGrid: ToolbarStrip? = null
    if (toolbarStrip != null) {
        val unit = units()
        val cellW = toolbarStrip.cell
        val gapW = toolbarStrip.gap
        val magnifierBar = toolbarStrip.magnifier && !reference
        val gapRatio = gapW / cellW
        val barW = WindowMenuLayout.toolbarWidth(magnifierBar, gapRatio) * cellW
        val barH = toolbarStrip.height
        val barPose = toolbarStrip.pose
        val cell = cellW.meters(density, pixelDensity)
        val gap = gapW.meters(density, pixelDensity)
        val currentSnap = snap()
        val square = SpatialRoundedCornerShape(CornerSize(0.dp))
        shownPanels += toolbarStrip.copy(width = barW)
        Subspace {
            SpatialPanel(
                modifier = placedPanel(barPose, barW, barH, density, pixelDensity),
                shape = square,
            ) {
                WindowToolbar(
                    toolbarWindow,
                    magnifierBar,
                    currentSnap,
                    toolbarUi.expanded,
                    cell,
                    gap,
                    onHover = { toolbarUi.hovered = it },
                    onTooltip = { hoveredToolbarTooltip = it },
                    onSnapHover = { snapButtonHovered = it },
                    onSnapToggle = { toolbarUi.expanded = !toolbarUi.expanded },
                    onAction = onAction,
                    canAdd = canAdd,
                    onAdd = onAdd,
                    pinned = pinned,
                    onPin = onPin,
                    lastMagnifier = lastMagnifier,
                    onRemove = onRemove,
                    reference = reference,
                )
            }
        }
        if (toolbarUi.expanded) {
            val grid =
                toolbarStrip.snapGrid(
                    magnifierBar,
                    viewerPose(),
                    desktopRadius(),
                    owner,
                    occluders,
                    unit,
                )
            shownGrid = grid
            shownPanels += grid
            val ratio = grid.cell / cellW
            Subspace {
                SpatialPanel(
                    modifier =
                        placedPanel(grid.pose, grid.width, grid.height, density, pixelDensity),
                    shape = square,
                ) {
                    SnapGridMenu(
                        if (reference) -1L else toolbarWindow,
                        currentSnap,
                        cell * ratio,
                        gap * ratio,
                        onHover = { toolbarUi.gridHovered = it },
                        onDrag = { toolbarUi.gridDragging = it },
                        wholeGrid = reference,
                    ) { range ->
                        onSnap(range)
                        toolbarUi.expanded = false
                        toolbarUi.gridHovered = false
                    }
                }
            }
        }
        toolbarTooltip?.let { tip ->
            val place = toolbarStrip.tooltip(tip.label, tip.index, magnifierBar, unit)
            shownPanels += place
            ToolbarTooltip(tip.label, place, density, pixelDensity) { tooltipPanelHovered = it }
        }
    }

    SideEffect {
        toolbarUi.panels.set(shownPanels.toList())
        toolbarUi.gridSurface.set(shownGrid)
    }
}

/** The name of a menu button on a panel of its own. */
@Composable
private fun ToolbarTooltip(
    label: String,
    place: ToolbarStrip,
    density: Density,
    pixelDensity: PixelDensity,
    onHover: (Boolean) -> Unit,
) {
    Subspace {
        SpatialPanel(
            modifier = placedPanel(place.pose, place.width, place.height, density, pixelDensity)
        ) {
            Box(
                Modifier.fillMaxSize().background(Color(0xFF18232E)).trackMenuHover {
                    onHover(it != null)
                },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    Modifier.padding(horizontal = 6.dp),
                    style = TextStyle(color = Color.White),
                    maxLines = 1,
                    softWrap = false,
                    autoSize =
                        TextAutoSize.StepBased(
                            minFontSize = 6.sp,
                            maxFontSize = 48.sp,
                            stepSize = .5f.sp,
                        ),
                )
            }
        }
    }
}
