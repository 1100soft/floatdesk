package dev.floatdesk.client.input

import dev.floatdesk.client.geometry.MonitorMesh

/**
 * A point on the image of a desktop or a pane.
 *
 * [u] and [v] run from 0 to 1 across the image of the desktop at index [monitor], from the top
 * left. [local] is the point on the surface in its own space. [spaceKey] is "desktop" or the key of
 * the pane, and [paneUv] the point on that pane. [sourcePoint] is the same point across the host
 * desktop, if the pane knows it. [captureOwnerId] is the window whose capture the pane shows and
 * [targetWindowId] the window in it that gets the input.
 */
internal data class PointerTarget(
    val monitor: Int,
    val u: Float,
    val v: Float,
    val local: FloatArray,
    val spaceKey: String = "desktop",
    val sourcePoint: Pair<Float, Float>? = null,
    val paneUv: Pair<Float, Float>? = null,
    val targetWindowId: Long? = null,
    val captureOwnerId: Long? = null,
)

/** The point across the host desktop from 0 to 1, or null when it hits no screen. */
internal fun PointerTarget.hostPoint(
    desktopPoint: (Int, Float, Float) -> Pair<Float, Float>?
): Pair<Float, Float>? = sourcePoint ?: desktopPoint(monitor, u, v)

/** Bound a discontinuous sample to a continuous screen-space step, even after a stalled frame. */
internal fun dragStepFraction(
    from: Pair<Float, Float>,
    to: Pair<Float, Float>,
    elapsedMs: Long,
): Float {
    val delta = kotlin.math.hypot(to.first - from.first, to.second - from.second)
    if (!delta.isFinite()) return 0f
    if (delta <= .00001f) return 1f
    return ((elapsedMs.coerceIn(0L, 20L) * .0025f) / delta).coerceAtMost(1f)
}

/** A wrist in tracking space, with its rotation as a quaternion x, y, z, w. */
internal data class HandAimPose(val position: FloatArray, val rotation: FloatArray)

/**
 * What aims at present. PREVIEW and GRAB mean that both hands are about to hold, or hold, an
 * object.
 */
internal enum class PointerMode {
    OFF,
    GAZE,
    HAND,
    PREVIEW,
    GRAB;

    val reservesDesktop
        get() = this == PREVIEW || this == GRAB
}

/** Who aims, and at what. */
internal data class PointerChoice(val mode: PointerMode, val target: PointerTarget? = null)

/** Hover is observational: it never arms a pinch or changes the monitor pose. */
internal class PointerControl {
    private val hovering = mutableMapOf<String, PointerTarget>()
    private val departedAt = mutableMapOf<String, Long>()
    private val lastHoverAt = mutableMapOf<String, Long>()
    private val handPoses = mutableMapOf<String, HandAimPose>()
    private val hoverPoses = mutableMapOf<String, HandAimPose>()
    private var resumeAfterGrab = 0L
    private var gazeHover: PointerTarget? = null
    var systemGazeEnabled = false
        private set

    private var hoverOrder = 0L
    private var gazeOrder = 0L
    private val handOrder = mutableMapOf<String, Long>()

    fun focusHands(contacts: Map<String, PointerTarget>): Map<String, PointerTarget> =
        contacts.filter { (side, _) ->
            departedAt[side] == null && (gazeHover == null || (handOrder[side] ?: 0L) > gazeOrder)
        }

    fun systemGaze(): PointerTarget? = gazeHover

    /**
     * Native hover left this hand's surface; its retained target is only a stationary-hand
     * fallback.
     */
    fun departed(side: String) = departedAt[side] != null

    /**
     * System gaze events also arrive on magnifiers; any of them means eye-and-hand aiming is on.
     */
    fun noteSystemGaze() {
        systemGazeEnabled = true
    }

    val meshes = mutableMapOf<Int, MonitorMesh?>()
    private val nativeOwners = mutableSetOf<Int>()
    val nativeManipulating: Boolean
        get() = nativeOwners.isNotEmpty()

    fun nativeManipulation(monitor: Int, active: Boolean) {
        if (active) nativeOwners.add(monitor) else nativeOwners.remove(monitor)
    }

    fun hover(
        monitor: Int,
        side: String,
        point: FloatArray?,
        flat: FloatArray?,
        width: Float,
        height: Float,
        nowMs: Long = 0,
    ) {
        if (side == "GAZE") {
            systemGazeEnabled = true
            gazeOrder = ++hoverOrder
            gazeHover =
                if (point != null && flat != null)
                    PointerTarget(
                            monitor,
                            flat[0] / width + .5f,
                            .5f - flat[1] / height,
                            point.copyOf(),
                        )
                        .takeIf {
                            it.u.isFinite() && it.v.isFinite() && it.u in 0f..1f && it.v in 0f..1f
                        }
                else null
            return
        }
        if (side !in listOf("LEFT", "RIGHT")) return
        if (point == null || flat == null) {
            // Native mesh replacement can briefly end/restart hover. Avoid a gaze takeover
            // during that handoff; actual hand tracking loss is still removed immediately.
            if (hovering[side]?.monitor == monitor) departedAt[side] = nowMs
            return
        }
        val u = flat[0] / width + .5f
        val v = .5f - flat[1] / height
        if (!u.isFinite() || !v.isFinite() || u !in 0f..1f || v !in 0f..1f) {
            if (hovering[side]?.monitor == monitor) hovering.remove(side)
            return
        }
        hovering[side] = PointerTarget(monitor, u, v, point.copyOf())
        handPoses[side]?.let { hoverPoses[side] = it }
        lastHoverAt[side] = nowMs
        handOrder[side] = ++hoverOrder
        departedAt.remove(side)
    }

