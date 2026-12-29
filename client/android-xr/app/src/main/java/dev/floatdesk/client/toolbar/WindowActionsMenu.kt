package dev.floatdesk.client.toolbar

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.desktop.placedPanel

internal data class WindowToolbarTooltip(val label: String, val index: Int)

private val ToolbarSurface = Color(0xFF1B2229)
private val SelectedCell = Color(0xFF2F7FA6)

/** Draw the highlight in the same spatial UI layer as the toolbar it opens. */
@Composable
internal fun WindowToolbarIndicator(
    highlight: State<ToolbarStrip?>,
    density: Density,
    pixels: PixelDensity,
) {
    val strip = highlight.value ?: return
    Subspace {
        SpatialPanel(modifier = placedPanel(strip.pose, strip.cell, strip.cell, density, pixels)) {
            val phase by
                rememberInfiniteTransition(label = "Menu indicator")
                    .animateFloat(
                        initialValue = 0f,
                        targetValue = 2f * Math.PI.toFloat(),
                        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
                        label = "Glow pulse",
                    )
            Canvas(Modifier.fillMaxSize()) {
                val pulse = .5f + .5f * kotlin.math.sin(phase)
                val radius = size.minDimension * (.37f + .04f * pulse)
                val glow =
                    Brush.radialGradient(
                        0f to Color(0xB8E6FCFF),
                        .694f to Color(0x806FEFFF),
                        .971f to Color(0x223EEFFF),
                        1f to Color(0x003EEFFF),
                        center = center,
                        radius = radius,
                    )
                drawCircle(glow, radius = radius, alpha = .65f + .2f * pulse)
            }
        }
    }
}

/** One row above a window or magnifier; snap expands into [SnapGridMenu] below this row. */
@Composable
internal fun WindowToolbar(
    window: Long?,
    magnifier: Boolean,
    snap: SnapCell?,
    snapExpanded: Boolean,
    cell: Dp,
    gap: Dp,
    onHover: (Boolean) -> Unit,
    onTooltip: (WindowToolbarTooltip?) -> Unit,
    onSnapHover: (Boolean) -> Unit,
    onSnapToggle: () -> Unit,
    onAction: (String) -> Unit,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
    lastMagnifier: Boolean,
    pinned: Boolean,
    onPin: () -> Unit,
    reference: Boolean = false,
) {
    fun tooltip(index: Int): (String?) -> Unit = { label ->
        onTooltip(label?.let { WindowToolbarTooltip(it, index) })
    }
    val firstWindowButton = if (magnifier) 3 else 0
    MaterialTheme(colorScheme = darkColorScheme()) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp(0f)) {
            Row(
                Modifier.background(ToolbarSurface)
                    .trackMenuHover { onHover(it != null) }
                    .padding(gap),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (reference) {
                    MenuIcon("reset-size", "Reset desktop size", cell, true, tooltip(0)) {
                        onAction("reset-size")
                    }
                    MenuIcon(
                        "snap",
                        "Choose window drag grid",
                        cell,
                        true,
                        {
                            tooltip(1)(it)
                            onSnapHover(it != null)
                        },
                        snap = snap,
                        active = snapExpanded,
                        onClick = onSnapToggle,
                    )
                    MenuIcon("close", "Restore automatic drag snapping", cell, true, tooltip(2)) {
                        onAction("reset-grid")
                    }
                    Spacer(Modifier.size(cell))
                } else {
                    if (magnifier) {
                        MenuIcon("add", "Add a magnifier", cell, true, tooltip(0), onClick = onAdd)
                        MenuIcon(
                            "pin",
                            if (pinned) "Unpin this window" else "Pin this window",
                            cell,
                            window != null,
                            tooltip(1),
                            active = pinned,
                            onClick = onPin,
                        )
                        MenuIcon(
                            if (lastMagnifier) "magnifier-off" else "remove",
                            if (lastMagnifier) "Turn off magnification"
                            else "Remove this magnifier",
                            cell,
                            true,
                            tooltip(2),
                            onClick = onRemove,
                        )
                        Box(Modifier.width(gap).height(cell * .6f).background(Color(0xFF3A4752)))
                    }
                    MenuIcon(
                        "minimize",
                        "Minimize window",
                        cell,
                        window != null,
                        tooltip(firstWindowButton),
                    ) {
                        onAction("minimize")
                    }
                    MenuIcon(
                        "snap",
                        "Snap to grid",
                        cell,
                        window != null,
                        {
                            tooltip(firstWindowButton + 1)(it)
                            onSnapHover(it != null)
                        },
                        snap = snap,
                        active = snapExpanded,
                        onClick = onSnapToggle,
                    )
                    MenuIcon(
                        "close",
                        "Close window",
                        cell,
                        window != null,
                        tooltip(firstWindowButton + 2),
                    ) {
                        onAction("close")
                    }
                    MenuIcon(
                        "focus",
                        "Focus on this window",
                        cell,
                        window != null,
                        tooltip(firstWindowButton + 3),
                    ) {
                        onAction("focus")
                    }
                }
            }
        }
    }
}

