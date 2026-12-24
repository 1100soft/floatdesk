package dev.floatdesk.client.palm

/** Invalidate callbacks built before hand tracking became unavailable. */
internal data class PalmInputEpoch(val allowed: Boolean = true, val generation: Int = 0) {
    fun update(available: Boolean): PalmInputEpoch {
        if (available == allowed) return this
        return PalmInputEpoch(available, if (available) generation else generation + 1)
    }

    fun accepts(callbackGeneration: Int): Boolean = callbackGeneration == generation
}
