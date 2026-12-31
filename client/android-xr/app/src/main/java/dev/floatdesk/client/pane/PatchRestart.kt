package dev.floatdesk.client.pane

import dev.floatdesk.client.net.WindowCaptureRetry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** What became of one stream of the desktop patch. Written and read on main. */
internal class PatchAttempt {
    var shown = false
    var failed = false
}

/**
 * Keeps the desktop patch of one window running until it is cancelled. A stream ends with its
 * connection, for example when the host restarts, and nothing else would start it again while the
 * wearer keeps looking at the same window. A failed one is replaced after the delay of [retry]; one
 * whose [renderer] was replaced is started again at once.
 *
 * [start] begins a stream on a renderer and reports into the attempt. Its result ends the stream.
 */
internal suspend fun <R : Any> keepPatchRunning(
    renderer: () -> R?,
    retry: WindowCaptureRetry = WindowCaptureRetry(),
    start: (R, PatchAttempt) -> AutoCloseable?,
) {
    while (currentCoroutineContext().isActive) {
        val video = renderer()
        if (video == null) {
            delay(RendererPollMs)
            continue
        }
        val attempt = PatchAttempt()
        val stream = start(video, attempt)
        try {
            while (!attempt.failed && renderer() === video) delay(StreamPollMs)
        } finally {
            stream?.close()
        }
        if (attempt.shown) retry.reset()
        if (attempt.failed) delay(retry.nextDelayMs())
    }
}

private const val RendererPollMs = 50L
private const val StreamPollMs = 100L
