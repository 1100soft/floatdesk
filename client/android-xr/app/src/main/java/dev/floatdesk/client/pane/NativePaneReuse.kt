package dev.floatdesk.client.pane

import kotlin.math.abs

/** A live native canvas retains its triangle mesh across visibility and pose changes. */
internal fun sameNativePaneExtent(current: MagnifiedWindow?, requested: MagnifiedWindow): Boolean =
    current != null &&
        current.spherical == requested.spherical &&
        abs(current.width - requested.width) < .003f &&
        abs(current.height - requested.height) < .003f

/** Decide whether a live pane can retain its current native geometry. */
internal fun canReuseNativePane(
    hasSurface: Boolean,
    current: MagnifiedWindow?,
    requested: MagnifiedWindow,
    authored: Boolean,
    currentAuthoredSize: Pair<Int, Int>?,
    requestedAuthoredSize: Pair<Int, Int>?,
    childApertureFits: (() -> Boolean)?,
): Boolean =
    hasSurface &&
        when {
            childApertureFits != null -> childApertureFits()
            authored -> currentAuthoredSize == requestedAuthoredSize
            else -> sameNativePaneExtent(current, requested)
        }

/** Keep existing children on their native slots when others come, go or change order. */
internal fun <T : Any> retainedChildSlots(previous: List<T?>, children: List<T>): List<T?> {
    val remaining = children.toMutableSet()
    val slots = previous.map { it?.takeIf(remaining::remove) }.toMutableList()
    for (id in remaining) {
        val empty = slots.indexOf(null)
        if (empty < 0) slots.add(id) else slots[empty] = id
    }
    return slots
}

/** Retained canvases are sized before SceneCore applies the presentation scale. */
internal fun companionApertureSize(
    requestedWidth: Float,
    requestedHeight: Float,
    presentationScale: Float,
): Pair<Float, Float> = requestedWidth / presentationScale to requestedHeight / presentationScale

/** Give transient captures time to settle before committing a new canvas. */
internal fun transientPaneDelayMs(
    transient: Boolean,
    regionId: Long?,
    current: MagnifiedWindow?,
    requested: MagnifiedWindow,
): Long =
    when {
        !transient -> 0
        regionId == null -> 80
        current == null ||
            current.sourceWidth != requested.sourceWidth ||
            current.sourceHeight != requested.sourceHeight -> 320
        else -> 0
    }

/** Retained apertures require both custom video meshes and curved submitted geometry. */
internal fun usesRetainedPaneAperture(
    eligible: Boolean,
    spherical: Boolean,
    hasMesh: Boolean,
    customMeshes: Boolean,
): Boolean = eligible && spherical && hasMesh && customMeshes

/**
 * The side of the square canvas for a pane, in scene units. A child pane gets spare room, because
 * its size changes with its content.
 */
internal fun retainedPaneCanvasExtent(
    width: Float,
    height: Float,
    units: Float,
    child: Boolean,
): Float {
    val extent = maxOf(width, height)
    return if (child) maxOf(extent * 1.5f, units * 1.25f) else extent + .01f * units
}

/** Unfocused spherical meshes compress angular scale once the canvas diagonal exceeds this span. */
internal const val UnfocusedCanvasAngularSpan = 2.2f

/**
 * Fixed support panes keep spare transparent canvas so two-hand size changes do not replace a live
 * surface. Cap that canvas so the spare extent cannot shrink the aperture's apparent size.
 */
internal fun retainedResizablePaneCanvasExtent(
    width: Float,
    height: Float,
    units: Float,
    radius: Float = Float.POSITIVE_INFINITY,
): Float {
    val spare = maxOf(maxOf(width, height) * 2f, units * 1.25f)
    return minOf(spare, uncompressedCanvasExtent(radius))
}

/**
 * The side of the square canvas for a shell popup, in scene units. The next popup in the slot has
 * another size, and one that fits needs no new surface. The spare room is capped as for a resizable
 * pane, but the popup itself always fits.
 */
internal fun retainedPopupCanvasExtent(
    width: Float,
    height: Float,
    units: Float,
    radius: Float,
): Float =
    retainedPaneCanvasExtent(width, height, units, child = true)
        .coerceAtMost(uncompressedCanvasExtent(radius))
        .coerceAtLeast(retainedPaneCanvasExtent(width, height, units, child = false))

/** The largest square canvas at [radius] that shows its content at the true angular size. */
private fun uncompressedCanvasExtent(radius: Float): Float =
    if (!radius.isFinite() || radius <= 0f) Float.POSITIVE_INFINITY
    else UnfocusedCanvasAngularSpan * radius / kotlin.math.sqrt(2f)

/**
 * Pixels along each side of a retained canvas. Only the [pane] in its middle is drawn, so the
 * canvas needs as many more pixels as it has spare room. Otherwise the pane shows a window with
 * fewer pixels than the window has. [pane] and [canvas] are extents in the same unit, and
 * [panePixels] is what the pane should get, or null for the standard canvas.
 */
internal fun retainedCanvasPixels(pane: Float, canvas: Float, panePixels: Int?): Int {
    if (panePixels == null || !(pane > 0f) || !canvas.isFinite()) return RetainedCanvasPixels
    return (panePixels * canvas / pane)
        .coerceIn(RetainedCanvasPixels.toFloat(), MaxRetainedCanvasPixels.toFloat())
        .toInt() / 2 * 2
}

private const val RetainedCanvasPixels = 1448
/** Longer side of a resizable pane when its canvas is created: half a screen of 2560 pixels. */
internal const val ResizablePanePixels = 1280
/** Bounds the memory of a pane to about 26 MB per buffer. */
private const val MaxRetainedCanvasPixels = 2560

/**
 * Where the producer draws. [aperture] is the drawn part of the canvas, and with [transparentFit]
 * the rest stays transparent.
 */
internal data class PaneCaptureAperture(
    val transparentFit: Boolean,
    val aperture: Pair<Float, Float>?,
)

/** Give the producer the same canvas-local aperture used by the retained native pane. */
internal fun paneCaptureAperture(
    pane: MagnifiedWindow,
    canvas: MagnifiedWindow?,
    retainedAperture: Boolean,
    child: Boolean,
    resizable: Boolean = false,
): PaneCaptureAperture {
    val aperture =
        if ((child || resizable) && canvas != null)
            pane.width / canvas.width to pane.height / canvas.height
        else null
    return PaneCaptureAperture(retainedAperture, aperture)
}
