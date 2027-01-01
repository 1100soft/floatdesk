#!/usr/bin/env python3
"""Magnifiers have places with surfaces of their own: how many, who gets which, and what fits on them."""

from kotlin_harness import production, run_check

sources = production(
    "MonitorMesh.kt",
    "MeshBlocks.kt",
    "VectorMath.kt",
    "PoseMath.kt",
    "ViewProjection.kt",
    "ViewerGeometry.kt",
    "FocusRect.kt",
    "InteractionPatches.kt",
    "MonitorRayHit.kt",
    "VideoGeometry.kt",
    "PaneKeys.kt",
    "PopupSheetArea.kt",
    "PopupSheetState.kt",
    "PopupSheet.kt",
    "SphericalCrop.kt",
    "VideoTile.kt",
    "StandardCanvas.kt",
    "MagnifierSlots.kt",
    "MagnifierCap.kt",
    "PaneClearance.kt",
    "RetainedPaneAperture.kt",
    "NativePaneReuse.kt",
)
checks = """
import kotlin.reflect.KProperty
internal class Pose(val position: FloatArray = floatArrayOf(0f, 0f, 0f), val rotation: FloatArray = floatArrayOf(0f, 0f, 0f, 1f)) {
    fun copy(position: FloatArray = this.position, rotation: FloatArray = this.rotation) = Pose(position, rotation)
}
internal data class DesktopWindow(val id: Long, val x: Int, val y: Int, val width: Int, val height: Int,
    val detached: Boolean = false, val drawable: Boolean = true)
internal data class VideoCrop(val left: Float, val top: Float, val right: Float, val bottom: Float, val aspect: Float) {
    val empty get() = right <= left || bottom <= top
}
internal class WindowCaptureLayout(val owner: DesktopWindow, val regions: List<DesktopWindow>) {
    fun crop(window: DesktopWindow) = VideoCrop(0f, 0f, 1f, 1f, 1f)
}
internal data class MagnifiedWindow(val id: Long, val pose: Pose, val width: Float, val height: Float,
    val sourceWidth: Int, val sourceHeight: Int, val spherical: Boolean = false, val mesh: MonitorMesh? = null,
    val units: Float = 1f, val fixed: Boolean = false, val desktopRotation: FloatArray? = null,
    val requestedPosition: FloatArray? = null, val layerDistanceM: Float = 1f,
    val nominalLayerDistanceM: Float? = null, val anchoredPlacement: Boolean = false)
internal object ViewLayers { const val DesktopDistanceM = 5f }
internal class SubmittedPane(val key: String, val ownerId: Long, val geometry: MagnifiedWindow, val source: FocusRect?)
internal class MagnifierContacts {
    fun update(owner: String, side: String, point: Pair<Float, Float>?, window: Long?, now: Long = 0, beam: FloatArray? = null) {}
}
internal class WorkspaceFile(val fixedMagnifiers: List<String>)
internal class State<T>(var value: T) {
    operator fun getValue(owner: Any?, property: KProperty<*>) = value
    operator fun setValue(owner: Any?, property: KProperty<*>, next: T) { value = next }
}
internal fun <T> mutableStateOf(value: T) = State(value)

private const val Units = .568f

private fun checkPlaces() {
    val slots = MagnifierSlots(MaxMagnifiers)
    val empty = slots.assign(emptyList())
    check(empty.size == MaxMagnifiers && empty.map { it.key }.toSet().size == MaxMagnifiers)
    val two = slots.assign(listOf("a", "b"))
    check(two.map { it.record } == listOf("a", "b", null, null) && two[1].key == "b")
    check(two[0].sheet.popupKey(1, 2) == PaneKeys.menu(2, "a"))
    // Nobody changes places when another one is removed, and the next one takes over its surfaces.
    val first = two[0]; val second = two[1]
    check(slots.assign(listOf("b")).map { it.record } == listOf(null, "b", null, null))
    check(first.key == PaneKeys.slot(0))
    val next = slots.assign(listOf("b", "c"))
    check(next[0] === first && next[0].record == "c" && next[1] === second)
    check(next[0].sheet.popupKey(1, 2) == PaneKeys.menu(2, "c"))
    // A saved layout may have more magnifiers than can be added.
    val many = slots.assign(listOf("b", "c", "d", "e", "f", "g"))
    check(many.mapNotNull { it.record }.toSet() == setOf("b", "c", "d", "e", "f", "g") && many[0] === first)
    check(slots.assign(listOf("g")).single { it.record != null }.key == "g")
    first.prepare = true; first.prepared = true; first.sheet.prepare = true; first.release()
    check(!first.prepare && !first.prepared && !first.sheet.prepare)
}

private fun checkCap() {
    check(MaxMagnifiers == 4)
    for (count in 0..6) check(WorkspaceFile(List(count) { "$it" }).canAddMagnifier() == (count < 4))
}

/** A magnifier at [range] that covers [angle] radians, in front of [viewer]. */
private fun magnifier(viewer: Pose, angle: Float, range: Float): MagnifiedWindow {
    val ray = normalize3(floatArrayOf(.5f, -.3f, -1f))
    val position = transformPoint(viewer, FloatArray(3) { ray[it] * range })
    val rotation = multiplyQuaternion(
        quaternionBetween(rotateVector(viewer.rotation, 0f, 0f, 1f), subtract(viewer.position, position)), viewer.rotation)
    return MagnifiedWindow(7, Pose(position, rotation), angle * range, angle * range * .625f, 1280, 800, true, units = Units, fixed = true)
}

private fun canvas(extent: Float, radius: Float) = MagnifiedWindow(0, Pose(), extent, extent, 1, 1, true,
    MonitorMesh(extent, extent, floatArrayOf(0f, 0f, radius), columns = 32, rows = 20), units = Units)

private fun checkCanvas() {
    val viewers = listOf(Pose(), Pose(floatArrayOf(1f, -2f, .5f),
        quaternionBetween(floatArrayOf(0f, 0f, 1f), normalize3(floatArrayOf(.4f, -.7f, .3f)))))
    for (viewer in viewers) for (made in listOf(1.9f, 2.78f, 4f)) {
        val extent = canvasPlaceholder(viewer, 1f, made).width / StandardCanvasShare
        val prepared = canvas(extent, made)
        // One canvas serves every usual size at every distance, and the magnifier keeps its own.
        for (range in listOf(1.5f, 2.78f, 5f)) for (angle in listOf(.1f, .35f, .62f, .82f, 1.15f)) {
            val pane = magnifier(viewer, angle, range)
            val scale = magnifierCanvasScale(prepared, pane.pose, viewer)
            check(magnifierCanvasFits(prepared, scale, pane.width, pane.height, Units)) { "$angle at $range" }
            val frame = retainedPaneFrame(pane, prepared, scale)
            check(frame.sizeScale == 1f && abs(frame.pane.width - pane.width) < 1e-3f && abs(frame.pane.height - pane.height) < 1e-3f)
            check(abs(frame.presentedSphere.geometryRadius - range) < 2e-3f) { "${frame.presentedSphere.geometryRadius} $range" }
            // The picture is where a canvas of its own would show it.
            val own = retainedPaneFrame(pane, canvas(magnifierCanvasExtent(pane.width, pane.height, Units, range), range), 1f)
            for (x in listOf(-.5f, 0f, .5f)) for (y in listOf(-.5f, .5f)) {
                val at = floatArrayOf(x * pane.width, y * pane.height, 0f)
                check(distance(frame.pane.mesh!!.project(at), own.pane.mesh!!.project(at)) < .006f * range) { "$angle at $range" }
            }
        }
    }
    // A canvas made for the place is not scaled at all.
    val pane = magnifier(Pose(), .8f, 2.78f)
    check(magnifierCanvasScale(canvas(3.3f, 2.7801f), pane.pose, Pose()) == 1f)
}

/** A pane that stays as it is keeps its meshes, however it is moved. Any other change makes new ones. */
private fun checkReuse() {
    val made = canvas(2.4f, 2f)
    val pane = magnifier(Pose(), .6f, 2.78f)
    val first = retainedPaneFrame(pane, made, 1.4f)
    val moved = retainedPaneFrame(pane.copy(pose = Pose(floatArrayOf(1f, 2f, 3f))), made, 1.4f, first)
    check(moved.pane.mesh === first.pane.mesh && moved.canvasAperture.mesh === first.canvasAperture.mesh)
    check(moved.presentedSphere === first.presentedSphere && moved.pane.pose.position[1] == 2f)
    check(retainedPaneFrame(pane, canvas(2.4f, 2f), 1.4f, first).pane.mesh !== first.pane.mesh)
    for ((next, scale) in listOf(pane to 1.5f, pane.copy(width = pane.width * .9f) to 1.4f, pane.copy(height = pane.height * 1.1f) to 1.4f)) {
        val reused = retainedPaneFrame(next, made, scale, first)
        val fresh = retainedPaneFrame(next, made, scale)
        check(reused.pane.mesh!!.positions.contentEquals(fresh.pane.mesh!!.positions) && reused.pane.width == fresh.pane.width)
        check(reused.presentedSphere.width == fresh.presentedSphere.width && reused.presentationScale == fresh.presentationScale)
    }
}

/** Only a magnifier that outgrows the canvas needs another, and that one holds every size. */
private fun checkGrowth() {
    val standard = canvas(StandardCanvasSpan * 2f, 2f)
    check(!magnifierCanvasFits(standard, 1f, 2.6f, 1.6f, Units))
    val wide = canvas(magnifierCanvasExtent(2.6f, 1.6f, Units, 2f), 2f)
    check(wide.width > 2.6f && magnifierCanvasFits(wide, 1f, 2.6f, 1.6f, Units) && magnifierCanvasFits(wide, 1f, .5f, .3f, Units))
    val widest = canvas(magnifierCanvasExtent(9f, 5f, Units, 2f), 2f)
    check(widest.width < 3.2f && magnifierCanvasFits(widest, 1f, 9f, 5f, Units) && magnifierCanvasFits(widest, 1.4f, 20f, 9f, Units))
    check(!magnifierCanvasFits(widest.copy(mesh = null), 1f, 1f, 1f, Units))
}

/** The pixels of a magnifier do not depend on who made its canvas. They were 1280 for any size. */
private fun checkPixels() {
    fun pixels(angle: Float): Float {
        val extent = magnifierCanvasExtent(angle, angle * .625f, Units / 2.78f, 1f)
        return retainedCanvasPixels(angle, extent, StandardCanvasPixels) * angle / extent
    }
    check(retainedCanvasPixels(.1f, 1.2f, StandardCanvasPixels) == StandardCanvasPixels)
    check(pixels(.62f) > 1280f && pixels(.82f) > 1700f && pixels(1.15f) > 2400f) { "${pixels(.62f)} ${pixels(.82f)}" }
    // A smaller one has as many for each degree.
    check(abs(pixels(.3f) / .3f - pixels(.82f) / .82f) < 2f)
}

fun main() {
    checkPlaces(); checkCap(); checkCanvas(); checkReuse(); checkGrowth(); checkPixels()
    println("PASS magnifier places: cap, stable surfaces, prepared canvas, growth, pixels")
}
"""
run_check("MagnifierSlotsCheck", sources + checks)
