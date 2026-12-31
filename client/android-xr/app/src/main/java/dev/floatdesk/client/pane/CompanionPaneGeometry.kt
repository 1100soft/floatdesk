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
 * The center of a popup along one axis, in desktop pixels from the center of its owner.
 *
 * It is where the desktop has it, except that a gap to the owner is closed. A gap would show what
 * lies behind, and a pointer that crosses it leaves the menu. When the popup is shown smaller by
 * [scale], the edge at the owner stays, or else the popup's pixel nearest to [openedFrom].
 */
private fun attachedCenter(
    owner: Int,
    ownerSize: Int,
    popup: Int,
    popupSize: Int,
    openedFrom: Float,
    scale: Float,
): Float {
    val start = popup.coerceIn(owner - popupSize, owner + ownerSize)
    val end = start + popupSize
    val still =
        if (end <= owner) end.toFloat()
        else if (start >= owner + ownerSize) start.toFloat()
        else openedFrom.coerceIn(start.toFloat(), end.toFloat())
    return still + (start + popupSize * .5f - still) * scale - (owner + ownerSize * .5f)
}

/**
 * Place a popup beside its owner with the same desktop-pixel offset and scale. The owner never
 * changes.
 *
 * [source] is the region of the desktop that the owner shows. [level] is the popup's place among
 * its siblings and brings each one slightly nearer. [viewHalfAngles] (radians) limits the popup to
 * the view. [openedFrom] is the desktop pixel on the owner that the popup was opened from: the
 * popup then touches the owner, and shrinks towards that pixel. A [center] pane takes the popup to
 * its center instead.
 */
internal fun stickyMagnifier(
    owner: MagnifiedWindow,
    source: DesktopWindow,
    popup: DesktopWindow,
    viewer: Pose,
    level: Int = 0,
    viewHalfAngles: FloatArray? = null,
    openedFrom: Pair<Float, Float>? = null,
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
    if (openedFrom != null) {
        flat[0] =
            sx *
                attachedCenter(
                    source.x,
                    source.width,
                    popup.x,
                    popup.width,
                    openedFrom.first,
                    scale,
                )
        flat[1] =
            -sy *
                attachedCenter(
                    source.y,
                    source.height,
                    popup.y,
                    popup.height,
                    openedFrom.second,
                    scale,
                )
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
