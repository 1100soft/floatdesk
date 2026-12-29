package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.deskLayout
import dev.floatdesk.client.workspace.fitDesktopInView

/** The radial layer of magnifiers, in metres. It follows the viewing-distance setting. */
internal val MagnifierDistanceM
    get() = ViewLayers.MagnifierDistanceM

/**
 * The saved placement of a pane as the layout guides see it: pose and size in scene units, before
 * any projection or clearance. [id] is the ID of the saved record.
 */
internal data class PaneLayoutFootprint(
    val id: String,
    val pose: Pose,
    val width: Float,
    val height: Float,
)

/**
 * The geometry of one pane: a magnifier, the desktop reference, a companion, a panel or a popup.
 *
 * [pose] is the pane's centre in desk space. [width], [height] and [mesh] are in scene units, and
 * [units] is the number of scene units in a metre. Names that end in `M` are in metres. The mesh is
 * in the pane's local space, where +Z points at the viewer.
 *
 * @property id the captured window, or 0 while the source is unknown
 * @property sourceWidth the source image in pixels, which sets the aspect ratio
 * @property spherical whether the pane follows a sphere around the viewer. A flat pane can still
 *   have a planar [mesh].
 * @property headOffset the direction from the viewer to a pane that is not [fixed], in viewer space
 * @property headRotation the rotation of such a pane relative to the viewer
 * @property sizeScale how much a resize has enlarged the pane since it was opened
 * @property fixed whether the pose is given instead of derived from the viewer. Every presented
 *   pane is fixed. See [keepsAuthoredPaneDepth] for its depth.
 * @property desktopRotation the rotation whose vertical axis the pane keeps while it faces the
 *   viewer
 * @property requestedPosition the centre that was asked for, before it is put on the pane's layer
 * @property layerDistanceM the current distance of the pane's radial layer
 * @property nominalLayerDistanceM the layer before clearance moved the pane nearer, or null
 * @property freePose whether a layout edit set the rotation, which is then never turned to the
 *   viewer
 * @property anchoredPlacement whether the centre itself was saved, so that its distance is kept
 *   instead of [layerDistanceM]
 * @property layoutFootprint the saved placement, or null for panes that are not saved
 */
internal data class MagnifiedWindow(
    val id: Long,
    val pose: Pose,
    val width: Float,
    val height: Float,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val spherical: Boolean = false,
    val mesh: MonitorMesh? = null,
    val units: Float = 1f,
    val headOffset: FloatArray = floatArrayOf(0f, 0f, -1f),
    val sizeScale: Float = 1f,
    val fixed: Boolean = false,
    val desktopRotation: FloatArray? = null,
    val requestedPosition: FloatArray? = null,
    val headRotation: FloatArray? = null,
    val layerDistanceM: Float = MagnifierDistanceM,
    val freePose: Boolean = false,
    val nominalLayerDistanceM: Float? = null,
    val anchoredPlacement: Boolean = false,
    val layoutFootprint: PaneLayoutFootprint? = null,
)

/**
 * Fit a source image into the wearer's central view. [horizontal] and [vertical] are the half
 * angles of the view in radians. [previous] keeps the size and direction that the wearer chose.
 */
internal fun magnifiedWindow(
    id: Long,
    width: Int,
    height: Int,
    viewer: Pose,
    horizontal: Float,
    vertical: Float,
    units: Float,
    spherical: Boolean = false,
    previous: MagnifiedWindow? = null,
    layerDistanceM: Float = MagnifierDistanceM,
): MagnifiedWindow {
    val source = deskLayout(listOf(Triple("Window", width, height)))
    val fitted =
        fitDesktopInView(
                source,
                viewer,
                horizontal,
                vertical,
                units,
                spherical,
                centralView = true,
                distanceM = layerDistanceM,
            )
            .single()
    val scale = previous?.sizeScale ?: 1f
    val window =
        MagnifiedWindow(
            id,
            fitted.pose,
            fitted.physicalWidthM * scale,
            fitted.physicalHeightM * scale,
            width,
            height,
            spherical,
            units = units,
            headOffset = previous?.headOffset ?: floatArrayOf(0f, 0f, -1f),
            sizeScale = scale,
            headRotation = previous?.headRotation,
            layerDistanceM = layerDistanceM,
        )
    return magnifierFrame(window, window, viewer, units, true)
}
