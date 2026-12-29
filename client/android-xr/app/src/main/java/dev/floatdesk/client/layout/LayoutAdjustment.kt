package dev.floatdesk.client.layout

import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.pane.facingMagnifierRotation
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import kotlin.math.sqrt

/** The commands on the palm menu that rearrange a layout. */
internal enum class LayoutAdjustment {
    ALIGN,
    SNAP,
    FACE,
    AUTO,
}

/**
 * Apply one layout command as seen by [viewer]. ALIGN and FACE turn every object to the viewer,
 * SNAP moves the visible ones together, and AUTO does both after seating what is out of view.
 *
 * [contentSizes] are presented sizes in scene units by record ID, where they differ from the saved
 * ones. Only [visibleRecords] change, or all records without that set. [seats] are the default
 * sides for AUTO.
 */
internal fun WorkspaceFile.adjustLayout(
    action: LayoutAdjustment,
    viewer: Pose,
    units: Float,
    contentSizes: Map<String, Pair<Float, Float>> = emptyMap(),
    visibleRecords: Set<String>? = null,
    seats: List<SupportSeat> = emptyList(),
): WorkspaceFile {
    if (action == LayoutAdjustment.AUTO) {
        // Packing projects onto the viewer's view plane. Seat objects behind or beside the viewer
        // at their default side first.
        val outside = seatsOutsideView(viewer, units, seats, visibleRecords)
        return seatSupportObjects(viewer, units, outside, resize = false)
            .adjustLayout(LayoutAdjustment.ALIGN, viewer, units, contentSizes, visibleRecords)
            .adjustLayout(LayoutAdjustment.SNAP, viewer, units, contentSizes, visibleRecords)
    }
    if (
        !units.isFinite() ||
            units <= 0f ||
            viewer.position.any { !it.isFinite() } ||
            viewer.rotation.any { !it.isFinite() }
    )
        return this
    val desktop = layouts[activeLayout]?.toList().orEmpty()
    val origin = layoutOrigin ?: desktop.firstOrNull()?.pose ?: return this
    val records = fixedMagnifiers + systemPanels + listOfNotNull(referencePlacement)
    val originQ = origin.rotation
    val inverse = floatArrayOf(-originQ[0], -originQ[1], -originQ[2], originQ[3])
    val world =
        desktop.map { it.pose.position } +
            records.map {
                transformPoint(origin, FloatArray(3) { axis -> it.pose.position[axis] * units })
            }
    val boxes =
        desktop.mapIndexed { i, item ->
            LayoutBox(
                viewerInMonitor(world[i], viewer.position, viewer.rotation),
                item.physicalWidthM,
                item.physicalHeightM,
            )
        } +
            records.mapIndexed { i, record ->
                val fitted = contentSizes[record.id]
                LayoutBox(
                    viewerInMonitor(world[desktop.size + i], viewer.position, viewer.rotation),
                    fitted?.first ?: record.widthM * units,
                    fitted?.second ?: record.heightM * units,
                )
            }
    val snapped = world.toMutableList()
    if (action == LayoutAdjustment.SNAP) {
        val visible =
            boxes.indices.filter { i ->
                val box = boxes[i]
                box.center.all { it.isFinite() } &&
                    -box.center[2] > .001f &&
                    box.width.isFinite() &&
                    box.height.isFinite() &&
                    box.width > 0f &&
                    box.height > 0f &&
                    (i < desktop.size ||
                        visibleRecords == null ||
                        records[i - desktop.size].id in visibleRecords)
            }
        // The desktop must be in front of the reference before it can anchor a pack.
        if (visible.firstOrNull() != 0 || desktop.isEmpty()) return this
        LayoutPacker(this, viewer, units, desktop, records, boxes, visible).pack().forEachIndexed {
            i,
            position ->
            snapped[visible[i]] = position
        }
    }
    fun rotation(p: FloatArray, q: FloatArray) =
        when (action) {
            LayoutAdjustment.ALIGN,
            LayoutAdjustment.FACE,
            LayoutAdjustment.AUTO -> facingMagnifierRotation(p, viewer, originQ)
            LayoutAdjustment.SNAP -> q
        }
    val screens =
        desktop
            .mapIndexed { i, screen ->
                val p = snapped[i]
                screen.copy(pose = Pose(p, rotation(p, screen.pose.rotation)), freePose = true)
            }
            .toMutableList()
    fun adjust(i: Int, record: FixedMagnifierPlacement): FixedMagnifierPlacement {
        if (visibleRecords != null && record.id !in visibleRecords) return record
        val p = snapped[desktop.size + i]
        val local = viewerInMonitor(p, origin.position, originQ)
        val q = rotation(p, multiplyQuaternion(originQ, record.pose.rotation))
        return record.copy(
            pose = Pose(FloatArray(3) { local[it] / units }, multiplyQuaternion(inverse, q)),
            freePose = true,
        )
    }
    val fixed = fixedMagnifiers.mapIndexed(::adjust)
    val panels = systemPanels.mapIndexed { i, record -> adjust(fixed.size + i, record) }
    return copy(
        cursorMapReference = if (action == LayoutAdjustment.SNAP) viewer else cursorMapReference,
        layouts = layouts.toMutableMap().also { it[activeLayout] = screens },
        desktopHome = screens.firstOrNull()?.pose,
        fixedMagnifiers = fixed,
        systemPanels = panels,
        referencePlacement = referencePlacement?.let { adjust(fixed.size + panels.size, it) },
    )
}

/** The [seats] whose objects are behind the viewer or too far to the side to be projected. */
private fun WorkspaceFile.seatsOutsideView(
    viewer: Pose,
    units: Float,
    seats: List<SupportSeat>,
    visibleRecords: Set<String>?,
): List<SupportSeat> {
    val basis = layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose
    val records =
        (fixedMagnifiers + systemPanels + listOfNotNull(referencePlacement)).associateBy {
            it.id
        }
    if (basis == null || !units.isFinite() || units <= 0f) return emptyList()
    return seats.filter { seat ->
        val record = records[seat.id]
        record != null &&
            (visibleRecords == null || seat.id in visibleRecords) &&
            run {
                val v =
                    viewerInMonitor(
                        transformPoint(
                            basis,
                            FloatArray(3) { record.pose.position[it] * units },
                        ),
                        viewer.position,
                        viewer.rotation,
                    )
                -v[2] <= sqrt(v[0] * v[0] + v[1] * v[1]) * .18f
            }
    }
}
