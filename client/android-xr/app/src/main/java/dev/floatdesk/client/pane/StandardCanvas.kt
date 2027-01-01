// The canvas of a surface that is created before it is known what it will show: for the magnifiers
// and for the popup sheets.
package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.workspace.Pose
import kotlin.math.abs
import kotlin.math.sqrt

/** Side of a standard canvas divided by its distance from the eye. About 69 degrees of view. */
internal const val StandardCanvasSpan = 1.2f

/** The share of the canvas that a popup sheet or placeholder uses. The rest takes up rounding. */
internal const val StandardCanvasShare = .98f

/**
 * Pixels along each side of the canvas: 26 MB for each buffer, and 37 for each degree. A popup
 * sheet has stood for up to 2425 pixels of the desktop on the headset, and the one of a small
 * magnifier with a tall window for 3032. Text that is scaled down much is hard to read.
 */
internal const val StandardCanvasPixels = 2560

/** The widest canvas that still shows its content at the true angular size. */
private val WidestCanvasSpan = UnfocusedCanvasAngularSpan / sqrt(2f)

/** A scale this close to 1 is 1, so that a canvas made for a place is presented as it was made. */
private const val SameScale = .001f

/**
 * A pane for preparing a surface that has nothing to show yet. Only its distance matters, and
 * content at another one scales the surface.
 */
internal fun canvasPlaceholder(viewer: Pose, units: Float, distanceM: Float): MagnifiedWindow {
    val range = distanceM * units
    val position = transformPoint(viewer, floatArrayOf(0f, 0f, -range))
    val side = StandardCanvasSpan * StandardCanvasShare * range
    return MagnifiedWindow(
        0L,
        Pose(position, viewer.rotation),
        side,
        side,
        StandardCanvasPixels,
        StandardCanvasPixels,
        spherical = true,
        units = units,
        fixed = true,
        desktopRotation = viewer.rotation,
        requestedPosition = position,
        layerDistanceM = distanceM,
    )
}

/**
 * The side of the canvas for a magnifier, in scene units, at [radius] from the eye. It is the
 * standard one unless the magnifier is larger.
 */
internal fun magnifierCanvasExtent(
    width: Float,
    height: Float,
    units: Float,
    radius: Float,
): Float =
    (maxOf(width, height) + .01f * units).coerceIn(
        StandardCanvasSpan * radius,
        WidestCanvasSpan * radius,
    )

/**
 * Whether a magnifier of this size can use [canvas] at [scale]. One that is larger than the widest
 * canvas enlarges that canvas instead of getting another.
 */
internal fun magnifierCanvasFits(
    canvas: MagnifiedWindow,
    scale: Float,
    width: Float,
    height: Float,
    units: Float,
): Boolean {
    val radius = (canvas.mesh ?: return false).geometryRadius * scale
    return canvas.width * scale >= magnifierCanvasExtent(width, height, units, radius) * .999f
}

/** The scale that puts the canvas [canvas] at the distance of a pane at [pose]. */
internal fun magnifierCanvasScale(canvas: MagnifiedWindow, pose: Pose, viewer: Pose): Float {
    val scale = retainedPaneDepthScale(pose, viewer, canvas.mesh ?: return 1f)
    return if (abs(scale - 1f) < SameScale) 1f else scale
}
