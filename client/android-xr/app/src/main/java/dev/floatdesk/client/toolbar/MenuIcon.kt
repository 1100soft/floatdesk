package dev.floatdesk.client.toolbar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp

/** Background of the toolbar and its snap grid. */
internal val ToolbarSurface = Color(0xFF1B2229)
/** The cells that a window fills now. */
internal val SelectedCell = Color(0xFF2F7FA6)

/**
 * A toolbar button. [action] selects its symbol, and [description] is both its tooltip and its
 * accessibility label. [snap] is drawn on the snap button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MenuIcon(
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

/**
 * Report the hover position in fractions of the element, or null when the pointer leaves. The
 * latest callback is used without restarting the pointer input.
 */
internal fun Modifier.trackMenuHover(onHover: (Offset?) -> Unit) = composed {
    val latest by rememberUpdatedState(onHover)
    trackMenuHoverLatest { latest(it) }
}

/** Runs for as long as the element exists and keeps the first [onHover], so it must stay valid. */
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
