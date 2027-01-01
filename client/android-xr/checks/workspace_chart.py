#!/usr/bin/env python3
"""The map from viewing directions to desktop pixels, without Android dependencies."""

from kotlin_harness import production, run_check


code = (
    "import kotlin.math.*\n"
    + production(
        "MonitorMesh.kt",
        "MeshBlocks.kt",
        "VectorMath.kt",
        "PoseMath.kt",
        "ViewProjection.kt",
        "ViewerGeometry.kt",
        "FocusRect.kt",
        "MonitorRayHit.kt",
        "WorkspaceChart.kt",
        "CursorTopology.kt",
        "CursorProjection.kt",
        "ScreenPresentation.kt",
    )
    + r"""
class Pose(
    val position: FloatArray = floatArrayOf(0f, 0f, 0f),
    val rotation: FloatArray = floatArrayOf(0f, 0f, 0f, 1f),
)

const val R = 1.4f
fun rad(degrees: Float) = Math.toRadians(degrees.toDouble()).toFloat()
fun turn(x: Float, y: Float, z: Float, degrees: Float): FloatArray {
    val s = sin(rad(degrees) / 2)
    return floatArrayOf(x * s, y * s, z * s, cos(rad(degrees) / 2))
}
/** A point in the seat's frame at an azimuth and elevation in degrees. */
fun at(azimuth: Float, elevation: Float, distance: Float = 1f): FloatArray {
    val a = rad(azimuth)
    val e = rad(elevation)
    return floatArrayOf(sin(a) * cos(e) * distance, sin(e) * distance, -cos(a) * cos(e) * distance)
}
fun near(a: Float, b: Float, tolerance: Float) = abs(a - b) <= tolerance

/** One arrangement: a desktop of the given half angles in front of a seat, all turned by [world]. */
internal class Scene(val curved: Boolean, halfW: Float, halfH: Float, val world: Pose = Pose()) {
    val width = if (curved) 2 * rad(halfW) * R else 2 * tan(rad(halfW)) * R
    val height = if (curved) 2 * rad(halfH) * R else 2 * tan(rad(halfH)) * R
    val desktop = Pose(transformPoint(world, floatArrayOf(0f, 0f, -R)), world.rotation)
    val chart =
        workspaceChart(world.position, world.rotation, desktop, width, height,
            if (curved) floatArrayOf(0f, 0f, 0f) else null)!!
    val mesh =
        if (curved) desktopSphericalMesh(width, height, floatArrayOf(0f, 0f, R), floatArrayOf(0f, 0f, 0f), 0f)
        else null
    /** Desk-space place of an image point, on the surface as it is drawn. */
    fun image(u: Float, v: Float): FloatArray {
        val flat = floatArrayOf((u - .5f) * width, (.5f - v) * height, 0f)
        return transformPoint(desktop, mesh?.project(flat) ?: flat)
    }
    fun see(azimuth: Float, elevation: Float, distance: Float = 1f) =
        transformPoint(world, at(azimuth, elevation, distance))
    fun one(point: FloatArray) = chart.footprint(point, listOf(point))?.single()
}

val sizes = listOf(25f to 14f, 35f to 20f, 45f to 25f, 60f to 25f)

/** Screens side by side with a visible gap keep exact pixels, and nothing jumps between them. */
internal fun checkSpacing() {
    val screens = ScreenPresentation(floatArrayOf(0f, 0f, .5f, 1f, .5f, .2f, 1f, 1f), .1f, FocusRect(0f, 0f, 2000f, 1000f))
    for (i in 0..40) for (j in 0..40) {
        val exact = screens.desktopPoint(i / 40f, j / 40f) ?: continue
        val p = screens.surroundingDesktopPoint(i / 40f, j / 40f)!!
        check(near(p.first, exact.first, .0001f) && near(p.second, exact.second, .0001f))
    }
    // The visible outer edge of a screen is its last pixel, so what touches it there touches it here.
    check(near(screens.surroundingDesktopPoint(.975f, .6f)!!.first, 1f, .0001f))
    val across = (-400..1400).map { screens.surroundingDesktopPoint(it / 1000f, .6f)!!.first }
    check(across.zipWithNext().all { (a, b) -> b - a > -.0001f && b - a < .003f }) { "spacing jumps" }
    check(near(across.last(), 1.4f, .03f) && near(across.first(), -.4f, .03f))
}

/** [WorkspaceChart.direction] undoes the map. */
internal fun checkInverse() {
    for (curved in listOf(false, true)) for ((w, h) in sizes) {
        val scene = Scene(curved, w, h, Pose(floatArrayOf(1f, 2f, 3f), turn(.6f, .8f, 0f, 70f)))
        for (i in -8..12) for (j in -6..10) {
            val u = i / 4f
            val v = j / 4f
            val way = scene.chart.direction(u, v)
            val p = scene.one(FloatArray(3) { scene.world.position[it] + way[it] }) ?: continue
            // Behind the wearer left meets right, and near the poles all azimuths meet.
            if (abs(u - .5f) * 2 * w > 170f || abs(v - .5f) * 2 * h > 60f) continue
            check(near(p.first, u, .002f) && near(p.second, v, .002f)) { "curved=$curved $w $u,$v came back as $p" }
        }
    }
}

/** Panes that touch, overlap or miss the desktop in view do the same in pixels. */
internal fun checkPaneBounds() {
    val pixels = FocusRect(0f, 0f, 1920f, 1080f)
    val whole = FocusRect(0f, 0f, 1f, 1f)
    for (curved in listOf(false, true)) for ((w, h) in sizes) {
        val scene = Scene(curved, w, h)
        fun bounds(azimuth: Float, half: Float, region: FocusRect = whole): FocusRect {
            val d = .8f
            val size = 2 * tan(rad(half)) * d
            val pose = Pose(scene.see(azimuth, 0f, d), turn(0f, 1f, 0f, -azimuth))
            return surfaceFootprint(scene.chart, pose, size, size, null, region, pixels)!!.bounds
        }
        val touching = bounds(w + 6f, 6f)
        check(near(touching.left, 1920f, 1920f * .003f)) { "curved=$curved $w touching at ${touching.left}" }
        check(bounds(w + 8f, 6f).left > 1920f && bounds(w + 4f, 6f).left < 1920f)
        check(near(touching.centerV, 540f, 1f))
        // Only the visible part of a fitted image counts.
        check(bounds(w + 6f, 6f, FocusRect(.25f, 0f, .75f, 1f)).left > touching.left + 1f)
        // A pane past the side keeps a finite place, which the old projection could not give.
        check(bounds(110f, 6f).let { it.left.isFinite() && it.left > touching.right })
    }
    // High above the origin's horizon a thin curved panel stays thin, and as wide as it looks.
    val scene = Scene(true, 19f, 12f)
    for (elevation in listOf(0f, 25f, 38f)) {
        val above = Pose(scene.see(0f, elevation, 1.2f), turn(1f, 0f, 0f, elevation))
        val wide = 2 * rad(19f) * 1.2f
        val seen = surfaceFootprint(scene.chart, above, wide, wide * .06f, floatArrayOf(0f, 0f, 0f), whole, pixels)!!
        val tall = 1080f * .06f * 19f / 12f
        fun height(points: List<Float>) = points.max() - points.min()
        check(seen.bounds.bottom - seen.bounds.top < tall * 1.15f) { "panel at $elevation: ${seen.bounds}" }
        if (elevation > 30f) check(height(seen.outline.map { it.second }) > tall * 1.5f)
        check(near(seen.bounds.right - seen.bounds.left, 1920f, 1920f * .3f) && near(seen.bounds.centerU, 960f, 1f))
    }
}

/** A menu continues its parent's picture, so a pixel has one place whichever of them shows it. */
internal fun checkContinuedMenu() {
    val shown = FocusRect(-300f, 120f, 500f, 620f)
    val window = FocusRect(18f, 2400f, 1298f, 3200f)
    val menu = FocusRect(905f, 2552f, 1352f, 3093f)
    val own = cursorPatch("window", shown, window, 1f, true)
    val on = cursorPatch("menu", continuedBounds(shown, window, menu)!!, menu, 1f, true)
    for (x in listOf(905f, 967f, 1297f)) for (y in listOf(2552f, 3072f, 3092f)) {
        fun place(patch: CursorPatch): Pair<Float, Float> {
            val (bounds, source) = patch.viewBounds to patch.source
            return bounds.left + (x - source.left) / (source.right - source.left) * (bounds.right - bounds.left) to
                bounds.top + (y - source.top) / (source.bottom - source.top) * (bounds.bottom - bounds.top)
        }
        val a = place(own)
        val b = place(on)
        check(near(a.first, b.first, .01f) && near(a.second, b.second, .01f)) { "$x,$y is at $a and $b" }
    }
    check(continuedBounds(shown, FocusRect(5f, 5f, 5f, 9f), menu) == null)
}

fun main() {
    checkContinuedMenu()
    checkSpacing()
    checkInverse()
    checkPaneBounds()
    val reclined = Pose(floatArrayOf(.3f, 1.1f, -.4f), multiplyQuaternion(turn(1f, 0f, 0f, 85f), turn(0f, 0f, 1f, 90f)))
    for (curved in listOf(false, true)) for ((w, h) in sizes) {
        val scene = Scene(curved, w, h)
        val turned = Scene(curved, w, h, reclined)
        val label = "curved=$curved ${w}x$h"
        // What lies on the desktop gets the pixel that is seen there.
        for (i in 0..20) for (j in 0..20) {
            val u = i / 20f
            val v = j / 20f
            val p = scene.one(scene.image(u, v)) ?: error("$label lost image point $u,$v")
            check(near(p.first, u, .001f) && near(p.second, v, .001f)) { "$label $u,$v became $p" }
        }
        var previousRow: List<Pair<Float, Float>>? = null
        for (elevation in -60..60 step 5) {
            val row = (-175..175 step 5).map { azimuth ->
                val p = scene.one(scene.see(azimuth.toFloat(), elevation.toFloat()))
                    ?: error("$label did not place $azimuth,$elevation")
                // Only directions count, and only relative to the origin's axes.
                val far = scene.one(scene.see(azimuth.toFloat(), elevation.toFloat(), .4f))!!
                val other = turned.one(turned.see(azimuth.toFloat(), elevation.toFloat()))!!
                check(near(p.first, far.first, .0005f) && near(p.second, far.second, .0005f))
                check(near(p.first, other.first, .002f) && near(p.second, other.second, .002f)) {
                    "$label $azimuth,$elevation is $p, and $other when everything is turned"
                }
                p
            }
            // Further right or up is always further right or up in the map.
            check(row.zipWithNext().all { (a, b) -> b.first > a.first }) { "$label folds at $elevation" }
            previousRow?.let { below ->
                check(row.zip(below).all { (a, b) -> a.second < b.second }) { "$label folds below $elevation" }
            }
            previousRow = row
        }
        // Beside the desktop, equal angles are equal steps.
        val steps = (0..4).map { scene.one(scene.see(w + 10f + it * 15f, 0f))!!.first }.zipWithNext { a, b -> b - a }
        check(steps.all { near(it, steps[0], .001f) }) { "$label steps $steps" }
        // No jump on the way across the edge.
        for (v in listOf(.02f, .3f, .5f, .98f)) {
            val edge = scene.image(1f, v)
            fun beside(du: Float): Pair<Float, Float> {
                val inside = scene.image(1f - .002f, v)
                return scene.one(FloatArray(3) { edge[it] + (edge[it] - inside[it]) / .002f * du })!!
            }
            val a = beside(-.0005f)
            val b = beside(.0005f)
            check(b.first > a.first && b.first - a.first < .003f && abs(b.second - a.second) < .002f) { "$label jumps at $v: $a $b" }
        }
        // A surface behind the wearer stays in one piece.
        val centre = scene.see(180f, 5f)
        val behind = scene.chart.footprint(centre, listOf(-15f, -5f, 5f, 15f).map { scene.see(180f + it, 5f) })!!
        val pieces = behind.zipWithNext { a, b -> abs(b.first - a.first) }
        check(pieces.all { near(it, pieces[0], pieces[0] * .6f) }) { "$label split $behind" }
        // Straight up there is no left or right.
        check(scene.one(scene.see(20f, 85f)) == null)
    }
    // Everything a nearly closed sphere covers still gets its own pixel.
    val huge = Scene(true, 170f, 100f)
    for (azimuth in -120..120 step 10) for (elevation in -40..40 step 10) {
        val seen = huge.see(azimuth.toFloat(), elevation.toFloat())
        val p = huge.one(seen) ?: error("huge desktop lost $azimuth,$elevation")
        val back = subtract(huge.image(p.first, p.second), huge.world.position)
        check(distance(normalize3(back), normalize3(seen)) < .01f) { "huge $azimuth,$elevation" }
    }
    // A desktop that is turned against the origin keeps its own image coordinates.
    val tilted = Pose(floatArrayOf(0f, 0f, -R), turn(0f, 0f, 1f, 30f))
    val tiltedChart = workspaceChart(floatArrayOf(0f, 0f, 0f), Pose().rotation, tilted, 1.6f, .9f, floatArrayOf(0f, 0f, 0f))!!
    val rightOf = transformPoint(tilted, floatArrayOf(1.4f, 0f, 0f))
    val beside = tiltedChart.footprint(rightOf, listOf(rightOf))!!.single()
    check(beside.first > 1f && abs(beside.second - .5f) < .1f) { "tilted $beside" }
    // Unusable input gives no chart.
    check(workspaceChart(floatArrayOf(0f, 0f, 0f), Pose().rotation, Pose(at(0f, 88f, R)), 1f, 1f, floatArrayOf(0f, 0f, 0f)) == null)
    check(workspaceChart(floatArrayOf(0f, 0f, -3f), Pose().rotation, Pose(floatArrayOf(0f, 0f, -R)), 1f, 1f, null) == null)
    check(workspaceChart(floatArrayOf(0f, 0f, Float.NaN), Pose().rotation, Pose(), 1f, 1f, null) == null)
    println("workspace chart PASS")
}
"""
)

run_check("WorkspaceChartCheck", code)