/** Every destination cell is selectable directly; the current placement is shown filled. */
@Composable
internal fun SnapGridMenu(
    window: Long?,
    current: SnapCell?,
    cell: Dp,
    gap: Dp,
    onHover: (Boolean) -> Unit,
    onDrag: (Boolean) -> Unit,
    wholeGrid: Boolean = false,
    onSnap: (SnapCell) -> Unit,
) {
    Column(
        Modifier.background(ToolbarSurface).trackMenuHover { onHover(it != null) }.padding(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        for (row in WindowMenuLayout.grids.chunked(WindowMenuLayout.columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                for ((columns, rows) in row) {
                    val selected = current?.takeIf { it.columns == columns && it.rows == rows }
                    GridChoice(
                        columns,
                        rows,
                        cell,
                        window != null,
                        selected,
                        onDrag,
                        wholeGrid,
                        onSnap,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MenuIcon(
    action: String,
    description: String,
    cell: Dp,
    enabled: Boolean,
    onTooltip: (String?) -> Unit,
    snap: SnapCell? = null,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        colors =
            if (active)
                IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color(0xFF34556B))
            else IconButtonDefaults.filledTonalIconButtonColors(),
        modifier =
            Modifier.size(cell)
                .trackMenuHover { onTooltip(description.takeIf { _ -> it != null }) }
                .semantics { contentDescription = description },
    ) {
        Canvas(Modifier.fillMaxSize().padding(cell * .22f)) {
            val ink = Color(0xFFC8E7F5)
            val stroke = size.minDimension * .09f
            fun line(x: Float, y: Float, r: Float, b: Float) =
                drawLine(
                    ink,
                    Offset(x * size.width, y * size.height),
                    Offset(r * size.width, b * size.height),
                    stroke,
                )
            when (action) {
                "minimize" -> line(.05f, .85f, .95f, .85f)
                "close" -> {
                    line(.1f, .1f, .9f, .9f)
                    line(.9f, .1f, .1f, .9f)
                }
                "snap" -> {
                    val outline = Stroke(stroke * .8f)
                    if (snap != null) {
                        drawRect(
                            SelectedCell,
                            Offset(
                                size.width * snap.col / snap.columns,
                                size.height * snap.row / snap.rows,
                            ),
                            Size(
                                size.width * (snap.endCol - snap.col + 1) / snap.columns,
                                size.height * (snap.endRow - snap.row + 1) / snap.rows,
                            ),
                        )
                        for (c in 1 until snap.columns) line(
                            c.toFloat() / snap.columns,
                            0f,
                            c.toFloat() / snap.columns,
                            1f,
                        )
                        for (r in 1 until snap.rows) line(
                            0f,
                            r.toFloat() / snap.rows,
                            1f,
                            r.toFloat() / snap.rows,
                        )
                    }
                    drawRect(ink, Offset.Zero, size, style = outline)
                }
                "focus" -> {
                    drawRect(
                        ink,
                        Offset(size.width * .1f, size.height * .15f),
                        Size(size.width * .8f, size.height * .7f),
                        style = Stroke(stroke),
                    )
                    drawCircle(ink, size.minDimension * .15f)
                }
                "reset-size" -> {
                    drawRect(
                        ink,
                        Offset(size.width * .08f, size.height * .12f),
                        Size(size.width * .84f, size.height * .76f),
                        style = Stroke(stroke),
                    )
                    drawArc(
                        ink,
                        210f,
                        245f,
                        false,
                        Offset(size.width * .27f, size.height * .23f),
                        Size(size.width * .46f, size.height * .46f),
                        style = Stroke(stroke),
                    )
                    line(.25f, .26f, .25f, .49f)
                    line(.25f, .49f, .48f, .49f)
                }
                "magnifier-off" -> {
                    drawCircle(ink, size.minDimension * .3f, style = Stroke(stroke))
                    line(.23f, .78f, .78f, .22f)
                }
                "pin" -> {
                    line(.25f, .19f, .75f, .19f)
                    line(.38f, .19f, .33f, .56f)
                    line(.62f, .19f, .67f, .56f)
                    line(.25f, .56f, .75f, .56f)
                    line(.5f, .56f, .5f, .94f)
                }
                "add" -> {
                    line(.05f, .5f, .95f, .5f)
                    line(.5f, .05f, .5f, .95f)
                }
                "remove" -> {
                    line(.1f, .2f, .9f, .2f)
                    line(.35f, .05f, .65f, .05f)
                    line(.22f, .3f, .27f, .95f)
                    line(.27f, .95f, .73f, .95f)
                    line(.73f, .95f, .78f, .3f)
                    line(.42f, .4f, .42f, .8f)
                    line(.58f, .4f, .58f, .8f)
                }
            }
        }
    }
}

internal fun Modifier.trackMenuHover(onHover: (Offset?) -> Unit) = composed {
    val latest by rememberUpdatedState(onHover)
    trackMenuHoverLatest { latest(it) }
}

private fun Modifier.trackMenuHoverLatest(onHover: (Offset?) -> Unit) =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                when (event.type) {
                    PointerEventType.Enter,
                    PointerEventType.Move -> {
                        val position = event.changes.firstOrNull()?.position
                        onHover(position?.let { Offset(it.x / size.width, it.y / size.height) })
                    }
                    PointerEventType.Exit -> onHover(null)
                }
            }
        }
    }

@Composable
private fun GridChoice(
    columns: Int,
    rows: Int,
    cell: Dp,
    enabled: Boolean,
    selected: SnapCell?,
    onDragging: (Boolean) -> Unit,
    wholeGrid: Boolean,
    onChoose: (SnapCell) -> Unit,
) {
    var hovered by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var selection by remember { mutableStateOf<SnapCell?>(null) }
    val choose by rememberUpdatedState(onChoose)
    val dragging by rememberUpdatedState(onDragging)
    fun target(x: Float, y: Float): Pair<Int, Int> {
        fun axis(value: Float, count: Int) =
            ((value - .12f) / .76f * count).toInt().coerceIn(0, count - 1)
        return axis(x, columns) to axis(y, rows)
    }
    Canvas(
        Modifier.size(cell)
            .trackMenuHover { point ->
                hovered = point?.takeIf { enabled }?.let { target(it.x, it.y) }
            }
            .background(Color(0xFF243544))
            .border(cell * .015f, Color(0xFF708EA4))
            .semantics { contentDescription = "$columns by $rows snap grid" }
            .pointerInput(columns, rows, enabled) {
                if (enabled)
                    awaitEachGesture {
                        fun at(point: Offset) = target(point.x / size.width, point.y / size.height)
                        val down = awaitFirstDown()
                        val (col, row) = at(down.position)
                        down.consume()
                        try {
                            dragging(true)
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val (endCol, endRow) = at(change.position)
                                val range =
                                    SnapCell(
                                        columns,
                                        rows,
                                        minOf(col, endCol),
                                        minOf(row, endRow),
                                        maxOf(col, endCol),
                                        maxOf(row, endRow),
                                    )
                                selection = range
                                change.consume()
                                if (!change.pressed) {
                                    choose(range)
                                    break
                                }
                            }
                        } finally {
                            selection = null
                            dragging(false)
                        }
                    }
            }
    ) {
        val pad = size.minDimension * .12f
        val width = size.width - 2 * pad
        val height = size.height - 2 * pad
        val ink = Color(0xFFB6D6E8)
        fun highlight(range: SnapCell, color: Color) {
            drawRect(
                color,
                Offset(pad + width * range.col / columns, pad + height * range.row / rows),
                Size(
                    width * (range.endCol - range.col + 1) / columns,
                    height * (range.endRow - range.row + 1) / rows,
                ),
            )
        }
        if (wholeGrid && selected != null)
            drawRect(SelectedCell.copy(alpha = .55f), Offset(pad, pad), Size(width, height))
        else selected?.let { highlight(it, SelectedCell.copy(alpha = .55f)) }
        val preview = selection ?: hovered?.let { (col, row) -> SnapCell(columns, rows, col, row) }
        if (wholeGrid && preview != null)
            drawRect(Color(0xFF3988AA), Offset(pad, pad), Size(width, height))
        else preview?.let { highlight(it, Color(0xFF3988AA)) }
        drawRect(
            ink,
            Offset(pad, pad),
            Size(width, height),
            style = Stroke(size.minDimension * .025f),
        )
        for (col in 1 until columns) drawLine(
            ink,
            Offset(pad + width * col / columns, pad),
            Offset(pad + width * col / columns, pad + height),
            size.minDimension * .02f,
        )
        for (row in 1 until rows) drawLine(
            ink,
            Offset(pad, pad + height * row / rows),
            Offset(pad + width, pad + height * row / rows),
            size.minDimension * .02f,
        )
    }
}
