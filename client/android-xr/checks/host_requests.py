#!/usr/bin/env python3
"""Check requests to the host, its replies, the cursor map and the native submission gate.

Both threads share a clock that the check moves by hand, so no test waits for a timeout.
"""

from pathlib import Path
import tempfile

from kotlin_harness import android_json, production, run_check

packages = {
    "Compose.kt": """
package androidx.compose.runtime
interface MutableState<T> { var value: T }
fun <T> mutableStateOf(value: T): MutableState<T> = object : MutableState<T> { override var value = value }
""",
    "Log.kt": """
package android.util
object Log {
    fun i(tag: String, message: String) = 0
    fun w(tag: String, message: String, error: Throwable? = null) = 0
}
""",
}

platform = """
import android.util.Log
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject

private val nowMs = java.util.concurrent.atomic.AtomicLong(100_000)
internal object SystemClock { fun uptimeMillis() = nowMs.get(); fun elapsedRealtime() = nowMs.get() }
internal class Pose(val position: FloatArray, val rotation: FloatArray)
internal class FocusHover(val screen: FocusTarget, val window: FocusTarget? = null)
internal class FocusTarget(
    val rect: FocusRect, val screen: String, val windowId: Long? = null,
    val contactU: Float = rect.centerU, val contactV: Float = rect.centerV,
)
internal data class FocusResult(val requestId: Int, val ok: Boolean, val rect: FocusRect?, val message: String = "")
internal class WindowMove(val id: Long, val x: Int, val y: Int, val width: Int? = null, val height: Int? = null)
private class Task(val at: Long, val owner: Handler, val key: Any, val run: () -> Unit)
private val tasks = mutableListOf<Task>()
/** Move the clock and run what is due, in order of time and then of posting. */
private fun advance(ms: Long) {
    val end = nowMs.get() + ms
    while (true) {
        val next = tasks.filter { it.at <= end }.minByOrNull { it.at } ?: break
        tasks.remove(next)
        nowMs.set(maxOf(nowMs.get(), next.at))
        next.run()
    }
    nowMs.set(end)
}
internal class Handler {
    fun post(run: () -> Unit) = postDelayed(run, 0)
    fun postDelayed(run: () -> Unit, ms: Long) { tasks += Task(nowMs.get() + ms, this, run, run) }
    fun post(run: Runnable) = postDelayed(run, 0)
    fun postDelayed(run: Runnable, ms: Long) { tasks += Task(nowMs.get() + ms, this, run) { run.run() } }
    fun hasCallbacks(run: Runnable) = tasks.any { it.owner === this && it.key === run }
}
"""

