package dev.floatdesk.client.pane

import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.VideoGeometry
import dev.floatdesk.client.geometry.clippedVideoGeometry
import dev.floatdesk.client.geometry.cross3
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.multiplyQuaternion
import dev.floatdesk.client.geometry.normalize3
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.geometry.sphericalViewFocus
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.workspace.Pose
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Place a pane that follows the viewer on its radial layer. It has the same exponential-map
 * projection as the desktop. [proposed] is a new centre in desk space. Without it the pane keeps
 * its direction.
 */
internal fun magnifierGeometry(
    window: MagnifiedWindow,
    viewer: Pose,
    units: Float,
    proposed: FloatArray? = null,
    updateMesh: Boolean = true,
): MagnifiedWindow {
    // Perception-space matrices can jitter by a few ULPs. Do not turn that into native mesh
    // uploads.
    val stableUnits = if (abs(units / window.units - 1f) < .001f) window.units else units
    val radius = window.layerDistanceM * stableUnits
    val offset =
        if (proposed == null) window.headOffset
        else {
            val local = viewerInMonitor(proposed, viewer.position, viewer.rotation)
            val length = sqrt(local.sumOf { (it * it).toDouble() }).toFloat()
            if (length > .00001f) FloatArray(3) { local[it] / length } else window.headOffset
        }
    val center = transformPoint(viewer, FloatArray(3) { offset[it] * radius })
    val facing =
        if (window.spherical || proposed != null)
            facingMagnifierRotation(center, viewer, window.desktopRotation ?: viewer.rotation)
        else null
    val headRotation =
        if (proposed != null) {
            val q = viewer.rotation
            multiplyQuaternion(floatArrayOf(-q[0], -q[1], -q[2], q[3]), facing!!)
        } else window.headRotation ?: floatArrayOf(0f, 0f, 0f, 1f)
    val pose =
        Pose(
            center,
            if (window.spherical) facing!! else multiplyQuaternion(viewer.rotation, headRotation),
        )
    val scale = stableUnits / window.units
    val width = window.width * scale
    val height = window.height * scale
    val mesh = projectMagnifier(window, viewer, pose, width, height, updateMesh, .000001f, .00001f)
    return window.copy(
        pose = pose,
        width = width,
        height = height,
        mesh = mesh,
        units = stableUnits,
        headOffset = offset,
        headRotation = headRotation,
    )
}

/**
 * Bring a pane to its content aspect, placement and mesh for one frame, starting from the mesh of
 * [previous]. [updateGeometry] allows the mesh to follow the viewer. Changes of size or projection
 * mode always rebuild it.
 */
internal fun magnifierFrame(
    window: MagnifiedWindow,
    previous: MagnifiedWindow,
    viewer: Pose,
    units: Float,
    updateGeometry: Boolean,
): MagnifiedWindow {
    // The native input surface, resize affordance and image share the content aspect.
    val extent = maxOf(window.width, window.height)
    val ratio = window.sourceWidth.toFloat() / window.sourceHeight.coerceAtLeast(1)
    val fitted =
        window.copy(width = extent * minOf(1f, ratio), height = extent * minOf(1f, 1f / ratio))
    val changed =
        fitted.spherical != previous.spherical ||
            fitted.width != previous.width ||
            fitted.height != previous.height
    val rebuild = updateGeometry || changed || fitted.spherical && previous.mesh == null
    val source = fitted.copy(mesh = if (changed) null else previous.mesh)
    if (source.freePose) {
        val mesh =
            projectMagnifier(
                source,
                viewer,
                source.pose,
                source.width,
                source.height,
                rebuild,
                .003f,
                .003f,
            )
        return source.copy(mesh = mesh)
    }
    return if (fitted.fixed) fixedMagnifierGeometry(source, viewer, updateMesh = rebuild)
    else magnifierGeometry(source, viewer, units, updateMesh = rebuild)
}

/**
 * Like [magnifierFrame] for a pane whose pose and size are already final: only the mesh is built.
 */
internal fun projectPaneAtPlacement(
    window: MagnifiedWindow,
    previous: MagnifiedWindow,
    viewer: Pose,
    updateGeometry: Boolean,
): MagnifiedWindow {
    val sameMode = window.spherical == previous.spherical
    val source = window.copy(mesh = previous.mesh.takeIf { sameMode })
    return source.copy(
        mesh =
            projectMagnifier(
                source,
                viewer,
                source.pose,
                source.width,
                source.height,
                updateGeometry,
                .003f,
                .003f,
            )
    )
}

