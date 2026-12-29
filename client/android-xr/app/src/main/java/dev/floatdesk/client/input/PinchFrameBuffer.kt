package dev.floatdesk.client.input

/** Synchronized producer/consumer buffer for brief contacts captured between UI frame updates. */
internal class PinchFrameBuffer {
    data class Frame(
        val at: Long,
        val samples: Map<String, FingerPinch>,
        val sources: Map<String, String> = emptyMap(),
    )

    data class Drain(val frames: List<Frame>, val overwritten: Int, val stale: Int)

    private val frames = java.util.ArrayDeque<Frame>()
    private val latest = mutableMapOf<String, FingerPinch>()
    private val latestSources = mutableMapOf<String, String>()
    private var overwritten = 0

    @Synchronized
    fun offerHand(side: String, sample: FingerPinch?, at: Long, source: String = "unknown") {
        if (sample == null) latest.remove(side) else latest[side] = sample
        latestSources[side] = source
        enqueue(at, latest.toMap(), latestSources.toMap())
    }

    @Synchronized
    fun push(
        at: Long,
        samples: Map<String, FingerPinch>,
        sources: Map<String, String> = emptyMap(),
    ) {
        latest.clear()
        latest.putAll(samples)
        latestSources.clear()
        latestSources.putAll(sources)
        enqueue(at, samples, latestSources.toMap())
    }

    private fun enqueue(at: Long, samples: Map<String, FingerPinch>, sources: Map<String, String>) {
        if (frames.size >= 64) {
            frames.removeFirst()
            overwritten++
        }
        frames.addLast(Frame(at, samples, sources))
    }

    @Synchronized
    fun drainWithStats(now: Long): Drain {
        val result = frames.toList()
        frames.clear()
        // Cancel stale input, but retain fresh edges captured during the same UI stall.
        // Previously one old frame discarded the entire batch, including recent quick taps.
        val fresh = result.dropWhile { now - it.at > 120 }
        val cancel =
            if (fresh.size != result.size) listOf(Frame(fresh.firstOrNull()?.at ?: now, emptyMap()))
            else emptyList()
        val dropped = overwritten
        overwritten = 0
        return Drain(cancel + fresh, dropped, result.size - fresh.size)
    }

    @Synchronized fun drain(now: Long): List<Frame> = drainWithStats(now).frames
}
