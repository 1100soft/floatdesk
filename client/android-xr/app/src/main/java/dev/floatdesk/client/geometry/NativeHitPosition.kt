package dev.floatdesk.client.geometry

import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.PixelDensity

/** An input event position in pixels of its panel, converted to meters on the panel. */
internal fun eventMeters(point: Vector3, pixelDensity: PixelDensity): FloatArray {
    return floatArrayOf(
        pixelDensity.convertPixelsToMeters(point.x),
        pixelDensity.convertPixelsToMeters(point.y),
        pixelDensity.convertPixelsToMeters(point.z),
    )
}
