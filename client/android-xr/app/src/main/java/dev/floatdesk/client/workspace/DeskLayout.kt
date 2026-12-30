package dev.floatdesk.client.workspace

import kotlin.math.max

/**
 * The first layout for screens with these names and pixel sizes: side by side, equally wide, 1.2 m
 * ahead.
 */
internal fun deskLayout(monitors: List<Triple<String, Int, Int>>): MutableList<MonitorPlacement> {
    val widthM = 0.60f
    val gapM = 0.04f
    val z = -1.20f
    val count = monitors.size.toFloat()
    val span = if (monitors.isEmpty()) 0f else count * widthM + (count - 1f) * gapM
    var x = -span / 2f + widthM / 2f
    return monitors
        .map { (id, pxW, pxH) ->
            val aspect = max(pxW.toFloat() / max(pxH, 1).toFloat(), 0.1f)
            val placement =
                MonitorPlacement(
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
        }
        .toMutableList()
}

/**
 * Reconcile stable source identities without resetting poses when a display is added or removed.
 */
internal fun WorkspaceFile.reconcileMonitors(
    sources: List<Triple<String, Int, Int>>
): WorkspaceFile {
    val old = layouts[activeLayout].orEmpty()
    val defaults = deskLayout(sources)
    var right = old.maxOfOrNull { it.pose.position[0] + it.physicalWidthM * .5f } ?: -.34f
    val next =
        sources
            .mapIndexed { index, (id, w, h) ->
                val prior = old.firstOrNull { it.hostSourceId == id }
                if (prior != null)
                    prior.copy(
                        pixelWidth = w,
                        pixelHeight = h,
                        physicalHeightM = prior.physicalWidthM * h / w.coerceAtLeast(1),
                    )
                else {
                    val fresh = defaults[index]
                    val x = right + .04f + fresh.physicalWidthM * .5f
                    right = x + fresh.physicalWidthM * .5f
                    fresh.copy(pose = Pose(floatArrayOf(x, 0f, -1.2f)))
                }
            }
            .toMutableList()
    if (old == next) return this
    return copy(layouts = layouts.toMutableMap().also { it[activeLayout] = next })
}
