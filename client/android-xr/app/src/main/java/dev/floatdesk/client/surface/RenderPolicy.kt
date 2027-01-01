package dev.floatdesk.client.surface

/** Shared native surface and capture limits. */
internal object RenderPolicy {
    const val CustomMeshes = true
    const val SphericalDesktop = true
    const val GrabGuides = true
    const val CursorTopology = true
    const val WindowFps = 30

    /** Pictures per second of the desktop and the windows while the headset is very warm. */
    const val EasedFps = 15
    /** Largest window capture: a whole screen of 2560 by 1600 pixel for pixel. */
    const val WindowDimension = 4096
    const val WindowPixels = 4_194_304L
    /** Largest surface of a pane that fills its own canvas. */
    const val CanvasDimension = 2048
    const val CanvasPixels = 2_097_152L
}
