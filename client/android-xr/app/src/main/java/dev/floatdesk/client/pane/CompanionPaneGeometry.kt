package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers

/**
 * Parent-first traversal of one capture atlas, retaining sibling stacking order. Windows without an
 * extent are left out, together with their children, which have no visible parent to attach to.
 */
internal fun childPaneOrder(owner: Long, windows: List<DesktopWindow>): List<DesktopWindow> {
    // Fully coincident siblings have the same image footprint. Keep the last
    // (topmost) one, so native video depth cannot expose the obscured sibling.
    val drawable = windows.filter { it.drawable }
    val visible = drawable.filterIndexed { index, window ->
        drawable.drop(index + 1).none { front ->
            (front.transientFor ?: owner) == (window.transientFor ?: owner) &&
                front.x == window.x &&
                front.y == window.y &&
                front.width == window.width &&
                front.height == window.height
        }
    }
    val children = visible.groupBy { it.transientFor ?: owner }
    val visited = mutableSetOf(owner)
    val parents = ArrayDeque<Long>()
    parents.add(owner)
    return buildList {
        while (parents.isNotEmpty()) {
            for (child in children[parents.removeFirst()].orEmpty()) {
                if (!visited.add(child.id)) continue
                add(child)
                parents.add(child.id)
            }
        }
    }
}

/**
 * Place a popup beside its owner with the same desktop-pixel offset and scale. The owner never
 * changes.
 *
 * [source] is the region of the desktop that the owner shows. [level] is the popup's place among
 * its siblings and brings each one slightly nearer. [viewHalfAngles] (radians) limits the popup to
 * the view. [panelAnchor] is a desktop pixel on a panel that the popup opens from. A [center] pane
 * takes the popup to its center instead.
 */
internal fun stickyMagnifier(
    owner: MagnifiedWindow,
    source: DesktopWindow,
    popup: DesktopWindow,
    viewer: Pose,
    level: Int = 0,
    viewHalfAngles: FloatArray? = null,
    panelAnchor: Pair<Float, Float>? = null,
    center: MagnifiedWindow? = null,
): MagnifiedWindow {
    val distance = ViewLayers.popupDistance(owner.layerDistanceM, level)
    val ratio = distance / owner.layerDistanceM
    val fitX =
        minOf(1f, (owner.sourceWidth.toFloat() / owner.sourceHeight) / (owner.width / owner.height))
    val fitY =
        minOf(1f, (owner.width / owner.height) / (owner.sourceWidth.toFloat() / owner.sourceHeight))
    val sx = owner.width * fitX / source.width
    val sy = owner.height * fitY / source.height
    val popupX = popup.x + popup.width * .5f
    val popupY = popup.y + popup.height * .5f
    val sourceX = source.x + source.width * .5f
    val sourceY = source.y + source.height * .5f
    val dx = (popupX - sourceX) * sx
    val dy = -(popupY - sourceY) * sy
    val width = popup.width * sx * ratio
    val height = popup.height * sy * ratio
    val scale =
        if (viewHalfAngles == null) 1f
        else {
            val fit =
                magnifiedWindow(
                    popup.id,
                    popup.width,
                    popup.height,
                    viewer,
                    viewHalfAngles[0],
                    viewHalfAngles[1],
                    owner.units,
                    owner.spherical,
                    layerDistanceM = distance,
                )
            minOf(1f, fit.width / width, fit.height / height)
        }
    val flat = floatArrayOf(dx, dy, 0f)
    if (panelAnchor != null) {
        // Anchor along the bar to the hovered task, independent of the preview's footprint.
        // Keep the perpendicular edge adjacent after fitting the preview to the view.
        if (source.width >= source.height) {
            flat[0] = (panelAnchor.first - sourceX) * sx
            flat[1] = (source.height * sy + height * scale) * .5f * (if (dy >= 0f) 1f else -1f)
        } else {
            flat[0] = (source.width * sx + width * scale) * .5f * (if (dx >= 0f) 1f else -1f)
            flat[1] = -(panelAnchor.second - sourceY) * sy
        }
    }
    val position =
        if (center != null)
            transformPoint(
                center.pose,
                center.mesh?.project(floatArrayOf(0f, 0f, 0f)) ?: floatArrayOf(0f, 0f, 0f),
            )
        else transformPoint(owner.pose, owner.mesh?.project(flat) ?: flat)
    val window =
        MagnifiedWindow(
            popup.id,
            Pose(position, owner.pose.rotation),
            width * scale,
            height * scale,
            popup.width,
            popup.height,
            owner.spherical,
            units = owner.units,
            fixed = true,
            desktopRotation = owner.pose.rotation,
            requestedPosition = position,
            layerDistanceM = distance,
        )
    return magnifierFrame(window, window, viewer, owner.units, true)
}
