#!/usr/bin/env python3
"""One surface shows a chain of menus: where it lies, what each menu gets, and what can be aimed at."""

from kotlin_harness import production, run_check

sources = production(
    "MonitorMesh.kt",
    "MeshBlocks.kt",
    "SphericalCrop.kt",
    "InteractionPatches.kt",
    "VectorMath.kt",
    "PoseMath.kt",
    "ViewProjection.kt",
    "ViewerGeometry.kt",
    "FocusRect.kt",
    "PaneKeys.kt",
    "PopupSheet.kt",
    "PopupSheetArea.kt",
    "PopupSheetState.kt",
    "StandardCanvas.kt",
    "PaneClearance.kt",
    "RetainedPaneAperture.kt",
    "NativePaneReuse.kt",
    "MonitorRayHit.kt",
    "VideoGeometry.kt",
    "VideoTile.kt",
)
checks = """
import kotlin.reflect.KProperty
internal class Pose(val position: FloatArray = floatArrayOf(0f, 0f, 0f), val rotation: FloatArray = floatArrayOf(0f, 0f, 0f, 1f)) {
    fun copy(position: FloatArray = this.position, rotation: FloatArray = this.rotation) = Pose(position, rotation)
}
internal data class DesktopWindow(val id: Long, val x: Int, val y: Int, val width: Int, val height: Int,
    val transientFor: Long? = null, val detached: Boolean = false, val drawable: Boolean = true)
internal data class VideoCrop(val left: Float, val top: Float, val right: Float, val bottom: Float, val aspect: Float) {
    val empty get() = right <= left || bottom <= top
}
internal class WindowCaptureLayout(val owner: DesktopWindow, val regions: List<DesktopWindow>) {
    fun crop(window: DesktopWindow) = VideoCrop(0f, 0f, 1f, 1f, window.id.toFloat())
}
internal data class MagnifiedWindow(val id: Long, val pose: Pose, val width: Float, val height: Float,
    val sourceWidth: Int, val sourceHeight: Int, val spherical: Boolean = false, val mesh: MonitorMesh? = null,
    val units: Float = 1f, val fixed: Boolean = false, val desktopRotation: FloatArray? = null,
    val requestedPosition: FloatArray? = null, val layerDistanceM: Float = 1f,
    val nominalLayerDistanceM: Float? = null, val anchoredPlacement: Boolean = false)
internal object ViewLayers { const val DesktopDistanceM = 5f }
internal class SubmittedPane(val key: String, val ownerId: Long, val geometry: MagnifiedWindow, val source: FocusRect?)
internal class MagnifierContacts {
    val calls = mutableListOf<String>()
    fun update(owner: String, side: String, point: Pair<Float, Float>?, window: Long?, now: Long = 0, beam: FloatArray? = null) {
        calls += if (point == null) "$side leaves $owner" else "$side on $owner window=$window"
    }
}
internal class State<T>(var value: T) {
    operator fun getValue(owner: Any?, property: KProperty<*>) = value
    operator fun setValue(owner: Any?, property: KProperty<*>, next: T) { value = next }
}
internal fun <T> mutableStateOf(value: T) = State(value)

private const val Range = 2.6f
private fun near(a: FloatArray, b: FloatArray, by: Float, what: () -> String) =
    check(a.indices.all { abs(a[it] - b[it]) <= by }) { "${what()}: ${a.toList()} ${b.toList()}" }

/** Viewers that are not upright, because nothing here may use a world axis. */
private val viewers = listOf(
    Pose(),
    Pose(floatArrayOf(1f, -2f, .5f), quaternionBetween(floatArrayOf(0f, 0f, 1f), normalize3(floatArrayOf(.4f, -.7f, .3f)))),
)
private val first = DesktopWindow(10, 2000, 700, 300, 400)
private val second = DesktopWindow(11, 2298, 860, 290, 240, transientFor = 10)
private val third = DesktopWindow(12, 2586, 1010, 220, 158, transientFor = 11)

private fun anchor(viewer: Pose, x: Float = .4f, y: Float = .2f, scale: Float = .0016f): MagnifiedWindow {
    val local = normalize3(floatArrayOf(x, y, -1f)).let { ray -> FloatArray(3) { ray[it] * Range } }
    val position = transformPoint(viewer, local)
    val rotation = multiplyQuaternion(
        quaternionBetween(rotateVector(viewer.rotation, 0f, 0f, 1f), subtract(viewer.position, position)), viewer.rotation)
    return MagnifiedWindow(10, Pose(position, rotation), first.width * scale, first.height * scale, 300, 400, true)
}

/** The sheet as it is presented: with its mesh on the sphere around the viewer. */
private fun presented(sheet: PopupSheet, viewer: Pose) = sheet.pane.copy(
    mesh = MonitorMesh(sheet.pane.width, sheet.pane.height, screenLocal(sheet.pane.pose, viewer.position), 32, 20))

private fun checkPlacement() {
    for (viewer in viewers) {
        val seed = anchor(viewer)
        val one = popupSheet(10, seed, first, listOf(first), true, viewer)
        // The first menu is where its own pane would be, and has the same scale.
        val own = popupOnSheet(presented(one, viewer), one.area, first)!!
        near(own.pose.position, seed.pose.position, .004f) { "first menu" }
        check(abs(own.width - seed.width) < .003f * seed.width) { "${own.width} ${seed.width}" }
        // A deeper level changes neither the sheet nor the menus that are open.
        val deep = popupSheet(10, seed, first, listOf(first, second, third), true, viewer, one.area)
        check(deep.area == one.area && deep.pane.pose.position.contentEquals(one.pane.pose.position) &&
            deep.pane.width == one.pane.width) { "a submenu moved the sheet" }
        // All points are as far from the eye as the sheet, and menus that touch on the desktop touch here.
        val shown = presented(deep, viewer)
        val menus = listOf(first, second, third).map { popupOnSheet(shown, deep.area, it)!! }
        for (menu in menus) check(abs(distance(menu.pose.position, viewer.position) - Range) < .01f)
        fun edge(menu: MagnifiedWindow, window: DesktopWindow, x: Int, y: Int) = transformPoint(menu.pose, menu.mesh!!.project(
            floatArrayOf(((x - window.x).toFloat() / window.width - .5f) * menu.width, (.5f - (y - window.y).toFloat() / window.height) * menu.height, 0f)))
        near(edge(menus[0], first, 2299, 900), edge(menus[1], second, 2299, 900), .006f) { "shared edge" }
        near(edge(menus[1], second, 2587, 1050), edge(menus[2], third, 2587, 1050), .006f) { "second shared edge" }
        // Each crop lies on the sheet itself: the same pixel is at the same place in both.
        for ((menu, window) in menus.zip(listOf(first, second, third))) for (at in listOf(0f to 0f, .5f to .5f, 1f to 1f, .2f to .9f)) {
            val x = window.x + at.first * window.width; val y = window.y + at.second * window.height
            val area = deep.area
            val flat = floatArrayOf(((x - area.x) / area.width - .5f) * shown.width, (.5f - (y - area.y) / area.height) * shown.height, 0f)
            val cut = floatArrayOf((at.first - .5f) * menu.width, (.5f - at.second) * menu.height, 0f)
            near(transformPoint(menu.pose, menu.mesh!!.project(cut)), transformPoint(shown.pose, shown.mesh!!.project(flat)), .006f) { "crop of ${window.id} at $at" }
        }
    }
}

/**
 * The surface is made before there is a menu, at a distance of its own. Menus in front of a
 * magnifier are at a third of it. They still get all pixels, and lie where they belong.
 */
private fun checkPreparedCanvas() {
    for (viewer in viewers) for (prepared in listOf(Range, Range * 2.9f, Range * .6f)) {
        val sheet = popupSheet(10, anchor(viewer), first, listOf(first, second), true, viewer)
        val extent = canvasPlaceholder(viewer, prepared, 1f).width / StandardCanvasShare
        val canvas = sheet.pane.copy(width = extent, height = extent,
            mesh = MonitorMesh(extent, extent, floatArrayOf(0f, 0f, prepared), columns = 32, rows = 20))
        val scale = retainedPaneDepthScale(sheet.pane.pose, viewer, canvas.mesh!!)
        val frame = retainedPaneFrame(sheet.pane, canvas, scale)
        check(abs(frame.canvasAperture.width / extent - StandardCanvasShare) < .002f) { "the sheet has ${frame.canvasAperture.width / extent} of its canvas" }
        val shown = frame.pane.copy(pose = aimRetainedPaneSphere(sheet.pane.pose, frame.presentedSphere, viewer))
        near(shown.pose.position, sheet.pane.pose.position, .004f) { "sheet" }
        near(popupOnSheet(shown, sheet.area, second)!!.pose.position,
            popupOnSheet(presented(sheet, viewer), sheet.area, second)!!.pose.position, .006f) { "menu on a prepared sheet" }
    }
}

private fun checkArea() {
    val viewer = Pose(); val seed = anchor(viewer)
    val one = popupSheet(10, seed, first, listOf(first), true, viewer)
    // A menu beyond the edge moves the area, just far enough, and the scale stays.
    val far = second.copy(id = 13, x = one.area.x + one.area.width - 100)
    val moved = popupSheet(10, seed, first, listOf(first, far), true, viewer, one.area)
    check(moved.area != one.area && moved.area.width == one.area.width)
    check(moved.area.x + moved.area.width >= far.x + far.width && moved.area.x <= first.x)
    near(popupOnSheet(presented(moved, viewer), moved.area, first)!!.pose.position, seed.pose.position, .004f) { "moved area" }
    // Menus that need more room than there is are all smaller, and none is cut off.
    val wide = first.copy(id = 14, x = 0, width = 6000)
    val shrunk = popupSheet(10, seed, first, listOf(first, wide), true, viewer, one.area)
    check(shrunk.area.width == 6000 && shrunk.pane.width == one.pane.width)
    // A magnifier's sheet never takes over the area of a panel's sheet.
    check(popupSheet(10, seed, first, listOf(first), false, viewer, one.area).area.withOwner.not())
    // The frame decides what is shown: detached windows have panes of their own.
    val frame = WindowCaptureLayout(first, listOf(second, third.copy(detached = true), third.copy(id = 15, drawable = false)))
    check(one.area.shown(frame).map { it.id } == listOf(10L, 11L))
    check(one.area.copy(withOwner = false).shown(frame).map { it.id } == listOf(11L))
    val area = PopupSheetArea(1000, 500, 1000, 500, true)
    val tile = area.tiles(listOf(DesktopWindow(1, 1250, 600, 500, 100)), frame).single()
    check(tile.output == FocusRect(.25f, .2f, .75f, .4f) && tile.crop.aspect == 1f)
    // A prepared sheet has the size of every later one at its distance.
    check(abs(canvasPlaceholder(viewer, Range, 1f).width - one.pane.width) < 1e-4f)
}

private fun checkTiles() {
    check(tileViewport(FocusRect(0f, 0f, 1f, 1f), null, 200, 100).toList() == listOf(0, 0, 200, 100))
    // OpenGL counts from the bottom.
    check(tileViewport(FocusRect(.5f, 0f, 1f, .25f), null, 200, 100).toList() == listOf(100, 75, 100, 25))
    check(tileViewport(FocusRect(0f, 0f, 1f, 1f), .5f to .8f, 200, 100).toList() == listOf(50, 10, 100, 80))
    // Neighbours share their edge, whatever the rounding.
    val a = tileViewport(FocusRect(0f, 0f, .333f, 1f), .98f to .98f, 2048, 2048)
    val b = tileViewport(FocusRect(.333f, 0f, .7f, 1f), .98f to .98f, 2048, 2048)
    check(a[0] + a[2] == b[0])
}

private fun checkSharpening() {
    // A pixel is a pixel, whatever part of the video is shown.
    check(videoTexel(null, 2000, 1000) == 1f / 2000 to 1f / 1000)
    val (x, y) = videoTexel(VideoCrop(.25f, .5f, .5f, 1f, 1f), 2000, 1000)
    check(abs(x * 500 - 1f) < 1e-4f && abs(y * 500 - 1f) < 1e-4f)
    check(videoTexel(VideoCrop(.5f, .5f, .5f, .5f, 1f), 2000, 1000) == 1f / 2000 to 1f / 1000)
}

private fun checkTouchLayer() {
    val viewer = Pose(); val sheet = presented(popupSheet(10, anchor(viewer), first, listOf(first, second), true, viewer), viewer)
    val area = popupSheet(10, anchor(viewer), first, listOf(first, second), true, viewer).area
    val mesh = sheet.mesh!!
    for (menus in listOf(listOf(first), listOf(first, second), listOf(first, second, third))) {
        val areas = menus.map { popupInputArea(sheet, area, it) }
        val patches = interactionAreaPatches(areas, mesh, 192)
        check(patches.size == 192)
        // Every triangle lies over a menu, so what is seen between them can be aimed at.
        for (patch in patches) {
            val flat = mesh.unproject(patch.center)!!
            check(areas.any { flat[0] in it[0] - .01f..it[2] + .01f && flat[1] in it[3] - .01f..it[1] + .01f }) { "${flat.toList()}" }
        }
    }
}

private fun checkState() {
    val area = PopupSheetArea(2000, 700, 1000, 1000, true)
    fun pane(key: String, window: DesktopWindow) = SubmittedPane(key, 10,
        MagnifiedWindow(window.id, Pose(), 1f, 1f, window.width, window.height),
        FocusRect(window.x.toFloat(), window.y.toFloat(), (window.x + window.width).toFloat(), (window.y + window.height).toFloat()))
    val panels = PopupSheetState(null)
    val root = panels.popupKey(10, 10); val child = panels.popupKey(10, 11)
    check(root == PaneKeys.shell(10) && child == PaneKeys.menu(11, PaneKeys.system(10)))
    check(PopupSheetState("m1").popupKey(7, 11) == PaneKeys.menu(11, "m1"))
    // The surface for the menus of one magnifier serves the next one, which starts without an area.
    val moved = PopupSheetState("m1"); moved.layOut(PopupSheet(anchor(Pose()), area), 10); moved.moveTo("m2")
    check(moved.popupKey(7, 11) == PaneKeys.menu(11, "m2") && moved.areaFor(10) == null && !moved.withOwner)
    panels.presentedArea = area
    panels.presented = listOf(pane(root, first), pane(child, second))
    // A menu continues its parent in the mouse map. The first popup of a panel has a place of its own.
    check(PopupSheetState("m1").continuedKey(7, 11) == "m1")
    check(panels.continuedKey(10, 11) == root && panels.continuedKey(10, 10) == null)
    check(panels.holds(child) && !panels.holds(panels.key) && !panels.holds(null))
    // In an overlap the upper menu counts. Between the menus there is nothing.
    fun at(x: Int, y: Int) = (x - area.x) / 1000f to (y - area.y) / 1000f
    check(popupAt(panels.presented, area, at(2299, 900))!!.first.key == child)
    val (hit, uv) = popupAt(panels.presented, area, at(2150, 800))!!
    check(hit.key == root && abs(uv.first - .5f) < 1e-3f && abs(uv.second - .25f) < 1e-3f)
    check(popupAt(panels.presented, area, at(2400, 750)) == null)
    val hands = MagnifierContacts()
    panels.contact(hands, "Right", at(2150, 800), null, 1); panels.contact(hands, "Right", at(2400, 900), null, 2)
    panels.contact(hands, "Right", at(2400, 750), null, 3); panels.contact(hands, "Left", at(2150, 800), null, 4)
    panels.releaseContacts(hands); panels.releaseContacts(hands)
    val system = PaneKeys.system(10)
    check(hands.calls == listOf("Right on $system window=10", "Right leaves $system", "Right on $child window=11",
        "Right leaves $child", "Left on $system window=10", "Left leaves $system")) { "${hands.calls}" }
    // The area is kept only for the menu it was made for.
    panels.layOut(PopupSheet(anchor(Pose()), area), 10)
    check(panels.areaFor(10) == area && panels.areaFor(20) == null)
}

fun main() {
    checkPlacement(); checkPreparedCanvas(); checkArea(); checkTiles(); checkSharpening(); checkTouchLayer(); checkState()
    println("PASS popup sheet: placement, prepared canvas, kept area, tiles, sharpening, touch layer, contacts")
}
"""
run_check("PopupSheetCheck", "import kotlin.math.*\n" + sources + checks)
