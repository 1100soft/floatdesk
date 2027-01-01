#!/usr/bin/env python3
"""Fail and delay the start of the video compositor and check that nothing is left behind."""

from fake_gl import IMPORTS, SOURCES
from kotlin_harness import production, run_check

stand_ins = """
internal class ViewProjection { val encodedRgba = ByteArray(0); val columns = 0; val rows = 0 }
internal data class VideoCursorGlow(val u: Float, val v: Float, val radiusU: Float, val radiusV: Float)
internal data class WindowPatch(val rect: FocusRect, val contentWidth: Float, val contentHeight: Float)
internal data class WindowDestination(
    val surface: Surface,
    val frame: (Long, WindowPatch) -> Unit,
    val clear: () -> Unit,
    val size: (Int, Int) -> Unit = { _, _ -> },
    val mask: (Long, FloatArray) -> Unit = { _, _ -> },
)
"""

checks = """
/** Shortened only where the timeout is expected, so that a slow computer cannot cause one. */
@Volatile internal var startupTimeoutMs = 60_000L
private fun compositorThreads() = Thread.getAllStackTraces().keys.filter { it.name == "floatdesk-video-gl" && it.isAlive }
private fun waitFor(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000L
    while (!condition()) {
        check(System.nanoTime() < deadline) { "timed out: $what" }
        Thread.sleep(2)
    }
}
private fun checkNothingLeft(what: String) {
    waitFor("$what: the thread to end") { compositorThreads().isEmpty() }
    check(GlTrace.alive.isEmpty()) { "$what left ${GlTrace.alive}" }
    check(SurfaceTexture.all.isEmpty()) { "$what left a texture" }
}
private fun startupError(): Throwable? = runCatching { VideoCompositor(1280, 720) }.exceptionOrNull()

fun main() {
    val compositor = VideoCompositor(1280, 720)
    val input = compositor.input
    check(compositorThreads().size == 1 && input.isValid)
    compositor.close()
    check(!input.isValid)
    checkNothingLeft("a normal start")

    for (step in listOf("eglInitialize", "eglChooseConfig", "eglCreateContext", "eglCreatePbufferSurface", "eglMakeCurrent", "glGetProgramiv")) {
        var failed = false
        GlTrace.before = { if (it == step && !failed) { failed = true; throw IllegalStateException(step) } }
        val error = startupError()
        check(error is IllegalStateException && error.cause?.message == step) { "$step: $error" }
        GlTrace.before = {}
        checkNothingLeft("a failure in $step")
    }

    // The driver answers only after the caller has given up. What it then creates belongs to nobody.
    for (step in listOf("eglInitialize", "glGetProgramiv")) {
        val answer = java.util.concurrent.CountDownLatch(1)
        GlTrace.before = { if (it == step) answer.await() }
        startupTimeoutMs = 300
        val error = startupError()
        check(error?.message == "video compositor initialization timed out") { "$step: $error" }
        check(compositorThreads().size == 1)
        GlTrace.before = {}
        answer.countDown()
        checkNothingLeft("a late $step")
    }

    startupTimeoutMs = 60_000
    // An interrupted caller gives up as well.
    val answer = java.util.concurrent.CountDownLatch(1)
    GlTrace.before = { if (it == "eglInitialize") answer.await() }
    var error: Throwable? = null
    val caller = Thread { error = startupError() }.also { it.start() }
    waitFor("the compositor thread") { compositorThreads().size == 1 }
    caller.interrupt()
    caller.join()
    check(error is InterruptedException) { "$error" }
    GlTrace.before = {}
    answer.countDown()
    checkNothingLeft("an interrupted start")
    println("Passed: compositor startup releases its thread and EGL objects after failure, timeout and interruption")
}
"""

run_check(
    "CompositorStartupCheck",
    IMPORTS
    + production(
        "VideoCompositor.kt",
        rename={
            "private const val StartupTimeoutMs = 5_000L": "private val StartupTimeoutMs get() = startupTimeoutMs"
        },
    )
    + production(
        "VideoMirror.kt",
        "VideoTile.kt",
        "EglSession.kt",
        "GlProgram.kt",
        "VideoPass.kt",
        "WindowDetailLayer.kt",
        "InkPass.kt",
        "KeyLabelPass.kt",
        "PresentationStats.kt",
        "CoalescedFrame.kt",
        "VideoAim.kt",
        "ScreenPresentation.kt",
        "FocusRect.kt",
        "DetailDiagnostics.kt",
        "SoakMetrics.kt",
    )
    + stand_ins
    + checks,
    extra_sources=SOURCES,
)
