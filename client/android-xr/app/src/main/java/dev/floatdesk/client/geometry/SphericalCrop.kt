// Cuts a part that is not centered out of a curved surface, such as one menu of a popup sheet.
package dev.floatdesk.client.geometry

import dev.floatdesk.client.workspace.Pose

/** Grid of such a part. It covers a menu, so it needs fewer cells than a whole canvas. */
private const val CropColumns = 16
private const val CropRows = 12

/** [frame] is the pose of the crop's own space in the space of the full mesh. */
private class PosedCrop(override val center: FloatArray, val frame: Pose) : CropPlacement {
    override fun toCrop(point: FloatArray) = screenLocal(frame, point)

    override fun toBase(point: FloatArray) = transformPoint(frame, point)

    override fun scaled(factor: Float) =
        PosedCrop(
            FloatArray(center.size) { center[it] * factor },
            frame.copy(position = FloatArray(3) { frame.position[it] * factor }),
        )
}

/**
 * The part of this surface around the flat point ([x], [y]), [width] by [height] in flat scene
 * units, as a surface of its own. Its space has the origin in the middle of the part and faces the
 * eye there. The second value is the pose of that space in this one.
 */
internal fun MonitorMesh.sphericalCrop(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
): Pair<MonitorMesh, Pose> {
    val middle = floatArrayOf(x, y, 0f)
    val origin = project(middle, onTriangles = true)
    val frame = Pose(origin, quaternionBetween(normal, subtract(eye, origin)))
    val crop =
        MonitorMesh(
            width,
            height,
            screenLocal(frame, eye),
            CropColumns,
            CropRows,
            nativeBase = this,
            sphericalAperture = true,
            placement = PosedCrop(middle, frame),
        )
    return crop to frame
}
