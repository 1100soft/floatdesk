#!/usr/bin/env python3
"""The size of the desktop's video is requested again until the video is drawn at it."""

from kotlin_harness import production, run_check

checks = """
private val small = 3456 to 2160
private val full = 5120 to 3200

fun main() {
    val reports = mutableListOf<String>()
    val output = VideoOutputRequest { reports += it }
    // Between two windows the full size stays. Without one for longer it is given up.
    check(output.size(null, 0) == null)
    check(output.size(full, 1_000) == full && output.size(null, 2_500) == full && output.size(full, 2_600) == full)
    check(output.size(null, 5_599) == full && output.size(null, 5_600) == null && output.size(null, 9_000) == null)

    // The size arrived in time: nothing more to do, also later while the picture stands still.
    check(!output.repeat(small, 0)) { "nothing was requested" }
    output.requested(full, 1_000)
    check(!output.repeat(small, 1_100)) { "compared before it could be drawn" }
    check(!output.repeat(full, 1_300) && !output.repeat(small, 9_000) && reports.isEmpty())

    // A request was lost. It is repeated, but only after a frame was drawn.
    output.requested(full, 10_000)
    check(!output.repeat(null, 10_500) && output.repeat(small, 10_516))
    output.requested(full, 10_520)
    check(!output.repeat(small, 10_700) && output.repeat(small, 10_800) && !output.repeat(full, 11_100))
    check(reports.single() == "desktop output size (5120, 3200) reached after 2 repeats") { "$reports" }

    // A new request starts over. A size that never comes ends the attempts and is reported once.
    reports.clear(); output.requested(small, 20_000); output.requested(full, 20_200)
    check(!output.repeat(small, 20_400)) { "the first request counted for the second" }
    var times = 0
    for (now in 20_500L..90_000L step 50) if (output.repeat(small, now)) times++
    check(times == 12 && reports.size == 1 && "not reached, drawn=(3456, 2160)" in reports[0]) { "$times $reports" }
    println("PASS video output: size kept between windows, requested again until it is drawn, limited repeats")
}
"""
run_check("VideoOutputCheck", production("VideoOutputRequest.kt") + checks)
