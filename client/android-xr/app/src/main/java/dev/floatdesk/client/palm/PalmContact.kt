package dev.floatdesk.client.palm

import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.dot
import dev.floatdesk.client.geometry.monitorRayHit
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.screenLocal
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.surface.dot
import dev.floatdesk.client.workspace.Pose

/**
 * A shown palm menu. [side] is the hand that carries it and [pose] the centre of the panel in scene
 * units, [unitsPerMeter] of them per metre.
 */
internal data class PalmPanelState(
    val side: String,
    val pose: Pose,
    val unitsPerMeter: Float = 1f,
    val page: PalmPage = PalmPage.MAIN,
    val customLayout: PalmCustomLayout? = null,
) {
    val widthM
        get() = PalmMenuLayout.widthM

    val heightM
        get() = PalmMenuLayout.heightM(page)

    val buttons
        get() = customLayout?.buttons(page) ?: PalmMenuLayout.buttons(page)
}

/** Where a tooltip is shown, in scene units. */
internal data class PalmTooltipPlacement(val pose: Pose, val width: Float, val height: Float) {
    fun contains(origin: FloatArray, direction: FloatArray): Boolean {
        val local = viewerInMonitor(origin, pose.position, pose.rotation)
        val end = viewerInMonitor(add(origin, direction), pose.position, pose.rotation)
        return monitorRayHit(local, subtract(end, local), width, height, null) != null
    }
}

/** Place the tooltip of [button] over its upper edge, just in front of the panel. */
internal fun palmTooltipPlacement(
    panel: PalmPanelState,
    button: PalmButton,
    label: String,
): PalmTooltipPlacement {
    val unit = panel.unitsPerMeter
    val width = panel.widthM * unit
    val height = panel.heightM * unit
    val tipH = PalmMenuLayout.tooltipHeightM * unit * .70f
    val tipW = minOf(width, maxOf(width * button.w * 1.7f, width * label.length * .022f))
    val x = (button.x + button.w * .5f - .5f) * width
    val y = (.5f - button.y) * height + tipH * .38f
    val pose =
        Pose(transformPoint(panel.pose, floatArrayOf(x, y, .003f * unit)), panel.pose.rotation)
    return PalmTooltipPlacement(pose, tipW, tipH)
}

/**
 * Where a ray from the front hits the panel, in fractions from its top left. A hit slightly outside
 * still counts.
 */
internal fun palmRayPoint(
    panel: PalmPanelState,
    origin: FloatArray,
    direction: FloatArray,
): FloatArray? {
    val local = viewerInMonitor(origin, panel.pose.position, panel.pose.rotation)
    val end = viewerInMonitor(add(origin, direction), panel.pose.position, panel.pose.rotation)
    val d = subtract(end, local)
    if (local[2] <= 0f || d[2] >= -.000001f) return null
    val t = -local[2] / d[2]
    val u = (local[0] + t * d[0]) / (panel.widthM * panel.unitsPerMeter) + .5f
    val v = .5f - (local[1] + t * d[1]) / (panel.heightM * panel.unitsPerMeter)
    return if (u in -.03f..1.03f && v in -.03f..1.03f) floatArrayOf(u, v) else null
}

/** Direct fingertip contact, independent of whether the system emits a pinch/click ray. */
internal class PalmPoke {
    private var previous: FloatArray? = null
    private var armed = false
    var latchedContact = false
        private set

    fun clear() {
        previous = null
        armed = false
        latchedContact = false
    }

    fun update(panel: PalmPanelState, tip: FloatArray?): PalmAction? {
        if (tip == null) {
            clear()
            return null
        }
        val local = screenLocal(panel.pose, tip).map { it / panel.unitsPerMeter }.toFloatArray()
        val before = previous
        previous = local
        if (local[2] > 0.025f) {
            armed = true
            latchedContact = false
        }
        if (!armed || before == null || before[2] <= 0.006f || local[2] > 0.006f) return null
        armed = false
        val t = ((before[2] - 0.006f) / (before[2] - local[2])).coerceIn(0f, 1f)
        val x = (before[0] + (local[0] - before[0]) * t) / panel.widthM + 0.5f
        val y = 0.5f - (before[1] + (local[1] - before[1]) * t) / panel.heightM
        val action =
            panel.buttons
                .firstOrNull { x in it.x..(it.x + it.w) && y in it.y..(it.y + it.h) }
                ?.action
        latchedContact = action != null
        return action
    }
}

/** Anatomical palm plane, with its sign taken from the tracked palm surface. */
internal fun palmNormal(
    wrist: FloatArray,
    middle: FloatArray,
    index: FloatArray,
    little: FloatArray,
    surface: FloatArray,
): FloatArray {
    val across = subtract(index, little)
    val along = subtract(middle, wrist)
    val normal =
        normalize3(
            floatArrayOf(
                across[1] * along[2] - across[2] * along[1],
                across[2] * along[0] - across[0] * along[2],
                across[0] * along[1] - across[1] * along[0],
            )
        )
    return if (dot(normal, surface) < 0f) normal.map { -it }.toFloatArray() else normal
}

/** Whether at least three fingers are extended. [span] is the width of the palm in metres. */
internal fun openPalm(wrist: FloatArray, tips: List<FloatArray>, span: Float): Boolean =
    span in 0.025f..0.15f &&
        tips.size == 4 &&
        tips.count { distance(it, wrist) > span * 1.35f } >= 3

/** Whether all fingertips are close to both the [wrist] and the [palm] centre. */
internal fun firmFist(
    wrist: FloatArray,
    palm: FloatArray,
    tips: List<FloatArray>,
    span: Float,
): Boolean =
    tips.size == 4 &&
        tips.all { distance(it, wrist) < span * 1.05f && distance(it, palm) < span * 0.70f }
