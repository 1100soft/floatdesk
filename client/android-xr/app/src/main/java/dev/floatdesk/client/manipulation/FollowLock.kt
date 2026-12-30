package dev.floatdesk.client.manipulation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import dev.floatdesk.client.surface.toRuntimePose
import dev.floatdesk.client.surface.toWorkspacePose
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.moveLayoutOrigin

/**
 * Keeps the workspace fixed relative to the head while the wearer holds it.
 *
 * [head], [monitors] and [origin] are the poses at the start, in the space of the workspace root.
 * With [wholeLayout] the origin moves and everything that belongs to it follows, otherwise only the
 * desktops.
 */
internal class FollowLock(
    val head: androidx.xr.runtime.math.Pose,
    val monitors: List<androidx.xr.runtime.math.Pose>,
    val origin: androidx.xr.runtime.math.Pose?,
    val wholeLayout: Boolean,
) {
    /** [file] moved by what the head has moved since the start. */
    fun advance(headNow: androidx.xr.runtime.math.Pose, file: WorkspaceFile): WorkspaceFile {
        val delta = headNow.compose(head.inverse)
        if (wholeLayout && origin != null)
            return file.moveLayoutOrigin(delta.compose(origin).toWorkspacePose())
        val current = file.layouts[file.activeLayout] ?: return file
        val moved =
            current
                .mapIndexed { index, monitor ->
                    val source = monitors.getOrNull(index) ?: monitor.pose.toRuntimePose()
                    monitor.copy(pose = delta.compose(source).toWorkspacePose())
                }
                .toMutableList()
        val layouts = file.layouts.toMutableMap()
        layouts[file.activeLayout] = moved
        return file.copy(layouts = layouts)
    }

    companion object {
        /** Hold the workspace in its present place relative to [head]. */
        fun capture(
            head: androidx.xr.runtime.math.Pose,
            file: WorkspaceFile,
            wholeLayout: Boolean = true,
        ): FollowLock {
            val monitors = file.layouts[file.activeLayout].orEmpty().map { it.pose.toRuntimePose() }
            return FollowLock(head, monitors, file.layoutOrigin?.toRuntimePose(), wholeLayout)
        }
    }
}
