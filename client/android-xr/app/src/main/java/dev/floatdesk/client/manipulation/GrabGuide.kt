package dev.floatdesk.client.manipulation

import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.surface.distance

/**
 * What the guides of a two-handed grab show, in the space of the workspace root.
 *
 * [contacts] are the held points on the surface and [pinches] the same points in the miniature
 * between the hands, both in the order left, right. [corners] and [outline] draw the miniature; the
 * outline follows the curve. [eye] is the viewer, if known.
 */
internal data class GrabGuide(
    val corners: List<FloatArray>,
    val contacts: List<FloatArray>,
    val pinches: List<FloatArray>,
    val unitsPerMeter: Float,
    val eye: FloatArray? = null,
    val outline: List<FloatArray> = corners,
)

/** Lift only the visible decoration, along its view ray, without moving the logical held pixel. */
internal fun visibleGrabContact(
    contact: FloatArray,
    eye: FloatArray?,
    unitsPerMeter: Float,
): FloatArray {
    if (eye == null) return contact
    val delta = FloatArray(3) { eye[it] - contact[it] }
    val range = kotlin.math.sqrt(delta.sumOf { (it * it).toDouble() }).toFloat()
    if (range < 1e-6f) return contact
    val offset = minOf(0.008f * unitsPerMeter, range * 0.01f)
    return FloatArray(3) { contact[it] + delta[it] * offset / range }
}

/** Clear a desktop triangle on this sightline, then lift the visible endpoint slightly. */
internal fun visiblePaneBeamContact(
    contact: FloatArray,
    eye: FloatArray?,
    units: Float,
    desktopDepth: Float?,
): FloatArray {
    if (eye == null || desktopDepth == null) return visibleGrabContact(contact, eye, units)
    val range = distance(eye, contact)
    if (desktopDepth >= range || range < 1e-6f) return visibleGrabContact(contact, eye, units)
    val onDesktop = FloatArray(3) { eye[it] + (contact[it] - eye[it]) * desktopDepth / range }
    return visibleGrabContact(onDesktop, eye, units)
}

/** Keep the projected position while moving a guide clear of the desktop triangles. */
internal fun foregroundGuidePoint(
    point: FloatArray,
    eye: FloatArray?,
    units: Float,
    desktopRange: Float?,
): FloatArray {
    if (eye == null || desktopRange == null) return point
    val distance = distance(point, eye)
    val limit =
        (desktopRange - maxOf(.035f * units, desktopRange * .08f)).coerceAtLeast(.05f * units)
    if (distance <= limit || !distance.isFinite()) return point
    return FloatArray(3) { eye[it] + (point[it] - eye[it]) * limit / distance }
}

/** Keep foreground glow centers on the original sightline, with clearance from video. */
internal fun foregroundGlowPoint(
    point: FloatArray,
    eye: FloatArray,
    units: Float,
    desktopRange: Float?,
): FloatArray =
    visibleGrabContact(
        foregroundGuidePoint(point, eye, units, desktopRange?.times(.88f)),
        eye,
        units,
    )
