#!/usr/bin/env python3
"""Check how a window capture replaces its compositor when the size of its frames changes.

Main is a queue that the check empties by hand, so everything that would block main is found by the
thread it runs on. The compositor and the stream are stand-ins that record who draws on an output.
"""

from pathlib import Path
import tempfile

from kotlin_harness import android_json, production, run_check

packages = {
    "Compose.kt": """
package androidx.compose.runtime
class IntState(var intValue: Int)
fun mutableIntStateOf(value: Int) = IntState(value)
""",
    "Log.kt": """
package android.util
object Log {
    fun i(tag: String, message: String) = 0
    fun w(tag: String, message: String, error: Throwable? = null) = 0
}
""",
    "Graphics.kt": """
package android.graphics
class Paint { var color = 0; var strokeWidth = 0f }
""",
}

platform = """
import android.graphics.Paint
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import org.json.JSONArray
import org.json.JSONObject

internal class FocusHover(val display: FocusTarget, val window: FocusTarget?)
internal class FocusTarget(val rect: FocusRect, val name: String, val id: Long? = null, val contactU: Float = 0f, val contactV: Float = 0f)
internal class VideoCursorGlow
internal class WindowDestination(
    val frame: (Long, WindowPatch) -> Unit,
    val clear: () -> Unit,
    val size: (Int, Int) -> Unit,
    val mask: (Long, FloatArray) -> Unit,
)
internal object Color { fun rgb(r: Int, g: Int, b: Int) = 0 }
internal class Canvas {
    fun drawColor(color: Int) {}
    fun drawLine(a: Float, b: Float, c: Float, d: Float, paint: Paint) {}
}
internal class Surface {
    fun lockCanvas(area: Any?) = Canvas()
    fun unlockCanvasAndPost(canvas: Canvas) {}
}

/** The main thread is the one that runs this check, and it only acts in [pump]. */
internal class Looper { companion object { fun getMainLooper() = Looper() } }
internal val mainQueue = LinkedBlockingQueue<() -> Unit>()
internal class Handler(looper: Looper) { fun post(run: () -> Unit) = mainQueue.add(run) }
internal lateinit var mainThread: Thread
private fun pump() { while (true) (mainQueue.poll() ?: return)() }
/** Run main until [done], and fail if that never happens. */
private fun pumpUntil(what: String, done: () -> Boolean) {
    val end = System.nanoTime() + 20_000_000_000
    while (!done()) {
        check(System.nanoTime() < end) { "timed out: $what" }
        mainQueue.poll(5, TimeUnit.MILLISECONDS)?.invoke()
    }
}
private fun until(what: String, done: () -> Boolean) {
    val end = System.nanoTime() + 20_000_000_000
    while (!done()) { check(System.nanoTime() < end) { "timed out: $what" }; Thread.sleep(1) }
}

internal val faults = CopyOnWriteArrayList<String>()
internal fun expect(ok: Boolean, fault: () -> String) { if (!ok) faults += fault() }

internal class VideoMirror(
    val surface: Surface, val padX: Float = 0f, val padY: Float = 0f, val pinned: Boolean = false,
    val aspect: Float = 0f, val transparentFit: Boolean = false, val aperture: Pair<Float, Float>? = null,
) {
    fun copy(
        padX: Float = this.padX, padY: Float = this.padY, pinned: Boolean = this.pinned,
        aspect: Float = this.aspect, aperture: Pair<Float, Float>? = this.aperture,
        before: ((Long) -> Unit)? = null, presented: (() -> Unit)? = null,
        crop: (() -> VideoCrop?)? = null, ink: (() -> VideoAim)? = null,
        tiles: (() -> List<VideoTile>)? = null,
    ) = VideoMirror(surface, padX, padY, pinned, aspect, transparentFit, aperture)
}
internal data class VideoTile(val output: FocusRect, val crop: VideoCrop)
internal data class VideoCrop(val left: Float, val top: Float, val right: Float, val bottom: Float, val aspect: Float) {
    val empty get() = right <= left || bottom <= top
}

/** Attaches and detaches outputs on its own thread, like the real one. */
internal class VideoCompositor(val width: Int, val height: Int) : AutoCloseable {
    val input = Surface()
    var sourceAspect = 1f
    private val gl = Executors.newSingleThreadExecutor { Thread(it).also { t -> t.isDaemon = true } }
    @Volatile private var closed = false
    val closes = AtomicInteger()
    val group = scene.get()
    init {
        expect(all.none { it.group == group && it.closes.get() == 0 }) { "the replacement started while the old compositor was open" }
        expect(first.getAndSet(false) || Thread.currentThread() !== mainThread) { "main waited for a new compositor" }
        expect(WindowVideo.all.none { it.group == group && it.closes.get() == 0 }) { "the replacement started while the old stream was running" }
        starting.get()()
        all += this
    }
    fun mirrors(values: List<VideoMirror>) {
        if (closed) return
        gl.execute {
            Thread.sleep(slowGlMs.get())
            producers.entries.removeIf { it.value === this && values.none { v -> v.surface === it.key } }
            values.forEach { v ->
                val other = producers.put(v.surface, this)
                expect(other == null || other === this) { "two producers on one output" }
            }
        }
    }
    fun flushOutputs() { if (!closed) gl.submit {}.get() }
    fun tryShapeUpdate(update: () -> Unit): Boolean { if (closed) return false; update(); return true }
    fun invalidateInk() {}
    fun outputs() = producers.filterValues { it === this }.keys.toSet()
    override fun close() {
        expect(Thread.currentThread() !== mainThread) { "main waited for the old compositor" }
        closed = true
        gl.submit { producers.entries.removeIf { it.value === this } }.get()
        closes.incrementAndGet()
    }
    companion object {
        val all = CopyOnWriteArrayList<VideoCompositor>()
        val producers = ConcurrentHashMap<Surface, VideoCompositor>()
        val slowGlMs = AtomicLong()
        /** Every scenario is a group with one capture, whose first compositor is made on main. */
        val scene = AtomicInteger()
        val first = AtomicBoolean()
        val starting = AtomicReference<() -> Unit> {}
    }
}
internal class WindowVideo(val video: VideoCompositor, val frame: (Long, JSONObject) -> Unit) : AutoCloseable {
    val group = VideoCompositor.scene.get()
    val closes = AtomicInteger()
    @Volatile var stopped = false
    @Volatile var playing = false
    init { all += this }
    fun setActive(value: Boolean) { playing = value }
    fun stop() { stopped = true }
    override fun close() {
        expect(Thread.currentThread() !== mainThread) { "main waited for the old stream" }
        stop(); closing.get()(); closes.incrementAndGet()
    }
    private var pts = 0L
    /** A frame arrives on the stream's thread. */
    fun send(width: Int, height: Int) {
        val meta = JSONObject().put("width", width).put("height", height)
        Thread { frame(++pts, meta) }.also { it.start(); it.join() }
    }
    companion object {
        val all = CopyOnWriteArrayList<WindowVideo>()
        val closing = AtomicReference<() -> Unit> {}
    }
}
internal class DeskConnection {
    class State(var value: WorkspaceInfo?)
    val workspaceInfo = State(null)
    fun isVideoActive() = true
    fun captureWindow(id: Long, video: VideoCompositor, failed: (String) -> Unit, frame: (Long, JSONObject) -> Unit): WindowVideo? =
        WindowVideo(video, frame)
}
"""

