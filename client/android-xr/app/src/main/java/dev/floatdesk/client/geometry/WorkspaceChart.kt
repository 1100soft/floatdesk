package dev.floatdesk.client.geometry

import dev.floatdesk.client.workspace.Pose
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Flattens the directions around the wearer's saved seat into the image plane of the desktop.
 *
 * Results are image coordinates of the desktop, continued beyond 0 to 1 for what lies beside it. On
 * the desktop they are exactly the image point that is seen there. Outside they continue from the
 * nearest edge point, and equal steps of azimuth or elevation are equal steps in the image. Azimuth
 * and elevation are measured in the axes of the layout origin, never in those of the head or of
 * gravity.
 *
 * The desktop is taken as it curves for a wearer in the seat who looks at its center. The presented
 * curve follows the gaze, and a map made from it would move with the head.
 *
 * Poses and lengths are desk space in scene units, angles are radians. Create it with
 * [workspaceChart].
 */
internal class WorkspaceChart(
    /** The seat's position with the rotation of the layout origin. */
    private val frame: Pose,
    private val desktop: Pose,
    private val width: Float,
    private val height: Float,
    /** The seat in monitor-local space. */
    private val eye: FloatArray,
    /** The neutral curve, or null for a flat desktop. */
    private val mesh: MonitorMesh?,
) {
    private val middle = requireNotNull(directionAngles(onDesktop(0f, 0f)))
    /** Azimuth and elevation per scene unit to the right on the flat image, and upwards. */
    private val right = slope(0)
    private val up = slope(1)
    private val determinant = right[0] * up[1] - right[1] * up[0]

    /** False if the desktop is so close to a pole of the origin's axes that angles say nothing. */
    val usable =
        determinant.isFinite() &&
            abs(determinant) > 1e-3f * wideLength(right) * wideLength(up) &&
            abs(middle[1]) < MaxElevation

    /** The seat in desk space. */
    val seat
        get() = frame.position

    /** The desk-space unit direction from the seat to the image coordinates ([u], [v]). */
    fun direction(u: Float, v: Float): FloatArray {
        val flatX = (u - .5f) * width
        val flatY = (.5f - v) * height
        val x = flatX.coerceIn(-width * .5f, width * .5f)
        val y = flatY.coerceIn(-height * .5f, height * .5f)
        val edge = onDesktop(x, y)
        if (flatX == x && flatY == y) return normalize3(subtract(edge, frame.position))
        val angles = requireNotNull(anglesNear(edge))
        val azimuth = angles[0] + right[0] * (flatX - x) + up[0] * (flatY - y)
        val elevation =
            (angles[1] + right[1] * (flatX - x) + up[1] * (flatY - y)).coerceIn(
                -MaxElevation,
                MaxElevation,
            )
        return rotateVector(
            frame.rotation,
            sin(azimuth) * cos(elevation),
            sin(elevation),
            -cos(azimuth) * cos(elevation),
        )
    }

    /**
     * The image coordinates of the desk-space points [boundary] of one surface around [center], or
     * null if the surface reaches a pole or a point cannot be placed.
     *
     * The points stay together behind the wearer, where azimuth jumps by a full turn.
     */
    fun footprint(center: FloatArray, boundary: List<FloatArray>): List<Pair<Float, Float>>? {
        if (!usable) return null
        val middleOfPane = directionAngles(center) ?: return null
        val azimuth = middle[0] + halfTurn(middleOfPane[0] - middle[0])
        return boundary.map { point ->
            val seen = directionAngles(point) ?: return null
            if (abs(seen[1]) > MaxElevation) return null
            val angles = floatArrayOf(azimuth + halfTurn(seen[0] - azimuth), seen[1])
            val flat =
                imagePoint(point).takeIf { abs(angles[0] - middle[0]) <= PI.toFloat() }
                    ?: outside(angles)
                    ?: return null
            (flat[0] / width + .5f) to (.5f - flat[1] / height)
        }
    }

    /** The flat point seen in the direction of the desk-space [world], or null beside the image. */
    private fun imagePoint(world: FloatArray): FloatArray? {
        val local = viewerInMonitor(world, desktop.position, desktop.rotation)
        val ray = subtract(local, eye)
        val flat =
            if (mesh != null) sphericalFlatPoint(mesh, ray)
            else if (ray[2] < 0f) {
                val t = eye[2] / -ray[2]
                floatArrayOf(eye[0] + ray[0] * t, eye[1] + ray[1] * t)
            } else null
        return flat?.takeIf { abs(it[0]) <= width * .5f && abs(it[1]) <= height * .5f }
    }

    /**
     * The flat point beside the image for [angles]: the one whose nearest edge point, continued at
     * the desktop's own angular scale, arrives there. Solved by repeated correction.
     */
    private fun outside(angles: FloatArray): FloatArray? {
        val flat = flatStep(angles[0] - middle[0], angles[1] - middle[1])
        repeat(MaxSteps) {
            val x = flat[0].coerceIn(-width * .5f, width * .5f)
            val y = flat[1].coerceIn(-height * .5f, height * .5f)
            val edge = anglesNear(onDesktop(x, y)) ?: return null
            val dx = flat[0] - x
            val dy = flat[1] - y
            val azimuthError = angles[0] - (edge[0] + right[0] * dx + up[0] * dy)
            val elevationError = angles[1] - (edge[1] + right[1] * dx + up[1] * dy)
            if (abs(azimuthError) < Tolerance && abs(elevationError) < Tolerance) return flat
            val step = flatStep(azimuthError, elevationError)
            flat[0] += step[0]
            flat[1] += step[1]
        }
        return null
    }

    /** The flat displacement for a change of angle at the desktop's own scale. */
    private fun flatStep(azimuth: Float, elevation: Float) =
        floatArrayOf(
            (azimuth * up[1] - elevation * up[0]) / determinant,
            (elevation * right[0] - azimuth * right[1]) / determinant,
        )

    /** Mean change of angle along one image [axis], within [SlopeAngle] of the center. */
    private fun slope(axis: Int): FloatArray {
        val half = (if (axis == 0) width else height) * .5f
        val reach = if (mesh == null) half else minOf(half, SlopeAngle / mesh.radiansPerMeter)
        fun at(offset: Float) =
            anglesNear(if (axis == 0) onDesktop(offset, 0f) else onDesktop(0f, offset))
        val low = at(-reach) ?: return floatArrayOf(Float.NaN, Float.NaN)
        val high = at(reach) ?: return floatArrayOf(Float.NaN, Float.NaN)
        return FloatArray(2) { (high[it] - low[it]) / (2f * reach) }
    }

    /** The desk-space place of a flat point on the image. */
    private fun onDesktop(x: Float, y: Float): FloatArray {
        val flat = floatArrayOf(x, y, 0f)
        return transformPoint(desktop, mesh?.project(flat) ?: flat)
    }

    /** Azimuth to the right and elevation of a desk-space point, or null at the seat itself. */
    private fun directionAngles(world: FloatArray): FloatArray? {
        val p = viewerInMonitor(world, frame.position, frame.rotation)
        val level = sqrt(p[0] * p[0] + p[2] * p[2])
        if (!level.isFinite() || !p[1].isFinite() || level + abs(p[1]) < 1e-6f) return null
        return floatArrayOf(atan2(p[0], -p[2]), atan2(p[1], level))
    }

    /** [directionAngles] with the azimuth within half a turn of the desktop's center. */
    private fun anglesNear(world: FloatArray): FloatArray? =
        directionAngles(world)?.also { it[0] = middle[0] + halfTurn(it[0] - middle[0]) }

    private companion object {
        /** Beyond this elevation, 80 degrees, azimuth is too stretched to place anything. */
        const val MaxElevation = 1.3963f
        /**
         * The slope of a huge desktop is measured near its center, before its edges pass a pole.
         */
        const val SlopeAngle = 1f
        const val Tolerance = .000003f
        const val MaxSteps = 60
    }
}

