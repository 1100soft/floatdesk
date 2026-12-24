package dev.floatdesk.client.surface

/** The pacing interval admits at most one command-sized upload, including across outputs. */
internal class NativeMeshBudget {
    companion object {
        const val MaxUploadBytes = 1024L * 1024L

        fun accepts(bytes: Long) = bytes in 0..MaxUploadBytes
    }

    private var readyAt = 0L

    @Synchronized
    fun deferUntil(time: Long) {
        readyAt = maxOf(readyAt, time)
    }

    @Synchronized
    fun trySubmit(now: Long, interval: Long, bytes: Long, submit: () -> Boolean): Boolean {
        if (now < readyAt || !accepts(bytes) || !submit()) return false
        deferUntil(now + interval)
        return true
    }
}
