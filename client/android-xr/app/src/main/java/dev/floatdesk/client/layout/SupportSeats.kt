package dev.floatdesk.client.layout

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.pane.facingMagnifierRotation
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.samePlacement
import dev.floatdesk.client.workspace.toLayoutRecords
import dev.floatdesk.client.workspace.withoutDesktopFocus
import dev.floatdesk.client.workspace.workspaceSeat
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** The side of the desktop that an object is seated on. */
internal enum class SupportSide {
    LEFT,
    RIGHT,
    TOP,
    BOTTOM;

    val horizontal
        get() = this == LEFT || this == RIGHT
}

/**
 * A support object seated around the desktop: [aspect] is its content width over height,
 * [distanceM] its default radial layer.
 */
internal data class SupportSeat(
    val id: String,
    val side: SupportSide,
    val panel: Boolean,
    val aspect: Float,
    val distanceM: Float,
)

/** Panel placement keys end with the edge the panel occupies on its output. */
internal fun panelSide(id: String): SupportSide? =
    when (id.substringAfterLast(':')) {
        "left" -> SupportSide.LEFT
        "right" -> SupportSide.RIGHT
        "top" -> SupportSide.TOP
        "bottom" -> SupportSide.BOTTOM
        else -> null
    }

/** Magnifiers sit below the desktop, the reference to its left and each panel on its own edge. */
internal fun WorkspaceFile.supportSeats(
    shown: Set<String>? = null,
    aspects: Map<String, Float> = emptyMap(),
): List<SupportSeat> {
    val desktop = layouts[activeLayout]?.firstOrNull() ?: return emptyList()
    fun aspect(record: FixedMagnifierPlacement, fallback: Float) =
        aspects[record.id]?.takeIf { it.isFinite() && it > 0f }
            ?: fallback.takeIf { it.isFinite() && it > 0f }
            ?: 1f
    fun includes(record: FixedMagnifierPlacement) = shown == null || record.id in shown
    val shell = ViewLayers.layer(2, nearestDistanceM, farthestDistanceM)
    val magnifier = ViewLayers.layer(3, nearestDistanceM, farthestDistanceM)
    return buildList {
        for (record in systemPanels) if (includes(record)) {
            val a = aspect(record, record.widthM / record.heightM)
            add(
                SupportSeat(
                    record.id,
                    panelSide(record.id) ?: if (a < 1f) SupportSide.RIGHT else SupportSide.BOTTOM,
                    true,
                    a,
                    shell,
                )
            )
        }
        for (record in fixedMagnifiers) if (includes(record))
            add(
                SupportSeat(
                    record.id,
                    SupportSide.BOTTOM,
                    false,
                    aspect(record, record.widthM / record.heightM),
                    magnifier,
                )
            )
        if (shown == null || desktopReference)
            referencePlacement?.takeIf(::includes)?.let { record ->
                add(
                    SupportSeat(
                        record.id,
                        SupportSide.LEFT,
                        false,
                        aspect(record, desktop.pixelWidth.toFloat() / desktop.pixelHeight),
                        magnifier,
                    )
                )
            }
    }
}

/**
 * Put every support object back in its default seat and size. Panels missing from [activePanels]
 * are seated first and separately, so they leave no gap between the shown ones. If nothing moves,
 * only the reference pose of the cursor map is updated.
 */
internal fun WorkspaceFile.resetSupportObjects(
    units: Float,
    activePanels: Set<String> = emptySet(),
    magnifierAspects: Map<String, Float> = emptyMap(),
): WorkspaceFile {
    val seat = workspaceSeat(units) ?: return this
    val authored = withoutDesktopFocus()
    val seats = authored.supportSeats(aspects = magnifierAspects)
    val (inactivePanels, active) =
        seats.partition { it.panel && activePanels.isNotEmpty() && it.id !in activePanels }
    val dormant =
        authored.seatSupportObjects(
            seat,
            units,
            inactivePanels,
            resize = true,
            orientation = seat.rotation,
        )
    val reset =
        dormant.seatSupportObjects(seat, units, active, resize = true, orientation = seat.rotation)
    if (reset === authored) return this
    if (!authored.toLayoutRecords().samePlacement(reset.toLayoutRecords()))
        return copy(
            fixedMagnifiers = reset.fixedMagnifiers,
            systemPanels = reset.systemPanels,
            referencePlacement = reset.referencePlacement,
            cursorMapReference = reset.cursorMapReference,
        )
    val reference = cursorMapReference
    return if (
        reference != null &&
            reference.position.contentEquals(seat.position) &&
            reference.rotation.contentEquals(seat.rotation)
    )
        this
    else copy(cursorMapReference = seat)
}

