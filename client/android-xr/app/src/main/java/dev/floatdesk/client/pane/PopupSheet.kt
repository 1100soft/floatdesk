// The geometry of a popup sheet: one transparent surface that shows a whole chain of menus.
package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.quaternionBetween
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.sphericalCrop
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.PopupSheetArea
import dev.floatdesk.client.surface.SubmittedPane
import dev.floatdesk.client.workspace.Pose
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Side of a sheet's canvas divided by its distance from the eye. About 69 degrees of view. */
private const val CanvasSpan = 1.2f

/** The share of the canvas that the sheet uses. The rest takes up rounding. */
internal const val PopupSheetShare = .98f

/**
 * Pixels along each side of the canvas: 26 MB for each buffer, and only while menus are shown. On
 * the headset most sheets have stood for up to 2425 pixels of the desktop, and the one of a small
 * magnifier with a tall window for 3032. Text that is scaled down much is hard to read.
 */
internal const val PopupSheetPixels = 2560

/** The area of the desktop that a sheet stands for, and the square pane that shows it. */
internal data class PopupSheet(val pane: MagnifiedWindow, val area: PopupSheetArea)

/**
 * The sheet for the menus [shown] of the capture [ownerId].
 *
 * [anchor] is the pane that the first menu, [first], would have by itself. The sheet puts this menu
 * there, and all others where the desktop has them relative to it. While the same menu comes first,
 * [previous] is the area that the sheet has now. It is kept as long as every menu fits, because
 * another area moves the surface. If the menus need more room than the sheet has, all are shown
 * smaller.
 */
internal fun popupSheet(
    ownerId: Long,
    anchor: MagnifiedWindow,
    first: DesktopWindow,
    shown: List<DesktopWindow>,
    withOwner: Boolean,
    viewer: Pose,
    previous: PopupSheetArea? = null,
): PopupSheet {
    val range = distance(anchor.pose.position, viewer.position)
    val side = CanvasSpan * PopupSheetShare * range
    val all = shown + first
    val left = all.minOf { it.x }
    val top = all.minOf { it.y }
    val right = all.maxOf { it.x + it.width }
    val bottom = all.maxOf { it.y + it.height }
    val wanted =
        maxOf((side * first.width / anchor.width).toInt(), right - left, bottom - top)
            .coerceAtLeast(1)
    val kept = previous?.takeIf {
        it.withOwner == withOwner &&
            abs(it.width - wanted) <= wanted * .02f &&
            it.x <= left &&
            it.y <= top &&
            it.x + it.width >= right &&
            it.y + it.height >= bottom
    }
    val firstX = first.x + first.width * .5f
    val firstY = first.y + first.height * .5f
    val area =
        kept
            ?: PopupSheetArea(
                (firstX - wanted * .5f).roundToInt().coerceIn(right - wanted, left),
                (firstY - wanted * .5f).roundToInt().coerceIn(bottom - wanted, top),
                wanted,
                wanted,
                withOwner,
            )
    val scale = side / area.width
    val pose =
        poseAround(
            anchor.pose,
            viewer,
            (area.x + area.width * .5f - firstX) * scale,
            (firstY - area.y - area.height * .5f) * scale,
        )
    val pane =
        anchor.copy(
            id = ownerId,
            pose = pose,
            width = side,
            height = side,
            sourceWidth = area.width,
            sourceHeight = area.height,
            mesh = null,
            requestedPosition = pose.position,
            desktopRotation = pose.rotation,
        )
    return PopupSheet(pane, area)
}

/**
 * [pose] after a move by [x] and [y] scene units along its own axes on the sphere around [viewer],
 * turned to face the viewer as before.
 */