/**
 * Turn a pane with a given centre to the viewer. An anchored pane keeps its saved centre. Other
 * panes are moved along the sightline to their layer. [proposed] is a new centre in desk space.
 */
internal fun fixedMagnifierGeometry(
    window: MagnifiedWindow,
    viewer: Pose,
    proposed: FloatArray? = null,
    updateMesh: Boolean = true,
): MagnifiedWindow {
    val requested = proposed ?: window.requestedPosition ?: window.pose.position
    fun unit(v: FloatArray): FloatArray {
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat().coerceAtLeast(.00001f)
        return FloatArray(3) { v[it] / n }
    }
    val normal = unit(FloatArray(3) { viewer.position[it] - requested[it] })
    val range =
        if (window.anchoredPlacement) distance(window.pose.position, viewer.position)
        else window.layerDistanceM * window.units
    val center =
        if (window.anchoredPlacement && proposed == null) requested
        else FloatArray(3) { viewer.position[it] - normal[it] * range }
    val rotation =
        if (window.spherical || proposed != null)
            facingMagnifierRotation(center, viewer, window.desktopRotation ?: window.pose.rotation)
        else window.pose.rotation
    val pose = Pose(center, rotation)
    val mesh =
        projectMagnifier(
            window,
            viewer,
            pose,
            window.width,
            window.height,
            updateMesh,
            .003f,
            .003f,
        )
    return window.copy(
        pose = pose,
        mesh = mesh,
        requestedPosition = if (window.anchoredPlacement) center else requested,
    )
}

/** Preserve every video triangle and add an exterior frame ring; content is never inset/covered. */
internal fun framedMagnifierGeometry(window: MagnifiedWindow): VideoGeometry {
    val mesh =
        window.mesh
            ?: return clippedVideoGeometry(
                window.width + .01f * window.units,
                window.height + .01f * window.units,
                null,
                floatArrayOf(0f, 0f, 1f, 1f),
                0f,
            )
    val pad = .005f * window.units
    val width = window.width
    val height = window.height
    val expanded =
        MonitorMesh(
            width + 2 * pad,
            height + 2 * pad,
            mesh.eye,
            columns = mesh.columns,
            rows = mesh.rows,
            focus = mesh.focus,
            center = mesh.center,
            planar = mesh.planar,
        )
    val perimeter = buildList {
        for (c in 0..mesh.columns) add(c)
        for (r in 1..mesh.rows) add(r * (mesh.columns + 1) + mesh.columns)
        for (c in mesh.columns - 1 downTo 0) add(mesh.rows * (mesh.columns + 1) + c)
        for (r in mesh.rows - 1 downTo 1) add(r * (mesh.columns + 1))
    }
    val positions = mesh.positions.toMutableList()
    val uv = ArrayList<Float>()
    val indices = mesh.indices.toMutableList()
    fun tex(u: Float, v: Float) {
        uv.add(((pad + u * width) / (width + 2 * pad)).coerceIn(0f, 1f))
        uv.add((1f - (pad + v * height) / (height + 2 * pad)).coerceIn(0f, 1f))
    }
    for (i in 0 until mesh.positions.size / 3) tex(mesh.texCoords[i * 2], mesh.texCoords[i * 2 + 1])
    val base = mesh.positions.size / 3
    for (i in perimeter) {
        val u = mesh.texCoords[i * 2]
        val v = mesh.texCoords[i * 2 + 1]
        val x = (u - .5f) * width + if (u == 0f) -pad else if (u == 1f) pad else 0f
        val y = (.5f - v) * height + if (v == 0f) pad else if (v == 1f) -pad else 0f
        positions.addAll(expanded.project(floatArrayOf(x, y, 0f)).toList())
        uv.add(
            if (u == 0f) 0f
            else if (u == 1f) 1f else ((pad + u * width) / (width + 2 * pad)).coerceIn(0f, 1f)
        )
        uv.add(
            if (v == 0f) 1f
            else if (v == 1f) 0f
            else (1f - (pad + v * height) / (height + 2 * pad)).coerceIn(0f, 1f)
        )
    }
    for (j in perimeter.indices) {
        val next = (j + 1) % perimeter.size
        val a = perimeter[j]
        val b = perimeter[next]
        val c = base + j
        val d = base + next
        indices.addAll(listOf(a, b, c, c, b, d))
    }
    return VideoGeometry(positions.toFloatArray(), uv.toFloatArray(), indices.toIntArray())
}

