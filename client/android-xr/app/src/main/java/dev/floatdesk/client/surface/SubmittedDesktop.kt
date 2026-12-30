package dev.floatdesk.client.surface

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.workspace.Pose

/**
 * The geometry of a desktop as native code presents it now, which can differ from its placement.
 *
 * [pose] is in the space of the workspace root. [width] and [height] are in scene units. [mesh] is
 * null for a flat desktop. [sourceMapping] tells which part of the host desktop the visible frame
 * shows.
 */
internal data class SubmittedDesktop(
    val pose: Pose,
    val width: Float,
    val height: Float,
    val mesh: MonitorMesh?,
    val sourceMapping: ScreenPresentation? = null,
)