checks = """
/** One capture with its pool. The gate holds a chosen blocking step until the check opens it. */
private class Scene {
    val group = VideoCompositor.scene.incrementAndGet()
    val errors = mutableListOf<String>()
    init { VideoCompositor.first.set(true); VideoCompositor.starting.set {}; WindowVideo.closing.set {}; VideoCompositor.slowGlMs.set(0) }
    val pool = WindowCapturePool(DeskConnection())
    fun attach(surface: Surface) = pool.attach(42, surface, {}, { errors += it })
    val videos get() = VideoCompositor.all.filter { it.group == group }
    val streams get() = WindowVideo.all.filter { it.group == group }
    fun attached(video: VideoCompositor): Set<Surface> { video.flushOutputs(); return video.outputs() }
    /** Nothing may be left, and nothing may be closed twice. */
    fun ended() {
        pumpUntil("everything to close") { (videos.map { it.closes.get() } + streams.map { it.closes.get() }).all { it >= 1 } }
        Thread.sleep(20); pump()
        check(videos.all { it.closes.get() == 1 } && streams.all { it.closes.get() == 1 }) {
            "closed videos=${videos.map { it.closes }} streams=${streams.map { it.closes }}"
        }
        check(VideoCompositor.producers.isEmpty()) { "an output is still attached" }
        check(faults.isEmpty()) { faults.distinct().joinToString() }
    }
}
private class Gate : () -> Unit {
    private val open = CountDownLatch(1); private val reached = CountDownLatch(1)
    override fun invoke() { reached.countDown(); check(open.await(20, TimeUnit.SECONDS)) }
    fun reached() = check(reached.await(20, TimeUnit.SECONDS)) { "the blocking step was not reached" }
    fun open() = open.countDown()
}

private fun checkRebuild() {
    val scene = Scene(); val a = Surface(); val b = Surface(); val c = Surface()
    val leaseA = scene.attach(a); val leaseB = scene.attach(b)
    val old = scene.videos.single(); val stream = scene.streams.single()
    check(old.width to old.height == (1280 to 800) && scene.attached(old) == setOf(a, b))
    stream.send(1280, 800); pump()
    check(scene.videos.size == 1) { "an unchanged size replaced the compositor" }

    // A size that is gone again before main acts needs no replacement, and does not block a later one.
    stream.send(640, 480); stream.send(1280, 800); pump()
    check(!stream.stopped) { "a size that went back replaced the compositor" }

    val gate = Gate(); WindowVideo.closing.set(gate)
    VideoCompositor.slowGlMs.set(300) // The outputs are still being detached when a pane goes.
    stream.send(640, 480); pump(); gate.reached()
    check(stream.stopped && scene.videos.size == 1)
    // While the old stream ends, main goes on: panes come, change and go.
    check(!leaseA.tryShapeUpdate { error("the old compositor is ending") })
    leaseA.update(.1f, .1f, true, 1.5f)
    val leaseC = scene.attach(c)
    leaseB.close()
    check(!VideoCompositor.producers.containsKey(b)) { "a pane could free a surface that was still attached" }
    VideoCompositor.slowGlMs.set(0)
    stream.send(800, 600) // Its last frame has yet another size.
    gate.open()
    pumpUntil("the new stream") { scene.streams.size == 2 }
    val next = scene.videos.last()
    check(scene.videos.size == 2 && next.width to next.height == (800 to 600)) { "${next.width}x${next.height}" }
    check(scene.attached(next) == setOf(a, c)) { "the panes did not move to the new compositor" }
    check(scene.streams.last().playing && scene.streams.last().video === next)
    check(leaseA.tryShapeUpdate {})

    // The next change works the same way.
    WindowVideo.closing.set {}
    scene.streams.last().send(320, 240)
    pumpUntil("the third stream") { scene.streams.size == 3 }
    check(scene.videos.last().width == 320 && scene.attached(scene.videos.last()) == setOf(a, c))
    leaseA.close(); leaseC.close()
    scene.ended()
    check(scene.errors.isEmpty())
}

/** Submenus lie in the frames of the first menu, so those start with room, and grow if that is not enough. */
private fun checkMenus() {
    val scene = Scene(); val surface = Surface()
    val area = PopupSheetArea(0, 0, 2400, 2400, withOwner = true)
    val lease = scene.pool.attach(42, surface, {}, { scene.errors += it }, sheet = area)
    val video = scene.videos.single()
    check(video.width to video.height == (1600 to 1200)) { "${video.width}x${video.height}" }
    val stream = scene.streams.single()
    stream.send(1600, 1200); pump()
    check(!stream.stopped) { "a menu with room replaced its compositor" }
    stream.send(2000, 1200)
    pumpUntil("the larger frame") { scene.streams.size == 2 }
    check(scene.videos.last().let { it.width to it.height } == (2000 to 1200) && scene.attached(scene.videos.last()) == setOf(surface))
    lease.close(); scene.ended()
    // The menus of an application's window lie in the frames of that window, which has its own size.
    VideoCompositor.first.set(true)
    val window = scene.pool.attach(42, surface, {}, {}, sheet = area.copy(withOwner = false))
    check(scene.videos.last().let { it.width to it.height } == (1280 to 800))
    window.close(); scene.ended()
    check(WindowCaptureFormat.menuSize(300, 1500) == (1600 to 1504))
    check(WindowCaptureFormat.menuSize(5000, 400).let { WindowCaptureFormat.valid(it.first, it.second) })
}

/** The last pane goes at every stage of a rebuild. */
private fun checkRetired() {
    run { // Requested, but main has not started it.
        val scene = Scene(); val lease = scene.attach(Surface())
        scene.streams.single().send(640, 480)
        lease.close(); pump(); scene.ended()
        check(scene.videos.size == 1)
    }
    run { // The old stream is ending.
        val scene = Scene(); val lease = scene.attach(Surface()); val gate = Gate()
        WindowVideo.closing.set(gate)
        scene.streams.single().send(640, 480); pump(); gate.reached()
        lease.close(); gate.open(); scene.ended()
        check(scene.videos.size == 1 && scene.streams.size == 1) { "a retired capture was rebuilt" }
    }
    run { // The new compositor is starting.
        val scene = Scene(); val lease = scene.attach(Surface()); val gate = Gate()
        VideoCompositor.starting.set(gate)
        scene.streams.single().send(640, 480); pump(); gate.reached()
        lease.close(); gate.open()
        pumpUntil("the unused compositor") { scene.videos.size == 2 }
        scene.ended()
        check(scene.streams.size == 1) { "a retired capture opened a stream" }
    }
    run { // It is ready, but main has not installed it.
        val scene = Scene(); val lease = scene.attach(Surface())
        scene.streams.single().send(640, 480); pump()
        until("the result") { mainQueue.isNotEmpty() }
        lease.close(); scene.ended()
        check(scene.videos.size == 2 && scene.streams.size == 1)
    }
}

private fun checkFailure() {
    val scene = Scene(); val lease = scene.attach(Surface())
    VideoCompositor.starting.set { error("no context") }
    scene.streams.single().send(640, 480)
    pumpUntil("the error") { scene.errors.isNotEmpty() }
    check(scene.errors == listOf("no context")) { "${scene.errors}" }
    lease.close(); scene.ended()
    // A pane that tries again gets a new capture.
    VideoCompositor.starting.set {}; VideoCompositor.first.set(true)
    val surface = Surface(); val again = scene.attach(surface)
    check(scene.streams.size == 2 && scene.attached(scene.videos.last()) == setOf(surface))
    again.close(); scene.ended()
}

fun main() {
    mainThread = Thread.currentThread()
    checkRebuild(); checkMenus(); checkRetired(); checkFailure()
    println("PASS capture rebuild: order, main never waits, panes during a rebuild, room for submenus, retirement in every stage, failure")
}
"""

code = (
    platform
    + production(
        "WindowCapturePool.kt",
        "WindowCaptureSource.kt",
        "WindowCaptureMember.kt",
        "PopupSheetArea.kt",
        "WindowCaptureLayout.kt",
        "WindowCaptureFormat.kt",
        "BackgroundRelease.kt",
        "RenderPolicy.kt",
        "WorkspaceInfo.kt",
        "FocusRect.kt",
        "VideoAim.kt",
    )
    + checks
)
with tempfile.TemporaryDirectory(prefix="floatdesk-android-json-") as directory:
    run_check(
        "CaptureRebuildCheck",
        code,
        extra_sources=packages,
        classpath=(str(android_json(Path(directory))),),
    )
