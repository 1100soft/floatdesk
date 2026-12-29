package dev.floatdesk.client.media

import android.os.SystemClock
import java.util.Locale

/** Rates of the last second for the diagnostics. Used on the GL thread, except [text]. */
internal class PresentationStats {
    @Volatile
    var text = "XR image 0fps · submit 0ms"
        private set

    private var submitNs = 0L
    private var at = 0L
    private var images = 0L
    private var swaps = 0L
    private var submittedNs = 0L

    /** Add the time that one output took from the first GL call to the swap. */
    fun submitted(durationNs: Long) {
        submitNs += durationNs
    }

    /** The totals of video frames received and outputs swapped so far. */
    fun sample(totalImages: Long, totalSwaps: Long) {
        val now = SystemClock.uptimeMillis()
        if (now - at < 1000) return
        val seconds = (now - at).coerceAtLeast(1) / 1000f
        val swapped = totalSwaps - swaps
        text =
            String.format(
                Locale.ROOT,
                "Image %.1ffps redraw %.1ffps · GL submit %.2fms",
                (totalImages - images) / seconds,
                swapped / seconds,
                if (swapped > 0) (submitNs - submittedNs).toDouble() / swapped / 1e6 else 0.0,
            )
        at = now
        images = totalImages
        swaps = totalSwaps
        submittedNs = submitNs
    }
}
