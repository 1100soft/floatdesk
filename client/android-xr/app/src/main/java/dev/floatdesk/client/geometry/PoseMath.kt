package dev.floatdesk.client.geometry

import dev.floatdesk.client.workspace.Pose

/** [world], a point in the space that contains [pose], in the pose's own space and same unit. */
internal fun screenLocal(pose: Pose, world: FloatArray): FloatArray {
    val delta = subtract(world, pose.position)
    val inverse =
        floatArrayOf(
            -pose.rotation.getOrElse(0) { 0f },
            -pose.rotation.getOrElse(1) { 0f },
            -pose.rotation.getOrElse(2) { 0f },
            pose.rotation.getOrElse(3) { 1f },
        )
    return rotateVector(inverse, delta[0], delta[1], delta[2])
}

/**
 * The inverse of [screenLocal]: [local], a point in the space of [pose], in the containing space.
 * [scale] is the number of containing units in one local unit.
 */
internal fun transformPoint(pose: Pose, local: FloatArray, scale: Float = 1f): FloatArray {
    val rotated = rotateVector(pose.rotation, local[0] * scale, local[1] * scale, local[2] * scale)
    return floatArrayOf(
        pose.position.getOrElse(0) { 0f } + rotated[0],
        pose.position.getOrElse(1) { 0f } + rotated[1],
        pose.position.getOrElse(2) { 0f } + rotated[2],
    )
}
