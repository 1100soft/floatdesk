package dev.floatdesk.client.surface

/** Serialize auxiliary SceneCore surfaces with video-surface transactions and mesh submissions. */
internal class NativeSurfaceSubmission(
    private val transactions: VideoSurfaceTransactions,
    private val submitNative: (() -> Boolean) -> Boolean,
    private val now: () -> Long,
) {
    private val queued = mutableSetOf<Pair<String, String>>()

    fun trySubmit(
        tag: NativeTag,
        target: String,
        submit: () -> Unit,
        settleMs: Long = VideoSurfaceTransactions.SettleMs,
    ): Boolean {
        val key = tag.pane to target
        val ticket = transactions.acquire(now())
        if (ticket == null) {
            queue(tag, target, key)
            return false
        }
        var submitted = false
        try {
            if (
                !submitNative {
                    NativeJournal.record(tag, "started", "ticket=$ticket target=$target")
                    submit()
                    true
                }
            ) {
                queue(tag, target, key)
                return false
            }
            submitted = true
            queued.remove(key)
            return true
        } finally {
            if (submitted) {
                val completedAt = now()
                transactions.release(ticket, completedAt, settleMs)
                NativeJournal.record(
                    tag,
                    "settled",
                    "ticket=$ticket target=$target reason=auxiliary settle_ms=$settleMs",
                )
            } else transactions.cancelBeforeSubmission(ticket)
        }
    }

    private fun queue(tag: NativeTag, target: String, key: Pair<String, String>) {
        if (queued.add(key))
            NativeJournal.record(tag, "queued", "target=$target reason=native_surface_transaction")
    }
}