/**
 * Seat support objects edge to edge around the desktop in the viewer's projection, panels nearest
 * on their side. With [resize] each takes the desktop's apparent size; a vertical panel its
 * apparent height, a horizontal one its width. The desktop itself is not moved. Objects face the
 * viewer, upright in [orientation] or else in the layout origin's axes.
 */
internal fun WorkspaceFile.seatSupportObjects(
    viewer: Pose,
    units: Float,
    seats: List<SupportSeat>,
    resize: Boolean,
    orientation: FloatArray? = null,
): WorkspaceFile {
    if (
        seats.isEmpty() ||
            !units.isFinite() ||
            units <= 0f ||
            viewer.position.any { !it.isFinite() } ||
            viewer.rotation.any { !it.isFinite() }
    )
        return this
    val desktop = layouts[activeLayout]?.firstOrNull() ?: return this
    val center = viewerInMonitor(desktop.pose.position, viewer.position, viewer.rotation)
    val range = sqrt(center.sumOf { (it * it).toDouble() }).toFloat()
    if (!range.isFinite() || range < .0001f || -center[2] <= .0001f) return this
    val origin = layoutOrigin ?: desktop.pose
    val seater = SupportSeater(this, viewer, units, desktop, origin, center, range, orientation)
    val records =
        (fixedMagnifiers + systemPanels + listOfNotNull(referencePlacement)).associateBy { it.id }
    val placed = mutableMapOf<String, FixedMagnifierPlacement>()
    for (seat in seats.filter { it.panel } + seats.filterNot { it.panel }) {
        val record = records[seat.id] ?: continue
        placed[seat.id] = seater.seat(seat, record, resize) ?: continue
    }
    if (placed.isEmpty()) return this
    return copy(
        cursorMapReference = viewer,
        fixedMagnifiers = fixedMagnifiers.map { placed[it.id] ?: it },
        systemPanels = systemPanels.map { placed[it.id] ?: it },
        referencePlacement = referencePlacement?.let { placed[it.id] ?: it },
    )
}

/**
 * Places support objects one after another, each outside the ones already placed on its side.
 *
 * Positions are angles seen by [viewer], yaw to the right and pitch upwards. [center] is the
 * desktop's centre in viewer space and [range] its distance, both in scene units.
 */