/**
 * The quaternion (x, y, z, w) of an orthonormal column basis, including rotations beyond 180
 * degrees.
 */
internal fun basisRotation(x: FloatArray, y: FloatArray, z: FloatArray): FloatArray {
    val trace = x[0] + y[1] + z[2]
    return if (trace > 0f) {
        val s = sqrt(trace + 1f) * 2
        floatArrayOf((y[2] - z[1]) / s, (z[0] - x[2]) / s, (x[1] - y[0]) / s, s / 4)
    } else if (x[0] > y[1] && x[0] > z[2]) {
        val s = sqrt(1 + x[0] - y[1] - z[2]) * 2
        floatArrayOf(s / 4, (y[0] + x[1]) / s, (z[0] + x[2]) / s, (y[2] - z[1]) / s)
    } else if (y[1] > z[2]) {
        val s = sqrt(1 + y[1] - x[0] - z[2]) * 2
        floatArrayOf((y[0] + x[1]) / s, s / 4, (z[1] + y[2]) / s, (z[0] - x[2]) / s)
    } else {
        val s = sqrt(1 + z[2] - x[0] - y[1]) * 2
        floatArrayOf((z[0] + x[2]) / s, (z[1] + y[2]) / s, s / 4, (x[1] - y[0]) / s)
    }
}

/**
 * The rotation that turns a pane at [center] to the viewer. Its top follows the vertical axis of
 * [horizontalRotation], or that rotation's depth axis when the sightline is nearly vertical.
 */
internal fun facingMagnifierRotation(
    center: FloatArray,
    viewer: Pose,
    horizontalRotation: FloatArray,
): FloatArray {
    val normal = normalize3(FloatArray(3) { viewer.position[it] - center[it] })
    var vertical = rotateVector(horizontalRotation, 0f, 1f, 0f)
    if (abs((0..2).sumOf { (vertical[it] * normal[it]).toDouble() }) > .999)
        vertical = rotateVector(horizontalRotation, 0f, 0f, 1f)
    val right = normalize3(cross3(vertical, normal))
    val up = normalize3(cross3(normal, right))
    return basisRotation(right, up, normal)
}

/**
 * The mesh of a pane at [pose], reusing the current one where possible. Callers budget [update],
 * because a new mesh can lead to a native upload.
 *
 * The tolerances are how far the eye (scene units) and the view focus (pane-local units) may move
 * before a curved mesh is rebuilt. Without [update], only a change of size or projection mode
 * rebuilds it.
 */
internal fun projectMagnifier(
    window: MagnifiedWindow,
    viewer: Pose,
    pose: Pose,
    width: Float,
    height: Float,
    update: Boolean,
    eyeTolerance: Float,
    focusTolerance: Float,
): MonitorMesh? {
    val eye = viewerInMonitor(viewer.position, pose.position, pose.rotation)
    val old = window.mesh
    if (
        !update &&
            old != null &&
            old.planar == !window.spherical &&
            old.width == width &&
            old.height == height
    )
        return old
    val same =
        old != null &&
            old.planar == !window.spherical &&
            old.width == width &&
            old.height == height &&
            eye.indices.all { abs(eye[it] - old.eye[it]) < eyeTolerance }
    if (!window.spherical) {
        if (old?.planar == true && old.width == width && old.height == height) return old
        return MonitorMesh(
            width,
            height,
            eye,
            columns = 32,
            rows = 20,
            focus = floatArrayOf(0f, 0f),
            planar = true,
        )
    }
    if (!update && same) return old
    val reference =
        if (same) old!!
        else MonitorMesh(width, height, eye, columns = 32, rows = 20, focus = floatArrayOf(0f, 0f))
    val direction = rotateVector(viewer.rotation, 0f, 0f, -1f)
    val end =
        viewerInMonitor(
            FloatArray(3) { viewer.position[it] + direction[it] },
            pose.position,
            pose.rotation,
        )
    val focus =
        sphericalViewFocus(reference, FloatArray(3) { end[it] - eye[it] }) ?: floatArrayOf(0f, 0f)
    if (
        same && focus.indices.all { abs(focus[it] - (old!!.focus?.get(it) ?: 0f)) < focusTolerance }
    )
        return old
    return MonitorMesh(width, height, eye, columns = 32, rows = 20, focus = focus)
}
