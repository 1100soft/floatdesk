// The math of panning and zooming the desktop outside Layout. Nothing here is saved: the results
// are temporary framings like the one of Focus.
package dev.floatdesk.client.desktop

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.dot
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.quaternionBetween
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.sphericalFlatPoint
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.pane.lateralHandDelta
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import kotlin.math.abs
import kotlin.math.pow

/** Hand movement in meters that doubles or halves the size at a zoom speed of 1. */
private const val ZoomTravelM = .1f

/** How many times faster than the hand the held point moves, as seen by the eye, at speed 1. */
private const val PanGain = 2f

/** Largest size of a zoomed desktop, as a multiple of its authored size. */
private const val MaxZoom = 8f

/** Least share of a flat desktop's normal in a direction that can still place it. */
private const val MinPlaneSlope = .1f

/** The desktop during a zoom: its pose in desk space, and the scale of its unchanged surface. */
internal data class DesktopPreview(val pose: Pose, val scale: Float)

/**
 * The desktop as it was when a view gesture took hold, and what the gesture may do with it.
 *
 * A view gesture frames the desktop as Focus does. The desktop keeps its orientation, and the point
 * in the middle of the view stays where it is in the room. Only which point of the image is there
 * changes, and the size.
 *
 * Everything is in desk space, in scene units. [contact] is the held point on the presented
 * surface. [mesh] is the presented curve, or null for a flat desktop. [authored] is the placement
 * outside any temporary framing.
 */
internal class ViewGrip(
    val placement: MonitorPlacement,
    val authored: MonitorPlacement,
    val eye: FloatArray,
    val contact: FloatArray,
    val mesh: MonitorMesh?,
) {
    /** The middle of the view: the place in the room that keeps its position. */
    val anchor = transformPoint(placement.pose, placement.flatCenter())

    /** How far the held point is from the middle on the flat image, in scene units. */
    val held = offsetTo(subtract(contact, eye)) ?: FloatArray(2)
}

/**
 * The desktop after the hand has moved from [handStart] to [hand] while it holds the desktop.
 *
 * The image slides as far across the view as the hand moves across the line of sight, times
 * [PanGain] and [speed]. A negative speed moves it the other way. The slide is measured along the
 * image and not as a direction from the eye. A direction turns ever more slowly and never past a
 * right angle, which would keep a pan from crossing an enlarged desktop.
 */
internal fun ViewGrip.panned(
    handStart: FloatArray,
    hand: FloatArray,
    speed: Float,
    unitsPerMeter: Float,
): MonitorPlacement = framed(1f, carried(handStart, hand, speed, unitsPerMeter))

/** How far the held point is from the middle of the view after that movement of the hand. */
private fun ViewGrip.carried(
    handStart: FloatArray,
    hand: FloatArray,
    speed: Float,
    unitsPerMeter: Float,
): FloatArray {
    val sight = subtract(contact, eye)
    val reach = distance(eye, handStart).coerceAtLeast(.1f * unitsPerMeter)
    val gain = distance(contact, eye) / reach * PanGain * speed
    val lateral = lateralHandDelta(subtract(hand, handStart), normalize3(sight))
    // Beside the middle the line of sight is slanted. Turn the movement to face the image there.
    val turn = quaternionBetween(sight, subtract(anchor, eye))
    val level = rotateVector(turn, lateral[0], lateral[1], lateral[2])
    val back = placement.pose.rotation.let { floatArrayOf(-it[0], -it[1], -it[2], it[3]) }
    val slide = rotateVector(back, level[0], level[1], level[2])
    return floatArrayOf(held[0] + slide[0] * gain, held[1] + slide[1] * gain)
}

/**
 * How many meters the hand has come closer, along the line of sight to the held point. This is
 * exactly the part of the movement that [panned] leaves out, so pulling the hand closer does not
 * move the image sideways.
 */
internal fun ViewGrip.pulledCloser(
    handStart: FloatArray,
    hand: FloatArray,
    unitsPerMeter: Float,
): Float = -dot(subtract(hand, handStart), normalize3(subtract(contact, eye))) / unitsPerMeter

/** The desktop panned like [panned] and zoomed by [factor] around the point that the hand holds. */
internal fun ViewGrip.pannedAndZoomed(
    handStart: FloatArray,
    hand: FloatArray,
    speed: Float,
    unitsPerMeter: Float,
    factor: Float,
): MonitorPlacement = framed(factor, carried(handStart, hand, speed, unitsPerMeter))

/** How many times as large as the held desktop [next] is. */
internal fun ViewGrip.growth(next: MonitorPlacement): Float =
    next.physicalWidthM / placement.physicalWidthM

/**
 * How the unchanged surface shows [next] while the hand still holds it: slid until the same point
 * is in the middle of the view, and then scaled around that middle. Null when the present curve
 * cannot slide that far.
 */
