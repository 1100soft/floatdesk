#!/usr/bin/env python3
"""The renderer's command queue is flushed regularly, between surface transactions, and safely."""

from kotlin_harness import production, run_check

sources = production("RendererQueue.kt", "SceneCoreRenderer.kt", "NativeJournal.kt")
checks = """
class FakeView { var flushes = 0; var broken = false; fun flushAndWait() { if (broken) error("engine paused"); flushes++ } }
class FakeRenderer(private val shown: FakeView) { var ready = true; fun getView(): FakeView? = shown.takeIf { ready } }
class SpatialRenderingRuntime(private val renderer: FakeRenderer)

fun main() {
    val journal = mutableListOf<String>()
    NativeJournal.install(1, { 0L }) { journal += it }
    val view = FakeView(); val renderer = FakeRenderer(view)
    val reports = mutableListOf<Pair<String, Throwable?>>()
    var idle = true; var clock = 0L; var step = 0L
    val queue = RendererQueue({ listOf("other runtime", SpatialRenderingRuntime(renderer)) }, { idle },
        { message, failure -> reports += message to failure }, { clock += step; clock })
    val interval = RendererQueue.IntervalMs; val latest = RendererQueue.LatestMs

    // At seven shapes of 700 bytes per second, even the longest wait stays far below 3 MB.
    check(latest / 1000 * 7 * 700 < 3 * 1024 * 1024 / 10)

    queue.pump(1000); queue.pump(1000 + interval - 1); check(view.flushes == 0)
    queue.pump(1000 + interval); check(view.flushes == 1)
    check(journal.count { "op=queue-flush" in it } == 1) { "no journal line" }
    var now = 1000 + interval
    repeat(100) { now += 32; queue.pump(now) }
    check(view.flushes == 2) { "not paced: ${view.flushes}" }

    // A surface transaction holds the flush up, but not for ever.
    now += interval; queue.pump(now); val base = now; val before = view.flushes
    idle = false
    queue.pump(base + interval); queue.pump(base + latest - 1); check(view.flushes == before)
    queue.pump(base + latest); check(view.flushes == before + 1)
    idle = true; now = base + latest
    check(reports.isEmpty())

    // A slow flush is reported.
    step = RendererQueue.SlowMs * 1_000_000; now += interval; queue.pump(now)
    check(reports.size == 1 && reports[0].second == null); step = 0; reports.clear()

    // Failures are reported once with their real cause, do not reach the frame loop, and are retried.
    view.broken = true
    repeat(3) { now += interval; queue.pump(now) }
    check(reports.size == 1 && reports[0].second?.message == "engine paused") { "$reports" }
    view.broken = false; val recovered = view.flushes
    now += interval; queue.pump(now); check(view.flushes == recovered + 1)

    // Another SceneCore, and a renderer that is not there yet.
    for (runtimes in listOf(emptyList(), listOf(SpatialRenderingRuntime(renderer.also { it.ready = false })))) {
        reports.clear()
        val other = RendererQueue({ runtimes }, { true }, { message, failure -> reports += message to failure })
        repeat(4) { other.pump(it * interval) }
        check(reports.size == 1 && reports[0].second != null)
    }
    println("PASS renderer queue: paced, between transactions, journaled, and harmless when it cannot be reached")
}
"""
run_check("RendererQueueCheck", sources + checks)