/**
 * The chart for a desktop at [desktop] of [width] by [height], seen from [seat] in the axes
 * [originRotation]. [curveCenter] is the flat point that lies on the sphere, or null for a flat
 * desktop. Null if the desktop cannot be seen from the seat or lies at a pole.
 */
internal fun workspaceChart(
    seat: FloatArray,
    originRotation: FloatArray,
    desktop: Pose,
    width: Float,
    height: Float,
    curveCenter: FloatArray?,
): WorkspaceChart? {
    val eye = viewerInMonitor(seat, desktop.position, desktop.rotation)
    if (
        !eye.all { it.isFinite() } ||
            !width.isFinite() ||
            !height.isFinite() ||
            width <= 0f ||
            height <= 0f ||
            curveCenter == null && eye[2] <= .0001f ||
            curveCenter != null && distance(eye, curveCenter) <= .0001f
    )
        return null
    val mesh = curveCenter?.let { desktopSphericalMesh(width, height, eye, it, 0f) }
    return WorkspaceChart(Pose(seat, originRotation), desktop, width, height, eye, mesh).takeIf {
        it.usable
    }
}

/** The same angle between minus and plus half a turn. */
private fun halfTurn(angle: Float): Float {
    val turn = 2f * PI.toFloat()
    return angle - turn * kotlin.math.round(angle / turn)
}