private fun poseAround(pose: Pose, viewer: Pose, x: Float, y: Float): Pose {
    val length = sqrt(x * x + y * y)
    if (length < .0001f) return pose
    val ray = subtract(pose.position, viewer.position)
    val range = distance(pose.position, viewer.position)
    val along = rotateVector(pose.rotation, x / length, y / length, 0f)
    val angle = length / range
    val moved =
        FloatArray(3) { (ray[it] * cos(angle) + along[it] * range * sin(angle)) }
            .let { turned ->
                FloatArray(3) { turned[it] * range / distance(turned, FloatArray(3)) }
            }
    return Pose(
        add(viewer.position, moved),
        multiplyQuaternion(quaternionBetween(ray, moved), pose.rotation),
    )
}

/**
 * A pane for preparing a sheet before there is a menu. Only its distance matters, and a later sheet
 * at another one scales the surface.
 */
internal fun popupSheetPlaceholder(viewer: Pose, units: Float, distanceM: Float): MagnifiedWindow {
    val range = distanceM * units
    val position = transformPoint(viewer, floatArrayOf(0f, 0f, -range))
    val side = CanvasSpan * PopupSheetShare * range
    return MagnifiedWindow(
        0L,
        Pose(position, viewer.rotation),
        side,
        side,
        PopupSheetPixels,
        PopupSheetPixels,
        spherical = true,
        units = units,
        fixed = true,
        desktopRotation = viewer.rotation,
        requestedPosition = position,
        layerDistanceM = distanceM,
    )
}

/** The pane of one menu on a presented [sheet], with the surface that the sheet has there. */
internal fun popupOnSheet(
    sheet: MagnifiedWindow,
    area: PopupSheetArea,
    window: DesktopWindow,
): MagnifiedWindow? {
    val mesh = sheet.mesh ?: return null
    val scaleX = sheet.width / area.width
    val scaleY = sheet.height / area.height
    val width = window.width * scaleX
    val height = window.height * scaleY
    val (crop, frame) =
        mesh.sphericalCrop(
            (window.x + window.width * .5f - area.x - area.width * .5f) * scaleX,
            (area.y + area.height * .5f - window.y - window.height * .5f) * scaleY,
            width,
            height,
        )
    val pose =
        Pose(
            transformPoint(sheet.pose, frame.position),
            multiplyQuaternion(sheet.pose.rotation, frame.rotation),
        )
    return sheet.copy(
        id = window.id,
        pose = pose,
        width = width,
        height = height,
        sourceWidth = window.width,
        sourceHeight = window.height,
        mesh = crop,
        requestedPosition = pose.position,
        desktopRotation = pose.rotation,
    )
}

/** Where [window] lies on the flat [sheet], as its left, top, right and bottom edge. */
internal fun popupInputArea(
    sheet: MagnifiedWindow,
    area: PopupSheetArea,
    window: DesktopWindow,
): FloatArray {
    val place = area.place(window)
    return floatArrayOf(
        (place.left - .5f) * sheet.width,
        (.5f - place.top) * sheet.height,
        (place.right - .5f) * sheet.width,
        (.5f - place.bottom) * sheet.height,
    )
}

/** A place on a sheet as a place on the topmost menu there, or null between the menus. */
internal fun popupAt(
    panes: List<SubmittedPane>,
    area: PopupSheetArea,
    uv: Pair<Float, Float>,
): Pair<SubmittedPane, Pair<Float, Float>>? {
    val x = area.x + uv.first * area.width
    val y = area.y + uv.second * area.height
    return panes.asReversed().firstNotNullOfOrNull { pane ->
        val source = pane.source ?: return@firstNotNullOfOrNull null
        val u = (x - source.left) / (source.right - source.left)
        val v = (y - source.top) / (source.bottom - source.top)
        if (u in 0f..1f && v in 0f..1f) pane to (u to v) else null
    }
}

/** [place], given as shares of the sheet, in an output that shows the sheet in [sheet]. */
internal fun popupOutputRect(place: FocusRect, sheet: FocusRect): FocusRect {
    fun x(value: Float) = sheet.left + value * (sheet.right - sheet.left)
    fun y(value: Float) = sheet.top + value * (sheet.bottom - sheet.top)
    return FocusRect(x(place.left), y(place.top), x(place.right), y(place.bottom))
}
