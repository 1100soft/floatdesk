#!/usr/bin/env python3
"""Exercise the actual multi-producer frame gate without Android display dependencies."""

from kotlin_harness import production, run_check


code = (
    production(
        "CoalescedFrame.kt",
    )
    + r"""
fun main() {
    val queue = java.util.concurrent.ConcurrentLinkedQueue<() -> Unit>()
    var latest = 0
    val rendered = mutableListOf<Int>()
    lateinit var gate: CoalescedFrame
    gate = CoalescedFrame({ queue.add(it); Unit }, {
        rendered.add(latest)
        if (latest == 100) { latest = 101; gate.request() }
    })
    repeat(100) { latest = it; gate.request() }
    check(queue.size == 1)
    queue.remove().invoke()
    check(rendered == listOf(99) && queue.isEmpty())
    latest = 100; gate.request(); queue.remove().invoke()
    check(rendered == listOf(99, 100) && queue.size == 1)
    queue.remove().invoke()
    check(rendered == listOf(99, 100, 101) && queue.isEmpty())
    val start = java.util.concurrent.CountDownLatch(1)
    val workers = List(16) { Thread { start.await(); repeat(1000) { gate.request() } }.also { it.start() } }
    start.countDown(); workers.forEach { it.join() }
    check(queue.size == 1)
    queue.remove().invoke()
    check(rendered.size == 4 && queue.isEmpty())
    println("PASS concurrent redraw coalescing, latest-state rendering and updates during rendering")
}
"""
)
run_check("FrameCoalescingCheck", code)
