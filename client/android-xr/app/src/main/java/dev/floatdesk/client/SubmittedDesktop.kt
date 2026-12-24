package dev.floatdesk.client

import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.workspace.Pose

internal data class SubmittedDesktop(
    val pose: Pose,
    val width: Float,
    val height: Float,
    val mesh: MonitorMesh?,
    val sourceMapping: ScreenPresentation? = null,
)
