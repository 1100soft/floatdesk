package dev.floatdesk.client.diagnostics

import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.dot
import dev.floatdesk.client.geometry.focusViewHalfAngles
import dev.floatdesk.client.surface.dot

/** Panels border the maximum Focus rectangle, rather than the outer headset field of view. */
internal data class HudPanelBox(val width: Float, val height: Float, val x: Float, val y: Float)

/**
 * The four diagnostics panels at the edges of the view: two above and two below the center that is
 * kept free. The angles are half angles of the view in radians, and the boxes lie on a plane at
 * [distance].
 */
internal fun peripheralHudPanels(
    horizontal: Float,
    vertical: Float,
    distance: Float,
): List<HudPanelBox> {
    val h = horizontal.takeIf { it.isFinite() && it > .1f } ?: .6f
    val v = vertical.takeIf { it.isFinite() && it > .1f } ?: .5f
    val focused = focusViewHalfAngles(h, v)
    val innerX = kotlin.math.tan(focused.first) * distance
    val innerY = kotlin.math.tan(focused.second) * distance
    val margin = kotlin.math.tan(Math.toRadians(.6).toFloat()) * distance
    val available =
        (kotlin.math.tan(v * .95f) * distance - innerY - margin).coerceAtLeast(distance * .01f)
    val height = minOf(innerX * .46f, available)
    val width = height * 2f
    return listOf(-1f to 1f, 1f to 1f, -1f to -1f, 1f to -1f).map { (x, y) ->
        HudPanelBox(
            width,
            height,
            x * (width * .5f + margin * .5f),
            y * (innerY + margin + height * .5f),
        )
    }
}

/**
 * Fixed layout of one HUD texture; source rectangles are reused by drawing and spherical mesh
 * clipping.
 */
internal data class HudSurfaceLayout(
    val width: Float,
    val height: Float,
    val pixelWidth: Int,
    val pixelHeight: Int,
    val regions: List<FocusRect>,
)

/**
 * One surface that holds all four panels, with its pixel size and the panels as image areas from 0
 * to 1.
 */
internal fun hudSurfaceLayout(
    horizontal: Float,
    vertical: Float,
    distance: Float,
): HudSurfaceLayout {
    // FOV noise cannot resize or re-anchor the canvas on every text refresh.
    fun stable(angle: Float) =
        if (angle.isFinite()) kotlin.math.round(angle * 100f) / 100f else angle
    val boxes = peripheralHudPanels(stable(horizontal), stable(vertical), distance)
    val width = boxes.maxOf { kotlin.math.abs(it.x) + it.width * .5f } * 2f
    val height = boxes.maxOf { kotlin.math.abs(it.y) + it.height * .5f } * 2f
    val scale = 2048f / maxOf(width, height)
    val pixelWidth = maxOf(2, (width * scale).toInt() / 2 * 2)
    val pixelHeight = maxOf(2, (height * scale).toInt() / 2 * 2)
    return HudSurfaceLayout(
        width,
        height,
        pixelWidth,
        pixelHeight,
        boxes.map {
            FocusRect(
                .5f + (it.x - it.width * .5f) / width,
                .5f - (it.y + it.height * .5f) / height,
                .5f + (it.x + it.width * .5f) / width,
                .5f - (it.y - it.height * .5f) / height,
            )
        },
    )
}

/** Project each spherical glyph patch onto its foreground tangent UI surface. */
internal data class HudForegroundPatch(
    val width: Float,
    val height: Float,
    val position: FloatArray,
    val normal: FloatArray,
    val up: FloatArray,
    val vertices: FloatArray,
    val columns: Int = 16,
    val rows: Int = 8,
) {
    val right =
        floatArrayOf(
            up[1] * normal[2] - up[2] * normal[1],
            up[2] * normal[0] - up[0] * normal[2],
            up[0] * normal[1] - up[1] * normal[0],
        )
    val perimeter =
        IntArray(2 * (columns + rows)).also { edge ->
            var i = 0
            for (c in 0..columns) edge[i++] = c
            for (r in 1..rows) edge[i++] = r * (columns + 1) + columns
            for (c in columns - 1 downTo 0) edge[i++] = rows * (columns + 1) + c
            for (r in rows - 1 downTo 1) edge[i++] = r * (columns + 1)
        }
}

