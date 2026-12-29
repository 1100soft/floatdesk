package dev.floatdesk.client.net

/**
 * Delays between attempts to restart a video source: half a second, doubling to at most five. A
 * pane uses one for its window capture and a desktop decoder uses one for its codec. The owner
 * calls [reset] once a frame has arrived.
 */
internal class WindowCaptureRetry {
    private var failures = 0

    fun nextDelayMs(): Long {
        val delay = minOf(5_000L, 500L shl failures.coerceAtMost(4))
        failures++
        return delay
    }

    fun reset() {
        failures = 0
    }
}
