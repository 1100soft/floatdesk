#!/usr/bin/env python3
"""Before each shape the renderer is asked whether it has stopped, and only a sure answer counts."""

from kotlin_harness import production, run_check

sources = production("RendererCheck.kt", "SceneCoreRenderer.kt", "NativeJournal.kt")
checks = """
class ServiceSpecificException(message: String) : RuntimeException(message)
class SplitEngineSharedMemoryBridge {
    var stored: Exception? = null; var strict = true; var calls = 0; var registered = 0
    fun registerBuffer(descriptor: String, bytes: Int): Any? {
        calls++
        check(descriptor == "memory" && bytes != RendererCheck.MemoryBytes)
        stored?.let { throw it }
        if (strict) throw ServiceSpecificException("Shared memory size 4096 does not match expected size $bytes")
        registered++; return null
    }
}
class SystemConnection(private val mSplitEngineSharedMemoryBridge: SplitEngineSharedMemoryBridge)
class LibraryConnection(private val system: SystemConnection) { fun getUnderlyingObject() = system }
class RendererConnection(private val library: LibraryConnection) { fun getConnectionHandle() = library }
class FakeRenderer(bridge: SplitEngineSharedMemoryBridge) {
    var ready = true
    private val connection = RendererConnection(LibraryConnection(SystemConnection(bridge)))
    fun getRendererConnection(): RendererConnection? = connection.takeIf { ready }
}
class SpatialRenderingRuntime(private val renderer: FakeRenderer)

val journal = mutableListOf<String>()
val reports = mutableListOf<Pair<String, Throwable?>>()
var nanos = 0L
var step = 0L

internal fun checker(renderer: FakeRenderer): RendererCheck {
    reports.clear(); journal.clear()
    return RendererCheck({ listOf("other runtime", SpatialRenderingRuntime(renderer)) }, { "memory" },
        { message, failure -> reports += message to failure }, { nanos += step; nanos })
}

fun main() {
    var now = 0L
    NativeJournal.install(1, { now }) { journal += it }
    val unknown = "NOT_FOUND: Attempt to use unknown material instance id: 412"

    // Healthy answers let every shape pass. The first one is reported, as proof that it works.
    var bridge = SplitEngineSharedMemoryBridge()
    var renderer = checker(FakeRenderer(bridge))
    repeat(5) { check(!renderer.rejected()) }
    check(bridge.calls == 5 && reports.size == 1 && "works" in reports[0].first) { "$reports" }

    // The stored error stops all later shapes. The journal gets the reason, the time that is known
    // to have been healthy and the last shapes, also those that it had only counted.
    val tag = NativeTag("pane:7", generation = 3)
    repeat(NativeJournal.LatestShapes + 2) { now += 40; NativeJournal.shape(tag, "mesh", 960) }
    check(!renderer.rejected()); nanos += 1_300_000_000
    bridge.stored = ServiceSpecificException(unknown)
    check(renderer.rejected()) { "the stored error was missed" }
    val line = journal.single { "op=rejected" in it }
    for (part in listOf(unknown, "healthy_ms_ago=1300", "t=400 pane:7 3:mesh:960", "t=120 pane:7"))
        check(part in line) { "missing $part in $line" }
    check("t=80 " !in line) { "the list of shapes is not bounded" }
    val calls = bridge.calls
    check(renderer.rejected() && bridge.calls == calls) { "a stopped renderer was asked again" }

    // Without a healthy answer first, an unfamiliar one is no proof. Nor is a lost connection.
    bridge = SplitEngineSharedMemoryBridge(); bridge.stored = ServiceSpecificException("other wording")
    renderer = checker(FakeRenderer(bridge))
    repeat(3) { check(!renderer.rejected()) }
    check(reports.size == 1 && reports[0].second?.message == "other wording") { "$reports" }
    bridge.stored = null; check(!renderer.rejected())
    bridge.stored = IllegalStateException("dead object"); check(!renderer.rejected())
    bridge.stored = null; check(!renderer.rejected())

    // A renderer that takes the memory after all is not asked again.
    bridge = SplitEngineSharedMemoryBridge(); bridge.strict = false
    renderer = checker(FakeRenderer(bridge))
    repeat(3) { check(!renderer.rejected()) }
    check(bridge.registered == 1 && reports.size == 1)

    // A renderer that is not there yet is reported once and found later.
    bridge = SplitEngineSharedMemoryBridge(); val late = FakeRenderer(bridge).apply { ready = false }
    renderer = checker(late)
    repeat(3) { check(!renderer.rejected()) }
    check(reports.size == 1 && reports[0].second != null)
    late.ready = true; check(!renderer.rejected() && bridge.calls == 1)

    // For a short time after a creation it is asked in every frame, and not before or later.
    bridge = SplitEngineSharedMemoryBridge(); renderer = checker(FakeRenderer(bridge))
    renderer.watch(500, null); renderer.watch(500, 600); renderer.watch(500 + RendererCheck.WatchMs + 1, 500)
    check(bridge.calls == 0)
    renderer.watch(500, 500); renderer.watch(500 + RendererCheck.WatchMs, 500)
    check(bridge.calls == 2)
    NativeJournal.record(tag, "shape"); now = 7_000; NativeJournal.record(tag, "create", "target=collider")
    now = 9_000; NativeJournal.record(tag, "created")
    check(NativeJournal.createdAt == 7_000L) { "${NativeJournal.createdAt}" }

    // The time it takes is reported about once a minute.
    bridge = SplitEngineSharedMemoryBridge(); renderer = checker(FakeRenderer(bridge)); step = 200_000
    repeat(10) { renderer.rejected() }
    check(reports.size == 1)
    nanos += RendererCheck.ReportMs * 1_000_000; repeat(3) { renderer.rejected() }
    check(reports.size == 2 && "11 times, 200 µs on average, 200 µs at most" in reports[1].first) { "$reports" }
    println("PASS renderer check: healthy, stopped, unfamiliar answers, late renderer, measured time")
}
"""
run_check("RendererCheckCheck", sources + checks)
