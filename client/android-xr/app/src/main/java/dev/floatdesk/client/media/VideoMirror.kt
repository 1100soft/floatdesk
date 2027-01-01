package dev.floatdesk.client.media

import android.view.Surface

/**
 * The part of the video that a pane shows, in normalized video coordinates from the top left.
 * [aspect] is the width of that part divided by its height, in host pixels. A crop without an area
 * means that there is nothing to show yet.
 */
internal data class VideoCrop(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val aspect: Float,
) {
    val empty
        get() = right <= left || bottom <= top
}

/**
 * An additional output of a compositor. All callbacks run on its GL thread while it draws, so they
 * must not wait for main. Lengths are shares of the output's width and height.
 */
internal data class VideoMirror
@JvmOverloads
constructor(
    val surface: Surface,
    /** Width of the frame left and right of the picture. */
    val padX: Float = 0f,
    /** Height of the frame above and below the picture. */
    val padY: Float = 0f,
    /** Whether the frame has the color of a pinned pane. */
    val pinned: Boolean = false,
    /** Width of the pane divided by its height, or 0 to stretch the picture over it. */
    val aspect: Float = 0f,
    /** Called first, with the presentation time of the video frame in microseconds. */
    val before: ((Long) -> Unit)? = null,
    /** Called when the frame has been handed to the display. */
    val presented: (() -> Unit)? = null,
    /** Null shows the whole video. */
    val crop: (() -> VideoCrop?)? = null,
    /** Lines and labels drawn over this output instead of those of the main output. */
    val ink: (() -> VideoAim)? = null,
    /** The output skips frames that come sooner than this after its last one. */
    val minFrameIntervalNs: (() -> Long)? = null,
    /** Leave the area around picture and frame transparent instead of filling it. */
    val transparentFit: Boolean = false,
    /** With [transparentFit]: size of the picture, if it is not to be fitted by [aspect]. */
    val aperture: Pair<Float, Float>? = null,
    /** Called with the screen mapping that the presented frame was drawn with. */
    val desktopMappingPresented: ((ScreenPresentation) -> Unit)? = null,
    /** Parts of the video to draw instead of one picture. Everything around them is transparent. */
    val tiles: (() -> List<VideoTile>)? = null,
)
