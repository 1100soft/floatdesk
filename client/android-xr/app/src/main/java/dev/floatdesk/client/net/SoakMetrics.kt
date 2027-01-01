package dev.floatdesk.client.net

/**
 * One measurement of the headset at [at] milliseconds. [thermal] is Android's thermal status and
 * [celsius] the temperature of the [HeatSensor].
 */
internal data class LocalSoakSample(
    val at: Long,
    val cpuPct: Double,
    val pssMiB: Double?,
    val thermal: Int,
    val celsius: Float?,
)

/** One measurement of the host, received at [at] milliseconds. */
internal data class HostSoakSample(
    val at: Long,
    val cpuPct: Double?,
    val rssMiB: Double?,
    val fps: Double?,
)

/**
 * Frames a compositor has counted since it started: new [images] from the decoder and [swaps] of
 * its output. [generation] tells compositors apart.
 */
internal data class FrameCounters(val generation: Long, val images: Long, val swaps: Long)

/** New images per second and redraws per second. */
internal data class FrameRates(val imageFps: Double, val redrawFps: Double)

/**
 * Use counter deltas across the sampling interval, and discard baselines across compositor
 * replacement.
 */
internal class SoakFrameRates {
    private var before: FrameCounters? = null
    private var beforeAt = 0L

    fun sample(at: Long, counters: FrameCounters?): FrameRates? {
        val prior = before
        val elapsed = at - beforeAt
        before = counters
        beforeAt = at
        if (
            prior == null ||
                counters == null ||
                prior.generation != counters.generation ||
                elapsed <= 0 ||
                counters.images < prior.images ||
                counters.swaps < prior.swaps
        )
            return null
        return FrameRates(
            (counters.images - prior.images) * 1000.0 / elapsed,
            (counters.swaps - prior.swaps) * 1000.0 / elapsed,
        )
    }
}
