package dev.floatdesk.client.workspace

import kotlin.math.max

internal fun deskLayout(monitors: List<Triple<String, Int, Int>>): MutableList<MonitorPlacement> {
    val widthM = 0.60f
    val gapM = 0.04f
    val z = -1.20f
    val count = monitors.size.toFloat()
    val span = if (monitors.isEmpty()) 0f else count * widthM + (count - 1f) * gapM
    var x = -span / 2f + widthM / 2f
    return monitors.map { (id, pxW, pxH) ->
        val aspect = max(pxW.toFloat() / max(pxH, 1).toFloat(), 0.1f)
        val placement = MonitorPlacement(
            logicalMonitorUuid = "monitor-$id",
            hostSourceId = id,
            pose = Pose(floatArrayOf(x, 0f, z)),
            physicalWidthM = widthM,
            physicalHeightM = widthM / aspect,
            curvature = 0f,
            pixelWidth = pxW,
            pixelHeight = pxH,
            preferredRefreshHz = 60,
        )
        x += widthM + gapM
        placement
    }.toMutableList()
}
