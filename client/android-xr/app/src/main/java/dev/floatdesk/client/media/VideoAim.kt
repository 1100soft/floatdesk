package dev.floatdesk.client.media

import dev.floatdesk.client.cursor.VideoCursorGlow
import dev.floatdesk.client.geometry.FocusRect

/** Normalized top-left video coordinates. At most 256 colored border segments and two contacts. */
internal data class VideoAim
@JvmOverloads
constructor(
    val segments: FloatArray = floatArrayOf(),
    val contacts: FloatArray = floatArrayOf(),
    val thickness: Float = 2f,
    val opacity: Float = .18f,
    val colors: FloatArray = floatArrayOf(),
    val keyLabel: VideoKeyLabel? = null,
    val cursorGlow: VideoCursorGlow? = null,
)

/** A typed key and the window it goes to, in image coordinates from 0 to 1. */
internal data class VideoKeyLabel(val text: String, val bounds: FocusRect)

internal fun VideoAim.sameInk(other: VideoAim) =
    keyLabel == other.keyLabel &&
        cursorGlow == other.cursorGlow &&
        thickness == other.thickness &&
        opacity == other.opacity &&
        segments.contentEquals(other.segments) &&
        contacts.contentEquals(other.contacts) &&
        colors.contentEquals(other.colors)
