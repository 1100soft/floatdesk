// The hand-over from a zoom preview to the mesh of the committed size.
package dev.floatdesk.client.desktop

import androidx.xr.runtime.math.Pose

/**
 * Remembers how a zoom preview shows the desktop's surface.
 *
 * During the preview Compose scales the flat surface, and the curved canvas copies it. On release
 * Compose places the flat surface at its final size at once, but the canvas still has the old mesh.
 * It keeps the last preview until native code accepts the new mesh. Without that the desktop would
 * flash at its old size.
 */
internal class CanvasPreview {
    /** The scale of the flat surface outside a preview. */
    private var restScale = 1f

    /** The pose of the flat surface in the latest preview, or null when none is on display. */
    var pose: Pose? = null
        private set

    private var scale = 1f

    val holding
        get() = pose != null

    /** How many times larger than its mesh the surface appears. */
    val stretch
        get() = if (holding) scale / restScale else 1f

    /** The flat surface has this [pose] and [scale] in the current preview. */
    fun show(pose: Pose, scale: Float) {
        this.pose = pose
        this.scale = scale
    }

    /** Whether Compose still shows the preview although it has ended. */
    fun awaitsLayout(scale: Float) = holding && scale != restScale

    /** No preview is on display, and the flat surface has this [scale]. */
    fun rest(scale: Float) {
        pose = null
        restScale = scale
    }
}
