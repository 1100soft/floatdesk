// The hand-over from a zoom preview to the mesh of the committed size.
package dev.floatdesk.client.desktop

import androidx.xr.runtime.math.Pose
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.surface.toWorkspacePose
import kotlin.math.abs

/** Scales closer than this share are the same. Native code may return a rounded one. */
private const val ScaleTolerance = .0001f

/** Growth after which the published geometry of a preview is rebuilt. */
private const val PublishedGrowth = .01f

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

    /** The pose and scale of the flat surface in the latest preview, or null when none is shown. */
    private var held: Pair<Pose, Float>? = null

    private var scaledMesh: MonitorMesh? = null
    private var scaledFrom: MonitorMesh? = null
    private var publishedStretch = 1f

    /**
     * Take over the [pose] and [scale] that Compose has given the flat surface. [fits] says that
     * the shape on display has the size of the placement. Returns whether the shape must stay as it
     * is, because a preview runs or Compose has not laid out its result yet.
     */
    fun follow(pose: Pose, scale: Float, previewing: Boolean, fits: Boolean): Boolean {
        if (previewing) {
            held = pose to scale
            return true
        }
        if (held == null) restScale = scale
        else if (abs(scale / restScale - 1f) > ScaleTolerance) return true else if (fits) end()
        return false
    }

    /** The surface has the shape of its placement again, or is gone. */
    fun end() {
        held = null
        scaledMesh = null
        scaledFrom = null
    }

    /** The pose to show the canvas at, where the flat surface has [current]. */
    fun pose(current: Pose): Pose = held?.first ?: current

    /** The scale to show the canvas at, where the flat surface has [current]. */
    fun scale(current: Float): Float = held?.second ?: current

    /**
     * What is on display, for a shape of [width] by [height] scene units on the flat surface with
     * this [pose]. A preview changes the scale in every frame, and scaling a mesh takes time, so
     * the size is up to [PublishedGrowth] behind.
     */
    fun geometry(pose: Pose, width: Float, height: Float, mesh: MonitorMesh?): SubmittedDesktop {
        val shown = held ?: return SubmittedDesktop(pose.toWorkspacePose(), width, height, mesh)
        val stretch = shown.second / restScale
        if (mesh !== scaledFrom || abs(stretch / publishedStretch - 1f) > PublishedGrowth) {
            publishedStretch = stretch
            scaledFrom = mesh
            scaledMesh = mesh?.uniformlyScaled(stretch)
        }
        return SubmittedDesktop(
            shown.first.toWorkspacePose(),
            width * publishedStretch,
            height * publishedStretch,
            scaledMesh,
        )
    }
}
