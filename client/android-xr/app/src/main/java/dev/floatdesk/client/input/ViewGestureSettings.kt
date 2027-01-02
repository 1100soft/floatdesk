package dev.floatdesk.client.input

/** The finger that meets the thumb in a view gesture. */
internal enum class ViewFinger {
    INDEX,
    MIDDLE,
    RING,
}

/**
 * User settings for panning and zooming the view, and for the gaze check that these gestures share
 * with Hand Mouse.
 *
 * With [gazeCheck] a pinch only starts something if the hand aims within [gazeCheckDegrees] of
 * where the wearer looks. [panSpeed] and [zoomSpeed] are multiples of the normal speed. Pulling the
 * hand closer zooms in, unless [pushToZoomIn] turns that around. With [zoomWithIndex] an index
 * pinch zooms while it pans. With [ringPinch] a ring pinch does both, also while Hand Mouse uses
 * the other fingers. [gazeCheckPalm] applies the check to the palm that opens the palm menu,
 * [gazeCheckFist] to the fist that starts Follow, and [gazeCheckAim] to what a hand does by aiming
 * alone: moving the free cursor of Hand Mouse, Aim to magnify and the marks of the window menus.
 * All use the same angle.
 */
internal data class ViewGestureSettings(
    val gazeCheck: Boolean = true,
    val gazeCheckDegrees: Float = 25f,
    val panSpeed: Float = 1f,
    val reversePan: Boolean = false,
    val zoomSpeed: Float = 1f,
    val pushToZoomIn: Boolean = false,
    val zoomWithIndex: Boolean = false,
    val gazeCheckPalm: Boolean = true,
    val gazeCheckAim: Boolean = true,
    val ringPinch: Boolean = true,
    val gazeCheckFist: Boolean = true,
) {
    /** These settings with every number inside its range. A saved file may hold anything. */
    fun bounded() =
        copy(
            gazeCheckDegrees = gazeCheckDegrees.within(GazeCheckRange, 25f),
            panSpeed = panSpeed.within(SpeedRange, 1f),
            zoomSpeed = zoomSpeed.within(SpeedRange, 1f),
        )

    /** These settings with the gestures as they come, and the gaze check as it is. */
    fun withDefaultMovement() =
        ViewGestureSettings(
            gazeCheck = gazeCheck,
            gazeCheckDegrees = gazeCheckDegrees,
            gazeCheckPalm = gazeCheckPalm,
            gazeCheckAim = gazeCheckAim,
            gazeCheckFist = gazeCheckFist,
        )

    /** These settings with the gaze check as it comes, and the gestures as they are. */
    fun withDefaultGazeCheck() =
        ViewGestureSettings().run {
            this@ViewGestureSettings.copy(
                gazeCheck = gazeCheck,
                gazeCheckDegrees = gazeCheckDegrees,
                gazeCheckPalm = gazeCheckPalm,
                gazeCheckAim = gazeCheckAim,
                gazeCheckFist = gazeCheckFist,
            )
        }

    private fun Float.within(range: ClosedFloatingPointRange<Float>, default: Float) =
        if (isFinite()) coerceIn(range) else default

    companion object {
        val GazeCheckRange = 10f..60f
        val SpeedRange = .25f..3f
    }
}
