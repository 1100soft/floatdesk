package dev.floatdesk.client.cursor

import dev.floatdesk.client.geometry.FocusRect

/**
 * Where the host reports the cursor: on surface [key] at the fraction [u], [v], at [x], [y] in the
 * map, and at [sourceX], [sourceY] in host pixels.
 */
internal data class CursorLocation(
    val key: String,
    val u: Float,
    val v: Float,
    val x: Float,
    val y: Float,
    val sourceX: Float = x,
    val sourceY: Float = y,
)

/** Cursor pixels are authoritative for the marker. The logical map still owns its pane key. */
internal fun cursorSourceUv(
    location: CursorLocation,
    x: Float,
    y: Float,
    width: Float,
    height: Float,
): Pair<Float, Float>? {
    if (width <= 0f || height <= 0f || !location.sourceX.isFinite() || !location.sourceY.isFinite())
        return null
    return ((location.sourceX - x) / width).coerceIn(0f, 1f) to
        ((location.sourceY - y) / height).coerceIn(0f, 1f)
}

/** A glow around the cursor. All values are fractions of the video. */
internal data class VideoCursorGlow(
    val u: Float,
    val v: Float,
    val radiusU: Float,
    val radiusV: Float,
)

/** Keep the glow's angular radius consistent when the video aperture is resized. */
internal fun videoCursorGlow(
    uv: Pair<Float, Float>,
    rect: FocusRect,
    width: Float,
    height: Float,
    range: Float,
): VideoCursorGlow? {
    if (!range.isFinite() || range <= 0f || width <= 0f || height <= 0f) return null
    val w = rect.right - rect.left
    val h = rect.bottom - rect.top
    val radius = range * .018f
    return VideoCursorGlow(
        rect.left + uv.first * w,
        rect.top + uv.second * h,
        radius * w / width,
        radius * h / height,
    )
}