internal fun ViewGrip.previewOf(next: MonitorPlacement): DesktopPreview? {
    val slid =
        centered(
            placement.physicalWidthM,
            placement.physicalHeightM,
            next.viewCenterU,
            next.viewCenterV,
        )
    if (mesh?.standsInFor(slid) == false) return null
    val fit = mesh?.fitTo(slid) ?: CanvasFit(slid.pose.position, slid.pose.rotation)
    val factor = growth(next)
    return DesktopPreview(
        Pose(FloatArray(3) { anchor[it] + (fit.position[it] - anchor[it]) * factor }, fit.rotation),
        factor,
    )
}

/**
 * Where the held point of the image is in desk space while the desktop is shown as [preview]. The
 * published geometry of a preview is not exact enough for this, because its size is a little
 * behind.
 */
internal fun ViewGrip.heldIn(preview: DesktopPreview): FloatArray {
    val local = viewerInMonitor(contact, placement.pose.position, placement.pose.rotation)
    return transformPoint(preview.pose, FloatArray(3) { local[it] * preview.scale })
}

/**
 * How far a flat image point is from the middle of the view when it is seen in this [direction]
 * from the eye, or null when a flat desktop does not reach that far.
 */
private fun ViewGrip.offsetTo(direction: FloatArray): FloatArray? {
    val back = placement.pose.rotation.let { floatArrayOf(-it[0], -it[1], -it[2], it[3]) }
    if (mesh != null) {
        val point =
            sphericalFlatPoint(mesh, rotateVector(back, direction[0], direction[1], direction[2]))
                ?: return null
        return floatArrayOf(point[0] - mesh.center[0], point[1] - mesh.center[1])
    }
    val normal = rotateVector(placement.pose.rotation, 0f, 0f, 1f)
    val unit = normalize3(direction)
    val slope = dot(unit, normal)
    val depth = dot(subtract(anchor, eye), normal)
    if (abs(slope) < MinPlaneSlope || slope * depth <= 0f) return null
    val fromAnchor = FloatArray(3) { eye[it] + unit[it] * (depth / slope) - anchor[it] }
    return rotateVector(back, fromAnchor[0], fromAnchor[1], fromAnchor[2]).copyOf(2)
}

/**
 * The desktop [factor] times as large, with the held point at this [offset] from the middle of the
 * view. The middle never leaves the image, so the desktop cannot be lost.
 */
private fun ViewGrip.framed(factor: Float, offset: FloatArray): MonitorPlacement {
    val width = placement.physicalWidthM * factor
    val height = placement.physicalHeightM * factor
    return centered(
        width,
        height,
        (placement.viewCenterU + held[0] / placement.physicalWidthM - offset[0] / width).coerceIn(
            0f,
            1f,
        ),
        (placement.viewCenterV - held[1] / placement.physicalHeightM + offset[1] / height).coerceIn(
            0f,
            1f,
        ),
    )
}

/** The desktop at this size with the image point ([u], [v]) in the middle of the view. */
private fun ViewGrip.centered(width: Float, height: Float, u: Float, v: Float): MonitorPlacement {
    val next =
        placement.copy(
            physicalWidthM = width,
            physicalHeightM = height,
            viewCenterU = u,
            viewCenterV = v,
            freePose = true,
        )
    val center = next.flatCenter()
    val shift = rotateVector(placement.pose.rotation, center[0], center[1], 0f)
    return next.copy(pose = Pose(subtract(anchor, shift), placement.pose.rotation))
}

/**
 * Size factor for a hand that has moved [towardM] meters toward the wearer, which enlarges the
 * desktop unless [push] says that moving away does.
 */
internal fun zoomFactor(towardM: Float, speed: Float, push: Boolean): Float =
    2f.pow((if (push) -towardM else towardM) * speed / ZoomTravelM)

/**
 * [factor] limited so that the desktop is never smaller than authored, or than it was, and never
 * larger than [MaxZoom].
 */
internal fun ViewGrip.boundedZoom(factor: Float): Float {
    val zoom = placement.physicalWidthM / authored.physicalWidthM
    if (!factor.isFinite() || !zoom.isFinite() || zoom <= 0f) return 1f
    return factor.coerceIn(minOf(1f, 1f / zoom), maxOf(1f, MaxZoom / zoom))
}

/** The unchanged surface scaled around the held point, which stands in for the zoomed desktop. */
internal fun ViewGrip.zoomPreview(factor: Float): DesktopPreview =
    DesktopPreview(
        Pose(
            FloatArray(3) { contact[it] + (placement.pose.position[it] - contact[it]) * factor },
            placement.pose.rotation,
        ),
        factor,
    )

/** The desktop zoomed by [factor], with the held point where it was. */
internal fun ViewGrip.zoomed(factor: Float): MonitorPlacement = framed(factor, held)
