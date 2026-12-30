package dev.floatdesk.client.surface

/** The pacing interval admits at most one command-sized upload, including across outputs. */
internal class NativeMeshBudget {
    companion object {
        const val MaxUploadBytes = 1024L * 1024L

        fun accepts(bytes: Long) = bytes in 0..MaxUploadBytes
    }

    private var readyAt = 0L

    /** Allow no upload before [time]. */
    @Synchronized
    fun deferUntil(time: Long) {
        readyAt = maxOf(readyAt, time)
    }

    /**
     * Run [submit] if an upload is allowed at [now]. If it reports success, the next one has to
     * wait for [interval] milliseconds. A mesh above [MaxUploadBytes] is never submitted.
     */
    @Synchronized
    fun trySubmit(now: Long, interval: Long, bytes: Long, submit: () -> Boolean): Boolean {
        if (now < readyAt || !accepts(bytes) || !submit()) return false
        deferUntil(now + interval)
        return true
    }
}