private class SupportSeater(
    workspace: WorkspaceFile,
    private val viewer: Pose,
    private val units: Float,
    desktop: MonitorPlacement,
    private val origin: Pose,
    center: FloatArray,
    range: Float,
    orientation: FloatArray?,
) {
    private val spherical = workspace.sphericalWarp
    private val originQ = origin.rotation
    private val inverse = floatArrayOf(-originQ[0], -originQ[1], -originQ[2], originQ[3])
    private val up = orientation ?: originQ
    private val yaw = atan2(center[0], -center[2])
    private val pitch = atan2(center[1], sqrt(center[0] * center[0] + center[2] * center[2]))
    private val deskW = angle(desktop.physicalWidthM, range)
    private val deskH = angle(desktop.physicalHeightM, range)
    /** The angle already used on each side. */
    private val reach = mutableMapOf<SupportSide, Float>()
    /**
     * The outermost projected edge on each side, measured on the bounds the cursor map uses. Null
     * if the bounds diverge. That side then keeps angular seating.
     */
    private val edge: MutableMap<SupportSide, Float?>

    init {
        val bounds =
            projectedBounds(
                    "desktop",
                    viewer,
                    desktop.pose,
                    desktop.physicalWidthM,
                    desktop.physicalHeightM,
                    spherical,
                    units,
                    desktop,
                )
                ?.takeIf { it.finite() }
        edge =
            SupportSide.entries
                .associateWith { side -> bounds?.let { outer(it, side) } }
                .toMutableMap()
    }

    /** The [record] in its [seat], or null if the seat has no usable distance or size. */
    fun seat(
        seat: SupportSeat,
        record: FixedMagnifierPlacement,
        resize: Boolean,
    ): FixedMagnifierPlacement? {
        if (seat.distanceM <= 0f || !seat.aspect.isFinite() || seat.aspect <= 0f) return null
        val (width, height) =
            if (resize) apparentDesktopSize(seat) else record.widthM to record.heightM
        val w = angle(width, seat.distanceM)
        val h = angle(height, seat.distanceM)
        if (!w.isFinite() || !h.isFinite() || w <= 0f || h <= 0f) return null
        val offset = reach[seat.side] ?: 0f
        val (startYaw, startPitch) =
            when (seat.side) {
                SupportSide.LEFT -> yaw - deskW * .5f - offset - w * .5f to pitch
                SupportSide.RIGHT -> yaw + deskW * .5f + offset + w * .5f to pitch
                SupportSide.TOP -> yaw to pitch + deskH * .5f + offset + h * .5f
                SupportSide.BOTTOM -> yaw to pitch - deskH * .5f - offset - h * .5f
            }
        reach[seat.side] = offset + if (seat.side.horizontal) w else h
        val world = touch(seat, startYaw, startPitch, width * units, height * units)
        val local = viewerInMonitor(world.position, origin.position, originQ)
        return record.copy(
            pose =
                Pose(
                    FloatArray(3) { local[it] / units },
                    multiplyQuaternion(inverse, world.rotation),
                ),
            widthM = width,
            heightM = height,
            freePose = true,
        )
    }

    private fun apparentDesktopSize(seat: SupportSeat): Pair<Float, Float> {
        val maxWidth = extent(deskW, seat.distanceM)
        val maxHeight = extent(deskH, seat.distanceM)
        return when {
            seat.panel && seat.aspect < 1f -> maxHeight * seat.aspect to maxHeight
            seat.panel -> maxWidth to maxWidth / seat.aspect
            seat.aspect >= maxWidth / maxHeight -> maxWidth to maxWidth / seat.aspect
            else -> maxHeight * seat.aspect to maxHeight
        }
    }

    /**
     * Move a pane from its starting angles until its inner edge touches the outer edge of what is
     * already on that side. The projection changes with the angle, so this is repeated until the
     * error is negligible. [width] and [height] are in scene units.
     */
    private fun touch(
        seat: SupportSeat,
        startYaw: Float,
        startPitch: Float,
        width: Float,
        height: Float,
    ): Pose {
        val distance = seat.distanceM * units
        var y = startYaw
        var p = startPitch
        val target = edge[seat.side]
        var reached: Float? = null
        if (target != null)
            for (step in 0..8) {
                val b =
                    projectedBounds(
                            seat.id,
                            viewer,
                            pose(y, p, distance),
                            width,
                            height,
                            spherical,
                            units,
                        )
                        ?.takeIf { it.finite() }
                if (b == null) {
                    y = startYaw
                    p = startPitch
                    reached = null
                    break
                }
                reached = outer(b, seat.side)
                val error = atan(target) - atan(inner(b, seat.side))
                if (abs(error) < .00002f || step == 8) break
                if (seat.side.horizontal) y += error else p -= error
            }
        edge[seat.side] = reached
        return pose(y, p, distance)
    }

    private fun pose(yaw: Float, pitch: Float, distance: Float): Pose {
        val position =
            transformPoint(
                viewer,
                floatArrayOf(
                    sin(yaw) * cos(pitch) * distance,
                    sin(pitch) * distance,
                    -cos(yaw) * cos(pitch) * distance,
                ),
            )
        return Pose(position, facingMagnifierRotation(position, viewer, up))
    }

    // Curved surfaces subtend arc over radius; flat viewer-facing ones subtend twice the half-size
    // arctangent.
    private fun angle(size: Float, distance: Float) =
        if (spherical) size / distance else 2f * atan(size * .5f / distance)

    private fun extent(angle: Float, distance: Float) =
        if (spherical) angle * distance else 2f * distance * tan(angle.coerceAtMost(2.8f) * .5f)
}

/** The edge of [b] away from the desktop. */
private fun outer(b: FocusRect, side: SupportSide) =
    when (side) {
        SupportSide.LEFT -> b.left
        SupportSide.RIGHT -> b.right
        SupportSide.TOP -> b.top
        SupportSide.BOTTOM -> b.bottom
    }

/** The edge of [b] that faces the desktop. */
private fun inner(b: FocusRect, side: SupportSide) =
    when (side) {
        SupportSide.LEFT -> b.right
        SupportSide.RIGHT -> b.left
        SupportSide.TOP -> b.bottom
        SupportSide.BOTTOM -> b.top
    }

/** A rectangle around an object close to the edge of the view plane can be infinite. */
private fun FocusRect.finite() =
    left.isFinite() && right.isFinite() && top.isFinite() && bottom.isFinite()