/** The panels as nearly flat patches of the curved surface, relative to the viewer. */
internal fun hudForegroundPatches(
    horizontal: Float,
    vertical: Float,
    distance: Float,
    spherical: Boolean = true,
): List<HudForegroundPatch> {
    val layout = hudSurfaceLayout(horizontal, vertical, distance)
    val sphere =
        MonitorMesh(
            layout.width,
            layout.height,
            floatArrayOf(0f, 0f, distance),
            focus = floatArrayOf(0f, 0f),
            planar = !spherical,
        )
    fun dot(a: FloatArray, b: FloatArray) = (0..2).sumOf { (a[it] * b[it]).toDouble() }.toFloat()
    fun cross(a: FloatArray, b: FloatArray) =
        floatArrayOf(
            a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0],
        )
    fun unit(a: FloatArray): FloatArray {
        val n = kotlin.math.sqrt(dot(a, a))
        return FloatArray(3) { a[it] / n }
    }
    fun point(x: Float, y: Float) =
        sphere.project(floatArrayOf(x, y, 0f)).let { floatArrayOf(it[0], it[1], it[2] - distance) }
    return peripheralHudPanels(horizontal, vertical, distance).map { box ->
        val center = point(box.x, box.y)
        val normal =
            if (spherical) unit(FloatArray(3) { -center[it] }) else floatArrayOf(0f, 0f, 1f)
        val right = unit(cross(floatArrayOf(0f, 1f, 0f), normal))
        val up = cross(normal, right)
        val coordinates = FloatArray(17 * 9 * 2)
        for (row in 0..8) for (col in 0..16) {
            val p =
                point(box.x + (col / 16f - .5f) * box.width, box.y + (.5f - row / 8f) * box.height)
            val scale = dot(center, normal) / dot(p, normal)
            val delta = FloatArray(3) { p[it] * scale - center[it] }
            val i = (row * 17 + col) * 2
            coordinates[i] = dot(delta, right)
            coordinates[i + 1] = dot(delta, up)
        }
        val left = coordinates.indices.filter { it % 2 == 0 }.minOf { coordinates[it] }
        val bottom = coordinates.indices.filter { it % 2 == 1 }.minOf { coordinates[it] }
        val width = coordinates.indices.filter { it % 2 == 0 }.maxOf { coordinates[it] } - left
        val height = coordinates.indices.filter { it % 2 == 1 }.maxOf { coordinates[it] } - bottom
        val position =
            FloatArray(3) {
                center[it] + right[it] * (left + width * .5f) + up[it] * (bottom + height * .5f)
            }
        HudForegroundPatch(
            width,
            height,
            position,
            normal,
            up,
            FloatArray(coordinates.size) { i ->
                if (i % 2 == 0) (coordinates[i] - left) / width * 800f
                else (bottom + height - coordinates[i]) / height * 400f
            },
        )
    }
}

/** Hit only the warped glyph/background footprint, leaving the central view transparent to gaze. */
internal fun hudPatchHit(
    origin: FloatArray,
    direction: FloatArray,
    patch: HudForegroundPatch,
): Boolean {
    fun dot(a: FloatArray, b: FloatArray) = (0..2).sumOf { (a[it] * b[it]).toDouble() }.toFloat()
    val denominator = dot(direction, patch.normal)
    if (kotlin.math.abs(denominator) < .000001f) return false
    val distance =
        dot(FloatArray(3) { patch.position[it] - origin[it] }, patch.normal) / denominator
    if (distance <= 0f) return false
    val delta = FloatArray(3) { origin[it] + direction[it] * distance - patch.position[it] }
    val up = patch.up
    val normal = patch.normal
    val right = patch.right
    val x = (dot(delta, right) / patch.width + .5f) * 800f
    val y = (.5f - dot(delta, up) / patch.height) * 400f
    if (x !in 0f..800f || y !in 0f..400f) return false
    val edge = patch.perimeter
    var inside = false
    var previous = edge.last()
    for (current in edge) {
        val ax = patch.vertices[current * 2]
        val ay = patch.vertices[current * 2 + 1]
        val bx = patch.vertices[previous * 2]
        val by = patch.vertices[previous * 2 + 1]
        if ((ay > y) != (by > y) && x < (bx - ax) * (y - ay) / (by - ay) + ax) inside = !inside
        previous = current
    }
    return inside
}

/** Tells whether a sightline meets a visible diagnostics panel. */
internal class HudGazeRegions(private val distance: Float) {
    private var angles = Float.NaN to Float.NaN
    private var patches = emptyList<HudForegroundPatch>()
    private var curved = true

    fun hit(
        origin: FloatArray,
        direction: FloatArray,
        horizontal: Float,
        vertical: Float,
        resources: Boolean,
        visible: Boolean,
        spherical: Boolean = true,
    ): Boolean {
        if (!visible) return false
        val next =
            kotlin.math.round(horizontal * 100f) / 100f to kotlin.math.round(vertical * 100f) / 100f
        if (next != angles || curved != spherical) {
            angles = next
            curved = spherical
            patches = hudForegroundPatches(next.first, next.second, distance, spherical)
        }
        return patches.withIndex().any { (index, patch) ->
            (index >= 2 || resources) && hudPatchHit(origin, direction, patch)
        }
    }
}
