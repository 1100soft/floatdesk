#!/usr/bin/env python3
"""Check which part of a captured window frame each pane shows, and the host's window lists."""

from pathlib import Path
import tempfile

from kotlin_harness import android_json, production, run_check

packages = {
    "Log.kt": """
package android.util
object Log {
    val lines = mutableListOf<String>()
    fun i(tag: String, message: String) = 0.also { lines += message }
    fun w(tag: String, message: String) = 0.also { lines += message }
}
""",
}

platform = """
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

internal class FocusHover(val display: FocusTarget, val window: FocusTarget?)
internal class FocusTarget(val rect: FocusRect, val name: String, val id: Long? = null, val contactU: Float = 0f, val contactV: Float = 0f)
internal class WindowDestination
internal class VideoAim
internal class VideoMirror(val surface: Any = Any())
internal data class VideoTile(val output: FocusRect, val crop: VideoCrop)
internal data class VideoCrop(val left: Float, val top: Float, val right: Float, val bottom: Float, val aspect: Float) {
    val empty get() = right <= left || bottom <= top
}
internal class WindowCapturePool { data class PresentedFrame(val pts: Long, val source: DesktopWindow, val popups: List<DesktopWindow> = emptyList(), val sheet: PopupSheetArea? = null) }
"""

checks = """
private val popup = "{\\"id\\":8,\\"x\\":150,\\"y\\":250,\\"width\\":100,\\"height\\":50,\\"transient_for\\":7,\\"detached\\":true}"
private val full = JSONObject(
    "{\\"sourceX\\":100,\\"sourceY\\":200,\\"sourceWidth\\":400,\\"sourceHeight\\":200," +
        "\\"ownerX\\":100,\\"ownerY\\":200,\\"ownerWidth\\":200,\\"ownerHeight\\":100,\\"popups\\":[" + popup + "]," +
        "\\"occluders\\":[[100,200,40,20]]}"
)
private val reported = DesktopWindow(7, 10, 20, 640, 480)
private val desktop = intArrayOf(-100, 0, 1000, 500)
/** The fields that every status of a host has. */
private val screen = "{\\"name\\":\\"A\\",\\"width\\":100,\\"height\\":50,\\"x\\":0,\\"y\\":-5,\\"managed\\":true,\\"primary\\":false,\\"role\\":2,\\"modes\\":[[200,100],[100,50],[0,9],[100,50]]}"
private val required = "\\"type\\":\\"status\\",\\"screens\\":[" + screen + "],\\"available\\":2,\\"cpuThreads\\":8,\\"recommendedPixels\\":99,\\"targetFps\\":60,\\"estimate\\":\\"e\\",\\"setupRequired\\":false"
private fun member(output: WindowDestination? = null, region: Long? = null, preview: DesktopWindow? = null, size: Pair<Int, Int>? = null) =
    WindowCaptureMember(VideoMirror(), {}, {}, output, region, preview, size)

private fun checkLayout() {
    val layout = WindowCaptureLayout.parse(7, reported, full)
    check(layout.owner == DesktopWindow(7, 100, 200, 200, 100))
    check(layout.regions == listOf(DesktopWindow(8, 150, 250, 100, 50, transientFor = 7, detached = true)))
    check(layout.aspect == 2f)
    check(layout.crop(layout.owner) == VideoCrop(0f, 0f, .5f, .5f, 2f))
    check(layout.crop(layout.regions[0]) == VideoCrop(.125f, .25f, .375f, .5f, 2f))
    // The desktop starts at -100, so host x 100 is a fifth of the way across.
    check(layout.onDesktop(desktop) == WindowPatch(FocusRect(.2f, .4f, .6f, .8f), 1f, 1f))
    // A frame with padding: the area is as large on the desktop, but fills only part of the frame.
    val padded = JSONObject(full.toString()).put("width", 800).put("height", 250).put("contentWidth", 400).put("contentHeight", 200)
    val part = WindowCaptureLayout.parse(7, reported, padded)
    check(part.onDesktop(desktop) == WindowPatch(FocusRect(.2f, .4f, .6f, .8f), .5f, .8f))
    check(part.crop(part.owner) == VideoCrop(0f, 0f, .25f, .4f, 2f) && part.aspect == 2f)
    check(layout.masks(desktop).toList() == listOf(.2f, .4f, .24f, .44f)) { layout.masks(desktop).toList() }
    // An older host sends only the size of the frame, or an area without an owner.
    val bare = WindowCaptureLayout.parse(7, reported, JSONObject("{\\"width\\":320,\\"height\\":240}"))
    check(bare.owner == reported && bare.regions.isEmpty() && bare.masks(desktop).isEmpty())
    check(bare.crop(bare.owner) == VideoCrop(0f, 0f, 1f, 1f, 640f / 480))
    val area = WindowCaptureLayout.parse(7, reported, JSONObject("{\\"sourceX\\":1,\\"sourceY\\":2,\\"sourceWidth\\":3,\\"sourceHeight\\":4}"))
    check(area.owner == DesktopWindow(7, 1, 2, 3, 4))
    val many = JSONArray(List(20) { JSONArray(listOf(it, 0, 1, 1)) })
    check(WindowCaptureLayout.parse(7, reported, JSONObject().put("occluders", many)).masks(desktop).size == 64)
}

private fun checkMembers() {
    val layout = WindowCaptureLayout.parse(7, reported, full)
    val owner = member()
    check(owner.crop == null && owner.presentedFrame == null)
    owner.prepare(7, 1, layout) { "" }
    check(owner.crop == layout.crop(layout.owner) && owner.presentedFrame == null)
    check(owner.presented() && owner.presentedFrame == WindowCapturePool.PresentedFrame(1, layout.owner))
    owner.prepare(7, 2, layout) { "" }
    check(!owner.presented() && owner.presentedFrame?.pts == 2L) { "ready is reported once" }
    // Without a header nothing is shown, and the frame before it is no longer the presented one.
    owner.prepare(7, 3, null) { "" }
    check(owner.crop!!.empty && !owner.presented() && owner.presentedFrame == null)

    // A popup pane waits for a frame that contains its popup in the size of the pane.
    val child = member(region = 8, size = 100 to 60)
    child.prepare(7, 1, layout) { "" }
    check(child.crop!!.empty && !child.presented() && child.presentedFrame == null)
    val fitting = member(region = 8, size = 100 to 50)
    fitting.prepare(7, 1, null) { "5..6" }
    check(!fitting.presented())
    fitting.prepare(7, 1, layout) { "" }
    check(fitting.crop == layout.crop(layout.regions[0]) && fitting.presented())
    check(fitting.presentedFrame!!.source.id == 8L)

    // During a resize only the frame with the final bounds counts.
    val preview = member(preview = DesktopWindow(7, 100, 200, 201, 100))
    preview.prepare(7, 1, layout) { "" }
    check(preview.crop!!.empty)
    val match = member(preview = layout.owner)
    match.prepare(7, 1, layout) { "" }
    check(!match.crop!!.empty)
    // A shell popup as the host lists it, with its parent. The frame of its capture has no parent.
    val status = "{\\"type\\":\\"status\\"," + required + ",\\"systemWindows\\":[{\\"id\\":7,\\"x\\":100,\\"y\\":200,\\"width\\":200,\\"height\\":100,\\"transient_for\\":5}]}"
    val popup = parseWorkspaceInfo(status)!!.systemWindows.single()
    check(popup.transientFor == 5L && popup != layout.owner)
    val listed = member(preview = popup)
    listed.prepare(7, 1, layout) { "" }
    check(!listed.crop!!.empty && listed.presented() && listed.presentedFrame != null)

    // The desktop patch takes the whole frame.
    val patch = member(output = WindowDestination())
    patch.prepare(7, 1, layout) { "" }
    check(patch.crop == null && patch.presented())

    // A popup sheet shows every attached window of the frame, and is transparent without one.
    val area = PopupSheetArea(100, 200, 400, 200, withOwner = true)
    val attached = WindowCaptureLayout(100, 200, 400, 200, layout.owner, layout.regions.map { it.copy(detached = false) }, null)
    val sheet = member().apply { sheet = area }
    sheet.prepare(7, 1, attached) { "" }
    check(sheet.crop == null && sheet.presented() && sheet.tiles.map { it.crop } == listOf(layout.crop(layout.owner), layout.crop(layout.regions[0])))
    check(sheet.tiles[1].output == FocusRect(.125f, .25f, .375f, .5f)) { sheet.tiles }
    check(sheet.presentedFrame!!.popups.map { it.id } == listOf(7L, 8L) && sheet.presentedFrame!!.sheet == area)
    sheet.sheet = area.copy(withOwner = false)
    sheet.prepare(7, 2, layout) { "" }; sheet.presented()
    check(sheet.crop!!.empty && sheet.tiles.isEmpty() && sheet.presentedFrame!!.popups.isEmpty())

    // Each problem is logged once per pane, not per frame.
    Log.lines.clear()
    val quiet = member(region = 9)
    repeat(3) { quiet.prepare(7, 1, null) { "5..6" }; quiet.prepare(7, 1, layout) { "" } }
    check(Log.lines.size == 2 && Log.lines[0].endsWith("known=5..6") && "available=[8:100x50]" in Log.lines[1]) { Log.lines }
}

private fun checkStatus() {
    val old = parseWorkspaceInfo("{" + required + "}")!!
    check(old.screens.single().let { it.modes == listOf(100 to 50, 200 to 100) && it.refreshHz == 0.0 && it.y == -5 })
    check(old.windows.isEmpty() && old.systemWindows.isEmpty() && !old.windowFocus && !old.windowMagnify)
    // Both lists name a parent. Only one has modal windows, and only the other has panels.
    val row = "{\\"id\\":3,\\"x\\":1,\\"y\\":2,\\"width\\":3,\\"height\\":4,\\"transient_for\\":5,\\"modal\\":true,\\"panel\\":true}"
    val empty = "{\\"id\\":4,\\"x\\":1,\\"y\\":2,\\"width\\":0,\\"height\\":4}"
    val new = parseWorkspaceInfo("{" + required + ",\\"windows\\":[" + row + "," + empty + "],\\"systemWindows\\":[" + empty + "," + row + "]}")!!
    check(new.windows == listOf(DesktopWindow(3, 1, 2, 3, 4, transientFor = 5, modal = true)))
    check(new.systemWindows == listOf(DesktopWindow(3, 1, 2, 3, 4, panel = true, transientFor = 5)))
    check(parseWorkspaceInfo("{\\"type\\":\\"other\\"}") == null && parseWorkspaceInfo("nonsense") == null)
    check(parseWorkspaceInfo("{" + required.replace("\\"width\\":100", "\\"width\\":0") + "}") == null)
}

fun main() {
    checkLayout(); checkMembers(); checkStatus()
    println("PASS window frames: layout, older hosts, panes, popups, desktop patch, status message")
}
"""

code = (
    platform
    + production(
        "WindowCaptureLayout.kt",
        "WindowCaptureMember.kt",
        "PopupSheetArea.kt",
        "WorkspaceInfoJson.kt",
        "WorkspaceInfo.kt",
        "FocusRect.kt",
    )
    + checks
)
with tempfile.TemporaryDirectory(prefix="floatdesk-android-json-") as directory:
    run_check(
        "WindowFramesCheck",
        code,
        extra_sources=packages,
        classpath=(str(android_json(Path(directory))),),
    )
