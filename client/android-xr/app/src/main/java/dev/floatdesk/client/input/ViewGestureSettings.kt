package dev.floatdesk.client.input

/**
 * User settings for panning and zooming the view, and for the gaze check that these gestures share
 * with Hand Mouse.
 *
 * With [gazeCheck] a pinch only starts something if the hand aims within [gazeCheckDegrees] of
 * where the wearer looks. [panSpeed] is the angle the desktop turns for one degree of hand
 * movement. Moving the hand by [zoomTravelM] meters doubles or halves the size.
 */
internal data class ViewGestureSettings(
    val gazeCheck: Boolean = true,
    val gazeCheckDegrees: Float = 25f,
    val panSpeed: Float = 1f,
    val reversePan: Boolean = false,
    val zoomTravelM: Float = .15f,
    val reverseZoom: Boolean = false,
) {
    /** These settings with every number inside its range. A saved file may hold anything. */
    fun bounded() =
        copy(
            gazeCheckDegrees = gazeCheckDegrees.within(GazeCheckRange, 25f),
            panSpeed = panSpeed.within(PanSpeedRange, 1f),
            zoomTravelM = zoomTravelM.within(ZoomTravelRange, .15f),
        )

    private fun Float.within(range: ClosedFloatingPointRange<Float>, default: Float) =
        if (isFinite()) coerceIn(range) else default

    companion object {
        val GazeCheckRange = 10f..60f
        val PanSpeedRange = .25f..3f
        val ZoomTravelRange = .05f..(.4f)
    }
}
