package dev.floatdesk.client.desktop

import dev.floatdesk.client.geometry.VideoCutout
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.desktopForegroundCutouts
import dev.floatdesk.client.surface.SubmittedDesktop
import dev.floatdesk.client.workspace.Pose

/** Shortest time between two calculations for the same panes, while only the viewer moves. */
private const val CUTOUT_INTERVAL_MS = 120L

/**
 * The holes in a curved desktop under the panes in front of it. The compositor cannot order the two
 * videos by depth, so the desktop leaves out what a pane covers.
 */
internal class DesktopCutouts {
    private var pose: Pose? = null
    private var panes = emptyList<MagnifiedWindow>()
    private var cutouts = emptyList<VideoCutout>()
    private var calculatedAt = 0L

    /**
     * The holes for [covering], the panes that are visible, as seen from [eye]. Both and the
     * [desktop] itself are what native code presents now, not what is wanted.
     */
    fun update(
        desktop: SubmittedDesktop?,
        eye: FloatArray?,
        covering: List<MagnifiedWindow>,
        now: Long,
    ): List<VideoCutout> {
        val mesh = desktop?.mesh
        if (mesh == null || eye == null || covering.isEmpty()) return clear()
        val current = desktop.pose
        val samePose =
            pose?.let {
                it.position.contentEquals(current.position) &&
                    it.rotation.contentEquals(current.rotation)
            } == true
        if (!samePose || panes != covering || now - calculatedAt >= CUTOUT_INTERVAL_MS) {
            cutouts = desktopForegroundCutouts(current, eye, covering, mesh)
            pose = current
            panes = covering
            calculatedAt = now
        }
        return cutouts
    }

    /** Close all holes. */
    fun clear(): List<VideoCutout> {
        cutouts = emptyList()
        pose = null
        panes = emptyList()
        return cutouts
    }
}
