package dev.floatdesk.client.tracking

import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.RenderViewpoint
import androidx.xr.runtime.Session
import kotlin.math.abs

/** Owns tracking resources for one session. Viewpoint poses are in perception space. */
internal class WorkspaceHeadTracking(private val session: Session) {
    private var left = openViewpoint(session)
    private var right = trackingResult { RenderViewpoint.right(session) }.getOrNull()
    private var device = trackingResult { ArDevice.getInstance(session) }.getOrNull()

    val hasViewpoint
        get() = left != null

    val hasDevice
        get() = device != null

    val leftPose
        get() = left?.state?.value?.pose

    val rightPose
        get() = right?.state?.value?.pose

    val deviceState
        get() = device?.state?.value

    fun reacquire() {
        left = openViewpoint(session)
        right = trackingResult { RenderViewpoint.right(session) }.getOrNull()
        device = trackingResult { ArDevice.getInstance(session) }.getOrNull()
    }

    fun retryMissing() {
        if (left == null) left = openViewpoint(session)
        if (device == null) device = trackingResult { ArDevice.getInstance(session) }.getOrNull()
    }

    fun viewHalfAngles(): FloatArray? {
        val fields =
            listOfNotNull(left?.state?.value?.fieldOfView, right?.state?.value?.fieldOfView)
        val horizontal =
            fields
                .flatMap { listOf(abs(it.angleLeft), abs(it.angleRight)) }
                .filter { it.isFinite() && it > .05f }
                .minOrNull() ?: return null
        val vertical =
            fields
                .flatMap { listOf(abs(it.angleUp), abs(it.angleDown)) }
                .filter { it.isFinite() && it > .05f }
                .minOrNull() ?: return null
        return floatArrayOf(horizontal, vertical)
    }
}

private fun openViewpoint(session: androidx.xr.runtime.Session): RenderViewpoint? {
    return trackingResult { RenderViewpoint.left(session) }.getOrNull()
        ?: trackingResult { RenderViewpoint.mono(session) }.getOrNull()
        ?: trackingResult { RenderViewpoint.right(session) }.getOrNull()
}
