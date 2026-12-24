package dev.floatdesk.client.surface

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.workspace.Pose

internal data class SubmittedDesktop(
    val pose: Pose,
    val width: Float,
    val height: Float,
    val mesh: MonitorMesh?,
    val sourceMapping: ScreenPresentation? = null,
)
