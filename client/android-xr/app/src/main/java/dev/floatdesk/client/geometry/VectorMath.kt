package dev.floatdesk.client.geometry

// Vector and quaternion arithmetic. Vectors are [x, y, z] and unit quaternions [x, y, z, w]. The
// functions work in any space and unit, as long as all arguments share them, and treat no axis as
// special. Rounding matters: a sum in single precision and one in double precision can differ in
// the
// last bit, and a mesh or a saved pose would then change without anybody moving it.

/** Dot product, summed in single precision. */
internal fun dot(a: FloatArray, b: FloatArray): Float = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

/** Dot product whose products are single precision and whose sum is double precision. */
internal fun wideDot(a: FloatArray, b: FloatArray): Float =
    (0..2).sumOf { (a[it] * b[it]).toDouble() }.toFloat()

/** Length of a vector, summed like [wideDot]. */
internal fun wideLength(v: FloatArray): Float =
    kotlin.math.sqrt(v.sumOf { (it * it).toDouble() }).toFloat()

/** The vector (x, y, z) turned by [quaternion]. A missing component counts as no rotation. */
internal fun rotateVector(quaternion: FloatArray, x: Float, y: Float, z: Float): FloatArray {
    val qx = quaternion.getOrElse(0) { 0f }
    val qy = quaternion.getOrElse(1) { 0f }
    val qz = quaternion.getOrElse(2) { 0f }
    val qw = quaternion.getOrElse(3) { 1f }
    val tx = 2f * (qy * z - qz * y)
    val ty = 2f * (qz * x - qx * z)
    val tz = 2f * (qx * y - qy * x)
    return floatArrayOf(
        x + qw * tx + (qy * tz - qz * ty),
        y + qw * ty + (qz * tx - qx * tz),
        z + qw * tz + (qx * ty - qy * tx),
    )
}

internal fun subtract(a: FloatArray, b: FloatArray): FloatArray =
    floatArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])

internal fun add(a: FloatArray, b: FloatArray): FloatArray =
    floatArrayOf(a[0] + b[0], a[1] + b[1], a[2] + b[2])

internal fun midpoint(a: FloatArray, b: FloatArray): FloatArray =
    floatArrayOf((a[0] + b[0]) / 2f, (a[1] + b[1]) / 2f, (a[2] + b[2]) / 2f)

internal fun distance(a: FloatArray, b: FloatArray): Float {
    val d = subtract(a, b)
    return kotlin.math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
}

/** The shortest rotation that turns the direction [from] into [to]. Lengths do not matter. */
internal fun quaternionBetween(from: FloatArray, to: FloatArray): FloatArray {
    val f = normalize3(from)
    val t = normalize3(to)
    val cosine = dot(f, t).coerceIn(-1f, 1f)
    val cross = cross3(f, t)
    val sine = kotlin.math.sqrt(dot(cross, cross))
    if (sine < 1e-7f) {
        if (cosine >= 0f) return floatArrayOf(0f, 0f, 0f, 1f)
        val axis =
            normalize3(
                floatArrayOf(-f[1], f[0], 0f).let {
                    if (it[0] == 0f && it[1] == 0f) floatArrayOf(1f, 0f, 0f) else it
                }
            )
        return floatArrayOf(axis[0], axis[1], axis[2], 0f)
    }
    // atan2 retains tiny ray changes, which acos/dot thresholds used to discard.
    val halfAngle = kotlin.math.atan2(sine, cosine) * 0.5f
    val factor = kotlin.math.sin(halfAngle) / sine
    return floatArrayOf(
        cross[0] * factor,
        cross[1] * factor,
        cross[2] * factor,
        kotlin.math.cos(halfAngle),
    )
}

/** The rotation [b] followed by [a]. */
internal fun multiplyQuaternion(a: FloatArray, b: FloatArray): FloatArray {
    return floatArrayOf(
        a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
        a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
        a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
        a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
    )
}

/** The unit vector along [value], or +z when it is too short to have a direction. */
internal fun normalize3(value: FloatArray): FloatArray {
    val length = kotlin.math.sqrt(value[0] * value[0] + value[1] * value[1] + value[2] * value[2])
    if (length < 1e-6f) return floatArrayOf(0f, 0f, 1f)
    return floatArrayOf(value[0] / length, value[1] / length, value[2] / length)
}

/** The unit quaternion along [value], or no rotation when it is too short. Only checks use it. */
internal fun normalize4(value: FloatArray): FloatArray {
    val length =
        kotlin.math.sqrt(
            value[0] * value[0] + value[1] * value[1] + value[2] * value[2] + value[3] * value[3]
        )
    if (length < 1e-6f) return floatArrayOf(0f, 0f, 0f, 1f)
    return floatArrayOf(value[0] / length, value[1] / length, value[2] / length, value[3] / length)
}

/** Cross product a × b. */
internal fun cross3(a: FloatArray, b: FloatArray): FloatArray =
    floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
