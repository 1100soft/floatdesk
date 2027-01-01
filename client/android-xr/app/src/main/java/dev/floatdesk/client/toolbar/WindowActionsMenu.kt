package dev.floatdesk.client.toolbar

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.desktop.placedPanel
import dev.floatdesk.client.workspace.MaxMagnifiers

/** The tooltip of the button at [index], counted from the left. */
internal data class WindowToolbarTooltip(val label: String, val index: Int)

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
    canAdd: Boolean,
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
                        MenuIcon(
                            "add",
                            if (canAdd) "Add a magnifier"
                            else "No more than $MaxMagnifiers magnifiers",
                            cell,
                            canAdd,
                            tooltip(0),
                            onClick = onAdd,
                        )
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