    fun contactTime(side: String?) = lastHoverAt[side]

    fun rejectHand(side: String) {
        hovering.remove(side)
        departedAt.remove(side)
        lastHoverAt.remove(side)
        handPoses.remove(side)
        hoverPoses.remove(side)
        handOrder.remove(side)
    }

    fun aimedAt(monitor: Int) =
        gazeHover?.monitor == monitor || hovering.values.any { it.monitor == monitor }

    fun clearMonitor(monitor: Int) {
        if (gazeHover?.monitor == monitor) gazeHover = null
        hovering.entries.removeAll { it.value.monitor == monitor }
        meshes.remove(monitor)
        nativeOwners.remove(monitor)
    }

    fun clear(resetAiming: Boolean = false) {
        if (resetAiming) systemGazeEnabled = false
        nativeOwners.clear()
        resumeAfterGrab = 0
        gazeHover = null
        handOrder.clear()
        hovering.clear()
        departedAt.clear()
        lastHoverAt.clear()
        handPoses.clear()
        hoverPoses.clear()
    }

    fun hands(
        tracked: Set<String>,
        nowMs: Long = 0,
        poses: Map<String, HandAimPose> = emptyMap(),
    ): Map<String, PointerTarget> {
        // The OS aim ray can remain valid through a brief missing joint sample. Fresh
        // native hover is authoritative; once both streams stop, discard the stale target.
        hovering.keys.removeAll { it !in tracked && nowMs - (lastHoverAt[it] ?: 0) >= 80 }
        handPoses.clear()
        handPoses.putAll(poses)
        fun stationary(side: String): Boolean {
            val current = poses[side] ?: return false
            val anchor = hoverPoses[side] ?: return false
            val movement =
                kotlin.math.sqrt(
                    (0..2).sumOf {
                        val d = current.position[it] - anchor.position[it]
                        (d * d).toDouble()
                    }
                )
            val rotation =
                kotlin.math.abs(
                    (0..3).sumOf { (current.rotation[it] * anchor.rotation[it]).toDouble() }
                )
            return side in tracked &&
                movement < .015 &&
                rotation > kotlin.math.cos(Math.toRadians(2.5))
        }
        // A stationary tracked hand has no expiry. An SDK hover-exit caused by idle fading
        // cannot erase a still-valid contact; real motion/rotation away still releases it.
        hovering.keys.removeAll {
            departedAt[it]?.let { left -> nowMs - left >= 80 && !stationary(it) } == true
        }
        departedAt.keys.retainAll(hovering.keys)
        lastHoverAt.keys.retainAll(hovering.keys)
        hoverPoses.keys.retainAll(hovering.keys)
        handOrder.keys.retainAll(hovering.keys)
        return hovering.toMap()
    }

    fun choose(
        enabled: Boolean,
        gaze: PointerTarget?,
        hands: Map<String, PointerTarget>,
        grabbing: Boolean,
        nowMs: Long = 0,
        previewHands: Map<String, PointerTarget> = hands,
    ): PointerChoice {
        if (grabbing) resumeAfterGrab = nowMs + 120
        // Restoring the live surface restarts its native hover sequence. Let both hands
        // repopulate before allowing gaze to take over after releasing a monitor.
        return when {
            grabbing || nowMs < resumeAfterGrab -> PointerChoice(PointerMode.GRAB)
            handPreviewMonitor(previewHands) != null -> PointerChoice(PointerMode.PREVIEW)
            hands.isNotEmpty() ->
                PointerChoice(PointerMode.HAND, hands.maxBy { lastHoverAt[it.key] ?: 0L }.value)
            enabled -> PointerChoice(PointerMode.GAZE, gaze)
            else -> PointerChoice(PointerMode.OFF)
        }
    }
}

/** Retained hover UVs belong to the image; its old 3D point can be behind a resized surface. */
internal fun pointerSurfacePoint(
    target: PointerTarget,
    width: Float,
    height: Float,
    mesh: MonitorMesh?,
): FloatArray {
    val w = mesh?.width ?: width
    val h = mesh?.height ?: height
    val flat = floatArrayOf((target.u - .5f) * w, (.5f - target.v) * h, 0f)
    return mesh?.project(flat, onTriangles = true) ?: flat
}

/** Two rays on different monitors are independent aiming contacts, not a grab pair. */
internal fun handPreviewMonitor(hands: Map<String, PointerTarget>): Int? {
    val left = hands["LEFT"] ?: return null
    val right = hands["RIGHT"] ?: return null
    return left.monitor.takeIf { it == right.monitor }
}
