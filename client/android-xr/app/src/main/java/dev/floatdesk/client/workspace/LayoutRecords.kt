package dev.floatdesk.client.workspace

/** Offset from the seat and dimensions divided by the object's policy layer distance. */
internal data class LayoutRecord(
    val id: String,
    val depthFraction: Float,
    val eyeOffset: List<Float>,
    val rotation: List<Float>,
    val width: Float,
    val height: Float,
) {
    fun resolve(seat: LayoutSeat, nearest: Float, farthest: Float): LocalLayoutPlacement {
        val eye = seat.position(farthest)
        val distance = ViewLayers.distance(depthFraction, nearest, farthest)
        return LocalLayoutPlacement(
            Pose(FloatArray(3) { eye[it] + eyeOffset[it] * distance }, rotation.toFloatArray()),
            width * distance,
            height * distance,
        )
    }
}

/** A place relative to the layout origin instead of the workspace root, in meters. */
internal data class LocalLayoutPlacement(val pose: Pose, val widthM: Float, val heightM: Float) {
    fun record(
        id: String,
        depthFraction: Float,
        seat: LayoutSeat,
        nearest: Float,
        farthest: Float,
    ): LayoutRecord {
        val eye = seat.position(farthest)
        val distance = ViewLayers.distance(depthFraction, nearest, farthest)
        return LayoutRecord(
            id,
            depthFraction,
            List(3) { (pose.position[it] - eye[it]) / distance },
            pose.rotation.toList(),
            widthM / distance,
            heightM / distance,
        )
    }
}

/**
 * A whole layout in a form that does not depend on where it stands or on the viewing distances.
 * Files and the layout history hold this.
 */
internal data class LayoutRecords(
    val seat: LayoutSeat,
    val desktops: Map<String, List<LayoutRecord>>,
    val control: LayoutRecord,
    val magnifiers: List<LayoutRecord>,
    val panels: List<LayoutRecord>,
    val reference: LayoutRecord?,
)

/** Materialize legacy placement fields in origin coordinates and meters for disk. */
internal fun WorkspaceFile.inOriginFrame(): WorkspaceFile {
    val units = referenceUnitsPerMeter?.takeIf { it.isFinite() && it > 0f } ?: 1f
    return moveLayoutOrigin(Pose(), 1f / units).copy(referenceUnitsPerMeter = 1f)
}

/** Convert v1 placement without using the saved viewer's position or orientation. */
internal fun WorkspaceFile.toLayoutRecords(): LayoutRecords {
    val seat = layoutSeat
    val origin = layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: Pose()
    val units = referenceUnitsPerMeter?.takeIf { it.isFinite() && it > 0f } ?: 1f
    val toLocal = originTransform(origin, Pose())
    fun migrate(id: String, layer: Float, pose: Pose, width: Float, height: Float): LayoutRecord =
        LocalLayoutPlacement(pose, width, height)
            .record(id, layer, seat, nearestDistanceM, farthestDistanceM)
    fun rootPose(pose: Pose): Pose {
        val local = toLocal(pose)
        return local.copy(position = FloatArray(3) { local.position[it] / units })
    }
    fun support(row: FixedMagnifierPlacement, layer: Float) =
        migrate(row.id, layer, row.pose, row.widthM, row.heightM)
    return LayoutRecords(
        seat,
        layouts.mapValues { (_, screens) ->
            screens.map { screen ->
                migrate(
                    screen.logicalMonitorUuid,
                    1f,
                    rootPose(screen.pose),
                    screen.physicalWidthM / units,
                    screen.physicalHeightM / units,
                )
            }
        },
        migrate("control", .25f, rootPose(control.pose), control.widthM, control.heightM),
        fixedMagnifiers.map { support(it, .75f) },
        systemPanels.map { support(it, .5f) },
        referencePlacement?.let { support(it, .75f) },
    )
}

/** Adapt records to the existing runtime until its placement paths consume them directly. */
internal fun WorkspaceFile.withLayoutRecords(records: LayoutRecords): WorkspaceFile {
    val origin = layoutOrigin ?: layouts[activeLayout]?.firstOrNull()?.pose ?: Pose()
    val units = referenceUnitsPerMeter?.takeIf { it.isFinite() && it > 0f } ?: 1f
    val toRoot = originTransform(Pose(), origin)
    fun resolve(record: LayoutRecord) =
        record.resolve(records.seat, nearestDistanceM, farthestDistanceM)
    fun rootPose(pose: Pose) =
        toRoot(pose.copy(position = FloatArray(3) { pose.position[it] * units }))
    fun support(row: FixedMagnifierPlacement, record: LayoutRecord): FixedMagnifierPlacement {
        val local = resolve(record)
        return row.copy(pose = local.pose, widthM = local.widthM, heightM = local.heightM)
    }
    val controls = resolve(records.control)
    return copy(
        layoutSeat = records.seat,
        layouts =
            layouts
                .mapValues { (name, screens) ->
                    val byId = records.desktops[name].orEmpty().associateBy { it.id }
                    screens
                        .map { screen ->
                            val record = byId[screen.logicalMonitorUuid] ?: return@map screen
                            val local = resolve(record)
                            screen.copy(
                                pose = rootPose(local.pose),
                                physicalWidthM = local.widthM * units,
                                physicalHeightM = local.heightM * units,
                            )
                        }
                        .toMutableList()
                }
                .toMutableMap(),
        control =
            control.copy(
                pose = rootPose(controls.pose),
                widthM = controls.widthM,
                heightM = controls.heightM,
            ),
        fixedMagnifiers =
            fixedMagnifiers.map { row ->
                records.magnifiers.firstOrNull { it.id == row.id }?.let { support(row, it) } ?: row
            },
        systemPanels =
            systemPanels.map { row ->
                records.panels.firstOrNull { it.id == row.id }?.let { support(row, it) } ?: row
            },
        referencePlacement =
            referencePlacement?.let { row -> records.reference?.let { support(row, it) } ?: row },
    )
}

/** Scene transforms round positions on conversion back to records. */
internal fun LayoutRecords.samePlacement(other: LayoutRecords): Boolean {
    fun close(a: Float, b: Float) =
        kotlin.math.abs(a - b) <= maxOf(.00001f, 8f * maxOf(Math.ulp(a), Math.ulp(b)))
    fun close(a: List<Float>, b: List<Float>) =
        a.size == b.size && a.indices.all { close(a[it], b[it]) }
    fun same(a: LayoutRecord, b: LayoutRecord) =
        a.id == b.id &&
            a.depthFraction == b.depthFraction &&
            close(a.eyeOffset, b.eyeOffset) &&
            close(a.rotation, b.rotation) &&
            close(a.width, b.width) &&
            close(a.height, b.height)
    fun same(a: List<LayoutRecord>, b: List<LayoutRecord>) =
        a.size == b.size && a.indices.all { same(a[it], b[it]) }
    return close(seat.offset, other.seat.offset) &&
        close(seat.rotation, other.seat.rotation) &&
        desktops.keys == other.desktops.keys &&
        desktops.all { (name, rows) -> same(rows, other.desktops.getValue(name)) } &&
        same(control, other.control) &&
        same(magnifiers, other.magnifiers) &&
        same(panels, other.panels) &&
        (if (reference == null || other.reference == null) reference == other.reference
        else same(reference, other.reference))
}
