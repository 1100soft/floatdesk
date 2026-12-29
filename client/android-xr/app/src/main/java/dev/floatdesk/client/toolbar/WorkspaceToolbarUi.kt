package dev.floatdesk.client.toolbar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.desktop.placedPanel
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.input.FocusTarget
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.PaneKeys
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.surface.meters
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay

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
    onAdd: () -> Unit,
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
        onAdd = onAdd,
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
        val square =
            androidx.xr.compose.subspace.layout.SpatialRoundedCornerShape(
                androidx.compose.foundation.shape.CornerSize(0.dp)
            )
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
            val gridW = WindowMenuLayout.gridWidth(gapRatio) * cellW
            val gridH = WindowMenuLayout.gridHeight(gapRatio) * cellW
            val snapOffset = if (magnifierBar) cellW + 2 * gapW else 0f
            val nominal =
                toolbarStrip.copy(
                    pose =
                        Pose(
                            transformPoint(
                                barPose,
                                floatArrayOf(snapOffset, -(barH + gridH) * .5f, .002f * unit),
                            ),
                            barPose.rotation,
                        ),
                    width = gridW,
                    height = gridH,
                )
            val viewer = viewerPose()
            val radius = desktopRadius()
            val grid =
                if (viewer == null) nominal
                else
                    nominal
                        .gridInFrontOf(viewer, radius, owner(), unit)
                        .inFrontOfPanes(viewer, occluders(), unit)
            shownGrid = grid
            shownPanels += grid
            val ratio = grid.width / gridW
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
            val tipW = maxOf(cellW * 2.2f, cellW * tip.label.length * .11f)
            val tipH = cellW * .40f
            val x = WindowMenuLayout.buttonCenter(tip.index, magnifierBar, gapRatio) * cellW
            val tipPose =
                Pose(
                    transformPoint(
                        barPose,
                        floatArrayOf(x, cellW * .5f + tipH * .42f, .003f * unit),
                    ),
                    barPose.rotation,
                )
            shownPanels += toolbarStrip.copy(pose = tipPose, width = tipW, height = tipH)
            Subspace {
                SpatialPanel(modifier = placedPanel(tipPose, tipW, tipH, density, pixelDensity)) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxSize().background(Color(0xFF18232E)).trackMenuHover {
                            tooltipPanelHovered = it != null
                        },
                        contentAlignment = androidx.compose.ui.Alignment.Center,
                    ) {
                        androidx.compose.foundation.text.BasicText(
                            tip.label,
                            Modifier.padding(horizontal = 6.dp),
                            style = androidx.compose.ui.text.TextStyle(color = Color.White),
                            maxLines = 1,
                            softWrap = false,
                            autoSize =
                                androidx.compose.foundation.text.TextAutoSize.StepBased(
                                    minFontSize = 6.sp,
                                    maxFontSize = 48.sp,
                                    stepSize = .5f.sp,
                                ),
                        )
                    }
                }
            }
        }
    }

    SideEffect {
        toolbarUi.panels.set(shownPanels.toList())
        toolbarUi.gridSurface.set(shownGrid)
    }
}