checks = """
private val main = Handler()
private val outgoing = Handler()
private val sent = mutableListOf<JSONObject>()
private fun send(packet: ByteArray) {
    check(packet.size <= 65507) { "a packet of ${packet.size} bytes does not fit in a datagram" }
    sent += JSONObject(String(packet, Protocol.HEADER, packet.size - Protocol.HEADER))
}
private fun json(text: String) = JSONObject(text)
private fun ids() = sent.map { it.getInt("requestId") }

private fun checkFocus() {
    sent.clear(); tasks.clear()
    var id = 0; var handler: Handler? = null
    val focus = FocusRequests(main, { handler }, ::send) { ++id }
    val target = FocusTarget(FocusRect(0f, 0f, 1f, .5f), "DP-1", 42)
    check(!focus.request(target) && !focus.busy.value) { "a request without a connection stayed open" }
    handler = outgoing
    check(focus.request(target) && focus.busy.value && !focus.request(target)) { "two requests were open" }
    advance(1000)
    check(ids() == listOf(1, 1, 1) && sent[0].getLong("windowId") == 42L && !sent[0].has("screen"))
    check(sent[0].getDouble("contactV") == .25)
    focus.onResult(json("{requestId:7,ok:true,rect:[0,0,1,1]}")); advance(0)
    check(focus.busy.value) { "the answer to another request was accepted" }
    focus.onResult(json("{requestId:1,ok:true,rect:[0,0,0.5,1],message:'x'}")); advance(5000)
    check(ids().size == 3) { "a request was repeated after its answer" }
    check(focus.result.value == FocusResult(1, true, FocusRect(0f, 0f, .5f, 1f), "x") && !focus.busy.value)
    for (rect in listOf("[0,0,2,1]", "[0.5,0,0.5,1]", "[0,0,1]", "null")) {
        focus.request(target); focus.onResult(json("{requestId:$id,ok:true,rect:$rect}")); advance(0)
        check(!focus.result.value!!.ok && focus.result.value!!.rect == null) { "accepted $rect" }
    }
    focus.request(FocusTarget(target.rect, "DP-1")); advance(3500)
    check(!focus.busy.value && focus.result.value!!.message == "Focus request timed out")
    check(sent.last().getString("screen") == "DP-1" && ids().count { it == id } == 4)
    focus.request(target); focus.clear(); sent.clear(); advance(5000)
    check(sent.isEmpty()) { "a request survived the loss of the connection" }

    focus.requestGaze(5, 750); focus.requestGaze(6, 750); advance(300)
    check(sent.map { it.getLong("windowId") } == listOf(6L, 6L) && sent[0].getLong("quietMs") == 750L) { "$sent" }
    focus.onGazeResult(json("{requestId:${id - 1},ok:false}")); advance(0)
    check(focus.gazeError.value == "")
    focus.onGazeResult(json("{requestId:$id,ok:false,message:'typing'}")); advance(5000)
    check(focus.gazeError.value == "typing" && sent.size == 2)
    focus.requestGaze(7, 0); advance(2000)
    check(focus.gazeError.value == "Gaze focus request timed out")
    focus.requestGaze(8, 0); focus.cancelGaze(); advance(5000)
    check(focus.gazeError.value == "") { "a cancelled request reported an error" }
}

private fun checkWindowActions() {
    sent.clear(); tasks.clear()
    val actions = WindowActionRequests(main, { outgoing }, ::send)
    actions.submit(1, 42, "move", WindowMove(42, -5, 6, width = 700))
    check(sent.single().toString() == json("{type:windowAction,requestId:1,windowId:42,action:move,x:-5,y:6,width:700}").toString()) { "$sent" }
    actions.submit(2, 42, "close", null)
    advance(300); actions.onResult(json("{requestId:1}")); advance(5000)
    check(ids().count { it == 1 } == 2 && ids().count { it == 2 } == 3) { "${ids()}" }
    actions.submit(3, 42, "close", null); actions.clear(); advance(5000)
    check(ids().count { it == 3 } == 1)
}

private fun checkTyping() {
    sent.clear()
    val typing = TypingActivity(::send)
    repeat(4) { typing.poll(nowMs.get()); advance(50) }
    check(sent.size == 2) { "polled ${sent.size} times in 200 ms" }
    val now = nowMs.get()
    check(!typing.locked(now) && typing.label(now) == null && typing.window == null)
    typing.onReply(json("{available:true,ageMs:200,windowId:9,keyLabel:'Ctrl+C'}"))
    check(typing.locked(now + 799) && !typing.locked(now + 800) && typing.window == 9L)
    check(typing.label(now + 999) == "Ctrl+C" && typing.label(now + 1000) == null)
    typing.onReply(json("{available:false,windowId:0,shortcut:'null'}"))
    check(typing.locked(now) && typing.window == null && typing.label(now) == null)
    typing.clear(); check(!typing.locked(now))
}

private fun checkTelemetry() {
    val full = HostResourceStats(json("{cpuPct:12.6,rssMiB:300,availableMiB:4000,gpuPct:7,fps:29.9,mbps:11.25,captureMs:1,encodeMs:2.5}"))
    check(full.text() == "Host CPU(core) 13% RSS 300MiB free 4000MiB GPU(proc) 7%\\nHost video 29.9fps 11.3Mbps · cap 1.0ms enc 2.5ms") { full.text() }
    val none = HostResourceStats(json("{cpuPct:null,captureMs:1}"))
    check(none.text() == "Host CPU(core) 0% RSS 0MiB free 0MiB GPU(proc) n/a\\nHost video 0.0fps 0.0Mbps · view timing n/a") { none.text() }
    check(none.soakSample(5) == HostSoakSample(5, null, null, null))
    val row = soakSampleJson(3, LocalSoakSample(10, 1.5, null, 2, null), NativeVideoCounts(1, 2, 3), true, HeatStep.Eased, null, full.soakSample(9))
    check(row.keys().asSequence().toList() == listOf("pid", "elapsedMs", "live", "retired", "released", "xrCpuPct", "xrPssMiB",
        "thermal", "rendering", "thermalPaused", "sensorC", "heat", "imageFps", "redrawFps", "hostCpuPct", "hostRssMiB", "hostFps"))
    check(!row.getBoolean("thermalPaused") && row.isNull("sensorC") && row.getString("heat") == "Eased")
    check(row.isNull("xrPssMiB") && row.isNull("imageFps") && row.getDouble("hostFps") == 29.9)
    val location = HostCommands.cursorLocation(json("{key:magnifier,u:0.5,v:0.25,x:500,y:1500,sourceY:250}"))!!
    check(location == CursorLocation("magnifier", .5f, .25f, 500f, 1500f, 500f, 250f)) { "$location" }
    check(HostCommands.cursorLocation(json("{key:''}")) == null)
}

private fun checkCursorImages() {
    tasks.clear()
    val shown = mutableStateOf<Map<Int, CursorView>>(emptyMap())
    val images = HostCursorImages(main, shown)
    fun fragment(x: Float, index: Int, count: Int, monitor: Int = 0) =
        CursorFragment(monitor, true, 0, 0, x, 0f, 1, 0, 1, 1, index, count, ByteArray(4))
    images.push(fragment(0f, 0, 1)); images.push(fragment(.1f, 0, 0)); images.push(fragment(.2f, 0, 0))
    check(tasks.size == 1) { "every fragment woke main" }
    advance(0)
    check(shown.value[0]!!.fragment.normX == .2f && shown.value[0]!!.pixels != null) { "a move lost the shape" }
    images.push(fragment(.3f, 0, 0)); advance(0)
    check(shown.value[0]!!.fragment.normX == .3f && shown.value[0]!!.pixels != null)
    images.clear(); shown.value = emptyMap()
    images.push(fragment(.4f, 0, 0)); advance(0)
    check(shown.value[0]!!.pixels == null) { "the shape of an earlier host was kept" }
}

private fun patch(key: String, left: Float, depth: Float) = CursorPatch(
    key, listOf(left to 0f, left + .8f to 0f, left + .8f to 1f, left to 1f),
    FocusRect(left * 1000, 0f, left * 1000 + 800, 1000f), depth, key != "desktop",
)
private fun checkCursorMap() {
    sent.clear()
    val epoch = java.util.concurrent.atomic.AtomicInteger(); var emptied = 0
    val publisher = CursorMapPublisher(epoch, ::send, { null }, { ScreenPresentation() }, { "" }, { emptied++ })
    val map = CursorTopology(listOf(patch("desktop", 0f, 2f), patch("pane", .5f, 1f)), 1f to 1f)
    publisher.publish(map); publisher.publish(map.copy()); advance(399); publisher.publish(map)
    check(sent.size == 1) { "an unchanged map was sent ${sent.size} times" }
    advance(1); publisher.publish(map); check(sent.size == 2)
    epoch.incrementAndGet(); publisher.publish(map); check(sent.size == 3) { "a new host did not get the map" }
    check(sent.map { it.getInt("sequence") } == listOf(1, 2, 3) && emptied == 0)
    check(publisher.debugSegments.isNotEmpty())
    check(publisher.wires.values.all { line -> line.size % 4 == 0 && line.all { it in -.001f..1.001f } }) { "wires are not normalized" }
    // A map that is too large for one packet is sent with less detail, here as an empty one at worst.
    publisher.publish(CursorTopology(List(3000) { patch("pane-$it", it.toFloat(), 1f) }, 1f to 1f))
    check(sent.size == 4)
    publisher.publish(CursorTopology())
    check(sent.last().getJSONArray("surfaces").length() == 0 && emptied >= 1)
}

private fun checkNativeGate() {
    tasks.clear(); advance(10_000)
    var paused = false; var limited = false; var stopped = false; var asked = 0; var submitted = 0
    val gate = NativeSubmissionGate(main, { paused }, { limited }, { asked++; stopped })
    fun mesh() = gate.tryMeshUpdate(0) { submitted++; true }
    check(mesh() && !mesh()) { "two meshes in one frame" }
    advance(31); check(!mesh()); advance(1); check(mesh())
    limited = true; advance(32); check(mesh())
    advance(32); check(!mesh()) { "the longer pause was ignored" }; advance(32); check(mesh())
    limited = false; advance(1000)
    check(!gate.tryMeshUpdate(NativeMeshBudget.MaxUploadBytes + 1) { true })
    paused = true
    check(!mesh() && !gate.tryAuxiliarySurface(NativeTag("a"), "x") { submitted++ } && !gate.tryAuxiliaryModel(NativeTag("a"), "x") { submitted++ })
    check(submitted == 4) { "submitted while paused" }
    var retired = 0
    gate.queueRetirement(NativeTag("a")) { retired++; error("fails") }
    gate.queueRetirement(NativeTag("b")) { retired++ }
    advance(0); check(retired == 1) { "two surfaces retired in one frame" }
    advance(1000); check(retired == 2) { "a failed retirement held up the next one" }
    check(tasks.isEmpty()) { "polling went on with nothing to retire" }
    paused = false
    check(gate.tryAuxiliarySurface(NativeTag("a"), "x") { submitted++ })
    check(!gate.tryAuxiliarySurface(NativeTag("b"), "x") { submitted++ } && !gate.tryIdleMeshUpdate { true }) { "a second surface did not wait" }
    advance(VideoSurfaceTransactions.SettleMs + 1); check(gate.tryIdleMeshUpdate { true })
    gate.deferMeshUpdates(); advance(VideoSurfaceTransactions.SettleMs - 1); check(!mesh()); advance(1); check(mesh())
    // Once the renderer has stopped, a new shape would abort the process. Retirements go on.
    val before = submitted; val questions = asked
    check(!mesh() && asked == questions) { "asked although no shape was due" }
    stopped = true; advance(1000)
    check(!mesh() && !gate.tryIdleMeshUpdate { submitted++; true } && !gate.tryAuxiliarySurface(NativeTag("c"), "x") { submitted++ } && !gate.tryAuxiliaryModel(NativeTag("c"), "x") { submitted++ })
    check(submitted == before && asked == questions + 4) { "submitted to a stopped renderer" }
    gate.queueRetirement(NativeTag("c")) { retired++ }
    advance(0); check(retired == 3) { "a stopped renderer held up a retirement" }
}

private fun checkFocusedWindow() {
    fun status(extra: String) = parseWorkspaceInfo(
        "{type:status,screens:[],available:0,cpuThreads:8,recommendedPixels:1,targetFps:30,estimate:'',setupRequired:false$extra}"
    )!!.activeWindow
    check(status(",activeWindow:42") == 42L)
    check(status(",activeWindow:null") == null && status("") == null) { "no focus, or a host that does not tell" }
}

fun main() {
    checkFocusedWindow(); checkFocus(); checkWindowActions(); checkTyping(); checkTelemetry(); checkCursorImages(); checkCursorMap(); checkNativeGate()
    println("PASS the focused window, focus and window requests, typing, telemetry, cursor images, cursor map and native gate")
}
"""

code = (
    platform
    + production(
        "FocusRequests.kt",
        "WindowActionRequests.kt",
        "TypingActivity.kt",
        "HostTelemetry.kt",
        "ThermalVideoGate.kt",
        "SoakMetrics.kt",
        "HostCommands.kt",
        "HostCursorImages.kt",
        "CursorMapPublisher.kt",
        "CursorTopologyJson.kt",
        "CursorTopology.kt",
        "CursorMarker.kt",
        "ScreenPresentation.kt",
        "NativeSubmissionGate.kt",
        "VideoSurfaceTransactions.kt",
        "NativeMeshBudget.kt",
        "NativeSurfaceSubmission.kt",
        "NativeJournal.kt",
        "Protocol.kt",
        "Packet.kt",
        "MonitorStatusDecoder.kt",
        "CursorAssembler.kt",
        "WorkspaceInfo.kt",
        "WorkspaceInfoJson.kt",
        "FocusRect.kt",
        "PoseMath.kt",
        "VectorMath.kt",
    )
    + checks
)
with tempfile.TemporaryDirectory(prefix="floatdesk-android-json-") as directory:
    run_check(
        "HostRequestsCheck",
        code,
        extra_sources=packages,
        classpath=(str(android_json(Path(directory))),),
    )
