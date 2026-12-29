package dev.floatdesk.client.toolbar

import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.facingMagnifierRotation
import dev.floatdesk.client.pane.paneFrontRadius
import dev.floatdesk.client.pane.surfaceRayDistance
import dev.floatdesk.client.workspace.Pose
import kotlin.math.abs

/**
 * The space just above a target's top edge: a gaze target while highlighted, then the toolbar's
 * place. Lengths are in scene units.
 */
internal data class ToolbarStrip(
    val pose: Pose,
    val width: Float,
    val height: Float,
    val cell: Float,
    val gap: Float,
    val magnifier: Boolean,
) {
    fun contains(origin: FloatArray, direction: FloatArray) =
        surfaceRayDistance(pose, width, height, null, origin, direction) != null

    /** The one-icon highlight at the strip centre, with a little margin for gaze jitter. */
    fun containsMarker(origin: FloatArray, direction: FloatArray) =
        surfaceRayDistance(pose, cell * 1.6f, cell * 1.6f, null, origin, direction) != null
}

/** Fit the full menu hit rectangle inside the foreground radius, preserving its view angles. */
internal fun ToolbarStrip.insideViewSphere(
    eye: FloatArray,
    radius: Float?,
    units: Float,
): ToolbarStrip {
    if (radius == null) return this
    val local = viewerInMonitor(eye, pose.position, pose.rotation)
    val x = kotlin.math.abs(local[0]) + width * .5f
    val y = kotlin.math.abs(local[1]) + height * .5f
    val extent = kotlin.math.sqrt(x * x + y * y + local[2] * local[2])
    val clearance = minOf(.065f * units, radius * .3f)
    val scale = ((radius - clearance) / extent.coerceAtLeast(.001f)).coerceAtMost(1f)
    return copy(
        pose =
            pose.copy(position = FloatArray(3) { eye[it] + (pose.position[it] - eye[it]) * scale }),
        width = width * scale,
        height = height * scale,
        cell = cell * scale,
        gap = gap * scale,
    )
}

/** Fit the menu ahead of the desktop and presented panes whose outlines overlap its view. */
internal fun ToolbarStrip.inFrontOfPanes(
    viewer: Pose,
    panes: List<MagnifiedWindow>,
    units: Float,
    desktopRadius: Float? = null,
): ToolbarStrip {
    val eye = viewerInMonitor(viewer.position, pose.position, pose.rotation)
    val limit =
        panes
            .mapNotNull { pane ->
                val outline =
                    pane.mesh?.takeUnless { it.planar }?.outline
                        ?: listOf(
                            floatArrayOf(-pane.width * .5f, -pane.height * .5f, 0f),
                            floatArrayOf(pane.width * .5f, -pane.height * .5f, 0f),
                            floatArrayOf(-pane.width * .5f, pane.height * .5f, 0f),
                            floatArrayOf(pane.width * .5f, pane.height * .5f, 0f),
                        )
                val local = outline.map {
                    viewerInMonitor(transformPoint(pane.pose, it), pose.position, pose.rotation)
                }
                val visible = local.count { (eye[2] - it[2]) * eye[2] > 0f }
                if (visible == 0) return@mapNotNull null
                val overlaps =
                    visible != local.size ||
                        run {
                            val projected = local.map { point ->
                                val t = eye[2] / (eye[2] - point[2])
                                eye[0] + (point[0] - eye[0]) * t to eye[1] + (point[1] - eye[1]) * t
                            }
                            projected.minOf { it.first } <= width * .5f &&
                                projected.maxOf { it.first } >= -width * .5f &&
                                projected.minOf { it.second } <= height * .5f &&
                                projected.maxOf { it.second } >= -height * .5f
                        }
                if (overlaps) paneFrontRadius(pane, viewer).takeIf { it.isFinite() && it > 0f }
                else null
            }
            .minOrNull()
    return insideViewSphere(viewer.position, listOfNotNull(limit, desktopRadius).minOrNull(), units)
}

/** Keep every corner ahead of both the desktop and the window that opened the grid. */
internal fun ToolbarStrip.gridInFrontOf(
    viewer: Pose,
    desktopRadius: Float?,
    owner: MagnifiedWindow?,
    units: Float,
): ToolbarStrip {
    val ownerRadius =
        owner?.let { paneFrontRadius(it, viewer) }?.takeIf { it.isFinite() && it > 0f }
    val limit =
        when {
            ownerRadius == null -> desktopRadius
            desktopRadius == null -> ownerRadius
            else -> minOf(ownerRadius, desktopRadius)
        }
    val mesh = owner?.mesh?.takeUnless { it.planar }
    val aligned =
        if (mesh != null) {
            val center = transformPoint(owner.pose, mesh.eye)
            copy(
                pose =
                    pose.copy(
                        rotation =
                            facingMagnifierRotation(pose.position, Pose(center), pose.rotation)
                    )
            )
        } else this
    return aligned.insideViewSphere(viewer.position, limit, units)
}

/**
 * [anchor] is the centre of the target's top edge; the strip is exactly where the toolbar opens.
 */
internal fun toolbarStrip(anchor: Pose, cell: Float, magnifier: Boolean): ToolbarStrip {
    val ratio = WindowMenuLayout.gapM / WindowMenuLayout.cellM
    val gap = cell * ratio
    val height = WindowMenuLayout.toolbarHeight(ratio) * cell
    val width = WindowMenuLayout.toolbarWidth(magnifier, ratio) * cell
    return ToolbarStrip(
        Pose(transformPoint(anchor, floatArrayOf(0f, gap + height * .5f, 0f)), anchor.rotation),
        width,
        height,
        cell,
        gap,
        magnifier,
    )
}

/** The snap grid that opens below this toolbar, under its snap button. */
internal fun ToolbarStrip.snapGrid(
    magnifierBar: Boolean,
    viewer: Pose?,
    desktopRadius: Float?,
    owner: () -> MagnifiedWindow?,
    occluders: () -> List<MagnifiedWindow>,
    units: Float,
): ToolbarStrip {
    val ratio = gap / cell
    val gridHeight = WindowMenuLayout.gridHeight(ratio) * cell
    val offset =
        floatArrayOf(
            if (magnifierBar) cell + 2 * gap else 0f,
            -(height + gridHeight) * .5f,
            .002f * units,
        )
    val nominal =
        copy(
            pose = Pose(transformPoint(pose, offset), pose.rotation),
            width = WindowMenuLayout.gridWidth(ratio) * cell,
            height = gridHeight,
        )
    viewer ?: return nominal
    return nominal
        .gridInFrontOf(viewer, desktopRadius, owner(), units)
        .inFrontOfPanes(viewer, occluders(), units)
}

/** The place of a tooltip above the toolbar button with this [index]. */
internal fun ToolbarStrip.tooltip(
    label: String,
    index: Int,
    magnifierBar: Boolean,
    units: Float,
): ToolbarStrip {
    val tipHeight = cell * .40f
    val x = WindowMenuLayout.buttonCenter(index, magnifierBar, gap / cell) * cell
    val offset = floatArrayOf(x, cell * .5f + tipHeight * .42f, .003f * units)
    return copy(
        pose = Pose(transformPoint(pose, offset), pose.rotation),
        width = maxOf(cell * 2.2f, cell * label.length * .11f),
        height = tipHeight,
    )
}
