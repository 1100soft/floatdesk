#!/usr/bin/env python3
"""A new magnifier is a copy below the one whose button was pressed: same size, same turn, free place."""

from kotlin_harness import production, run_check

sources = production(
    "MonitorMesh.kt",
    "MeshBlocks.kt",
    "VectorMath.kt",
    "PoseMath.kt",
    "ViewProjection.kt",
    "ViewerGeometry.kt",
    "FocusRect.kt",
    "PinchPolicy.kt",
    "ViewGestureSettings.kt",
    "WorkspaceModel.kt",
    "DeskLayout.kt",
    "WorkspacePlacement.kt",
    "ViewLayers.kt",
    "OriginTransforms.kt",
    "LayoutRecords.kt",
    "WorkspaceEdits.kt",
    "MagnifierCap.kt",
    "WorkspaceChart.kt",
    "CursorTopology.kt",
    "VideoGeometry.kt",
    "CursorProjection.kt",
    "LayoutProjection.kt",
    "MagnifiedWindow.kt",
    "MagnifierGeometry.kt",
    "SupportSeats.kt",
    "NewMagnifier.kt",
)
checks = """
internal class WorkspaceStore {
    val viewerReference: Pose? = null
    val viewerUnitsPerMeter = 1f
    fun save(workspace: WorkspaceFile) {}
}

private val leaning = normalized(floatArrayOf(.2f, -.35f, .25f, .88f))
private fun normalized(q: FloatArray): FloatArray {
    val length = sqrt(q.sumOf { (it * it).toDouble() }).toFloat()
    return FloatArray(4) { q[it] / length }
}
private fun near(a: FloatArray, b: FloatArray, slack: Float = 1e-4f) = a.indices.all { abs(a[it] - b[it]) < slack }

/** A layout around a seat that is turned in any way, with an origin somewhere in front of it. */
private fun layout(seat: LayoutSeat, origin: Pose, vararg magnifiers: FixedMagnifierPlacement) =
    WorkspaceFile(layoutOrigin = origin, layoutSeat = seat, sphericalWarp = true,
        layouts = mutableMapOf("Desk" to mutableListOf(MonitorPlacement("screen", "source", origin, 1.2f, .7f, 0f, 1920, 1080, 60))),
        activeLayout = "Desk", fixedMagnifiers = magnifiers.toList())

/** A pane facing the seat at [yaw] and [pitch], turned by [roll] around the view direction. */
private fun seated(file: WorkspaceFile, id: String, yaw: Float, pitch: Float, roll: Float, range: Float, width: Float): FixedMagnifierPlacement {
    val seat = file.localSeat(1f)
    val turn = multiplyQuaternion(floatArrayOf(0f, sin(-yaw / 2), 0f, cos(yaw / 2)),
        multiplyQuaternion(floatArrayOf(sin(pitch / 2), 0f, 0f, cos(pitch / 2)), floatArrayOf(0f, 0f, sin(roll / 2), cos(roll / 2))))
    val rotation = multiplyQuaternion(seat.rotation, turn)
    val back = rotateVector(rotation, 0f, 0f, 1f)
    return FixedMagnifierPlacement(id, Pose(FloatArray(3) { seat.position[it] - back[it] * range }, rotation), width, width * .6f, true)
}

/** Where [pane] lies in the axes of [from], as angles to the right and up, seen from the seat. */
private fun offset(file: WorkspaceFile, from: FixedMagnifierPlacement, pane: FixedMagnifierPlacement): Pair<Float, Float> {
    val ray = normalize3(subtract(pane.pose.position, file.localSeat(1f).position))
    fun along(x: Float, y: Float, z: Float) = dot(ray, rotateVector(from.pose.rotation, x, y, z))
    return atan2(along(1f, 0f, 0f), along(0f, 0f, -1f)) to atan2(along(0f, 1f, 0f), along(0f, 0f, -1f))
}

private fun checkCopy() {
    val seats = listOf(LayoutSeat(), LayoutSeat(listOf(.3f, -.4f, .9f), leaning.toList()))
    val origins = listOf(Pose(), Pose(floatArrayOf(3f, 1f, -2f), leaning))
    for (seat in seats) for (origin in origins) for (roll in listOf(0f, .6f)) for (pitch in listOf(0f, -.5f, 1.2f)) {
        val empty = layout(seat, origin)
        val source = seated(empty, "a", .3f, pitch, roll, 1.1f, .8f)
        val other = seated(empty, "b", -1.2f, pitch, 0f, 1f, .5f)
        val file = layout(seat, origin, source, other)
        val one = file.withCopiedMagnifier("c", "a", emptyMap())!!
        val copy = one.fixedMagnifiers.last()
        check(one.fixedMagnifiers.take(2) == listOf(source, other) && copy.id == "c")
        check(copy.widthM == source.widthM && copy.heightM == source.heightM && copy.freePose)
        // Right below it, as the original is turned, and at its distance.
        val (x, y) = offset(file, source, copy)
        val angle = source.heightM / 1.1f
        check(abs(x) < 1e-3f && y < -angle && y > -angle - .04f) { "$x $y $angle" }
        check(abs(distance(copy.pose.position, file.localSeat(1f).position) - 1.1f) < 1e-3f)
        // It faces the seat and its sides are parallel to those of the original: no tilt.
        check(near(rotateVector(copy.pose.rotation, 1f, 0f, 0f), rotateVector(source.pose.rotation, 1f, 0f, 0f), 1e-3f))
        val towards = normalize3(subtract(file.localSeat(1f).position, copy.pose.position))
        check(near(rotateVector(copy.pose.rotation, 0f, 0f, 1f), towards, 1e-3f))
        // The same button again: below the first copy, not on it.
        val two = one.withCopiedMagnifier("d", "a", emptyMap())!!
        val (x2, y2) = offset(file, source, two.fixedMagnifiers.last())
        check(abs(x2) < 1e-3f && abs(y2 - 2 * y) < 1e-3f) { "$y $y2" }
        // The button of the copy leads to the same free place.
        check(near(one.withCopiedMagnifier("d", "c", emptyMap())!!.fixedMagnifiers.last().pose.position, two.fixedMagnifiers.last().pose.position, 1e-3f))
    }
}

private fun checkSource() {
    val empty = layout(LayoutSeat(), Pose())
    check(empty.withCopiedMagnifier("x", "a", emptyMap()) == null)
    val a = seated(empty, "a", 0f, 0f, 0f, 1f, .5f)
    val b = seated(empty, "b", 1f, 0f, 0f, 1f, .7f)
    val file = layout(LayoutSeat(), Pose(), a, b)
    // The button in the settings belongs to no magnifier. One that is gone counts as none.
    for (source in listOf(null, "gone")) check(file.withCopiedMagnifier("c", source, emptyMap())!!.fixedMagnifiers.last().widthM == .7f)
    // What is shown may be lower than what was saved, and the copy then is closer.
    val low = file.withCopiedMagnifier("c", "a", mapOf("a" to (.5f to .1f)))!!.fixedMagnifiers.last()
    val (_, y) = offset(file, a, low)
    check(y < -.1f && y > -.14f && low.heightM == a.heightM)
}

private fun checkFirst() {
    val seat = LayoutSeat(listOf(0f, 0f, 1f), leaning.toList())
    val origin = WorkspaceFile(layoutSeat = seat, layoutOrigin = Pose()).levelOriginAt(floatArrayOf(0f, 0f, 0f), 1f)!!
    val straight = layout(LayoutSeat(), Pose())
    val tilted = FixedMagnifierPlacement("a", Pose(floatArrayOf(.3f, .1f, 0f), leaning), .6f, .4f)
    val placed = straight.withFirstMagnifier(tilted, 1.5f, 1f).fixedMagnifiers.single()
    val eye = straight.localSeat(1f)
    val (x, y) = offset(straight, seated(straight, "ahead", 0f, 0f, 0f, 1f, 1f), placed)
    // Centered below the desktop and level, however the head was held.
    check(abs(x) < 1e-3f && y < -.25f) { "$x $y" }
    check(abs(rotateVector(placed.pose.rotation, 1f, 0f, 0f)[1]) < 1e-3f)
    check(placed.widthM == .6f && placed.heightM == .4f && placed.freePose)
    check(near(rotateVector(placed.pose.rotation, 0f, 0f, 1f), normalize3(subtract(eye.position, placed.pose.position)), 1e-3f))
    check(straight.withFirstMagnifier(tilted, 1.5f, 1f).cursorMapReference === straight.cursorMapReference)
    check(origin.rotation.all { it.isFinite() })
}

fun main() {
    checkCopy(); checkSource(); checkFirst()
    println("PASS new magnifier: copy below its original, free places, source, first one level below the desktop")
}
"""
run_check("NewMagnifierCheck", "import kotlin.math.*\n" + sources + checks)
