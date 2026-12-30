package dev.floatdesk.client.toolbar

import dev.floatdesk.client.desktop.pointerWorldPoint
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.pane.magnifierCursorPoint
import dev.floatdesk.client.surface.SubmittedSurfaces

/** The middle of a target's upper edge in the scene. [right] points along that edge. */
internal data class ToolbarAnchor(
    val point: FloatArray,
    val right: FloatArray,
    val magnifier: Boolean,
)

/**
 * Find the edge on presented geometry. Null if the target is not presented. A window that spans
 * several screens is anchored on its topmost and then widest part.
 */
internal fun toolbarAnchor(
    target: ToolbarTarget?,
    submittedSurfaces: SubmittedSurfaces,
    windows: List<DesktopWindow>,
): ToolbarAnchor? {
    return when (target) {
        is ToolbarTarget.Magnifier -> {
            val pane = submittedSurfaces.pane(target.key)?.geometry ?: return null
            val frame = .005f * pane.units
            val top = floatArrayOf(0f, pane.height * .5f - frame, 0f)
            val edge = pane.mesh?.project(top) ?: top
            fun at(x: Float): FloatArray {
                val sample = floatArrayOf(x, top[1], 0f)
                return transformPoint(
                    pane.pose,
                    pane.mesh?.project(sample, onTriangles = true) ?: sample,
                )
            }
            ToolbarAnchor(
                transformPoint(pane.pose, edge),
                subtract(at(pane.width * .12f), at(-pane.width * .12f)),
                true,
            )
        }
        is ToolbarTarget.Window -> {
            target.paneKey?.let(submittedSurfaces::pane)?.geometry?.let { pane ->
                fun at(u: Float) = magnifierCursorPoint(pane, u, 0f)
                return ToolbarAnchor(at(.5f), subtract(at(.65f), at(.35f)), false)
            }
            if (target.paneKey != null) return null
            val source = windows.firstOrNull { it.id == target.id } ?: return null
            val desktop = submittedSurfaces.desktop(0) ?: return null
            val bounds =
                FocusRect(
                    source.x.toFloat(),
                    source.y.toFloat(),
                    (source.x + source.width).toFloat(),
                    (source.y + source.height).toFloat(),
                )
            val top =
                desktop.sourceMapping
                    ?.displayPixelPieces(bounds)
                    ?.minWithOrNull(
                        compareBy<FocusRect> { it.top }.thenByDescending { it.right - it.left }
                    ) ?: return null
            fun at(u: Float) =
                desktop.pointerWorldPoint(PointerTarget(0, u, top.top, FloatArray(3)))
            val delta = (top.right - top.left) * .24f
            ToolbarAnchor(
                at(top.centerU),
                subtract(at(top.centerU + delta), at(top.centerU - delta)),
                false,
            )
        }
        null -> null
    }
}
