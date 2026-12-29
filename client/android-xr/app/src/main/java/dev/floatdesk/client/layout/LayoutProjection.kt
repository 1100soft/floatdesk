package dev.floatdesk.client.layout

import dev.floatdesk.client.cursor.desktopChart
import dev.floatdesk.client.cursor.surfaceFootprint
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.WorkspaceChart
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.monitorProjectionCenter
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose

/**
 * The cursor map as the layout commands measure it: around the same desktop and with the same
 * footprints, but scaled so that a radian at the desktop is about 1. The origin is the desktop's
 * top left corner, and y points down.
 */
internal class LayoutMap(
    private val chart: WorkspaceChart,
    private val desktop: FocusRect,
    private val spherical: Boolean,
) {
    /** The rectangle of a surface at the desk-space [pose]. [screen] is set for a desktop. */
    fun bounds(
        pose: Pose,
        width: Float,
        height: Float,
        screen: MonitorPlacement? = null,
    ): FocusRect? =
        surfaceFootprint(
                chart,
                pose,
                width,
                height,
                if (spherical) curveCenter(width, height, screen) else null,
                FocusRect(0f, 0f, 1f, 1f),
                desktop,
            )
            ?.bounds

    /** The map position of the desk-space [point], or null if it has none. */
    fun position(point: FloatArray): Pair<Float, Float>? =
        chart.footprint(point, listOf(point))?.single()?.let { (u, v) ->
            u * desktop.right to v * desktop.bottom
        }

    /** The desk-space point at a map position, [range] scene units from the seat. */
    fun world(x: Float, y: Float, range: Float): FloatArray {
        val direction = chart.direction(x / desktop.right, y / desktop.bottom)
        return FloatArray(3) { chart.seat[it] + direction[it] * range }
    }
}

/** The map around [desktop] seen from [seat], or null if it cannot be seen from there. */
internal fun layoutMap(
    seat: FloatArray,
    origin: Pose,
    desktop: MonitorPlacement,
    spherical: Boolean,
): LayoutMap? {
    val width = desktop.physicalWidthM
    val height = desktop.physicalHeightM
    val chart =
        desktopChart(
            seat,
            origin,
            desktop.pose,
            width,
            height,
            if (spherical) curveCenter(width, height, desktop) else null,
        ) ?: return null
    val range = distance(seat, desktop.pose.position)
    return if (range <= .0001f) null
    else LayoutMap(chart, FocusRect(0f, 0f, width / range, height / range), spherical)
}

private fun curveCenter(width: Float, height: Float, screen: MonitorPlacement?) =
    monitorProjectionCenter(width, height, screen?.viewCenterU ?: .5f, screen?.viewCenterV ?: .5f)
