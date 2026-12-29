package dev.floatdesk.client.surface

/** Holds a video surface allocation or replacement through its first presented frame. */
internal class VideoSurfaceTransactions {
    companion object {
        const val PresentationTimeoutMs = 1500L
        const val SettleMs = 300L
        const val ModelAllocationIntervalMs = 80L

        fun needsPresentationTicket(replaceCanvas: Boolean, hasPresented: Boolean) =
            replaceCanvas || !hasPresented
    }

    private var nextTicket = 0L
    private var active: Long? = null
    private var readyAt = 0L
    private val retirements = ArrayDeque<(Long) -> Unit>()

    /**
     * True when no surface is in transition, the last one has settled and nothing waits to be
     * retired.
     */
    @Synchronized
    fun isIdle(now: Long): Boolean = active == null && now >= readyAt && retirements.isEmpty()

    /**
     * Begin a transaction, or return null when it has to wait. The caller must end it with
     * [release] or [cancelBeforeSubmission].
     */
    @Synchronized
    fun acquire(now: Long): Long? {
        if (!isIdle(now)) return null
        return (++nextTicket).also { active = it }
    }

    /** Retire a surface later, in a transaction of its own. Retirements go before new surfaces. */
    @Synchronized
    fun enqueueRetirement(retire: (Long) -> Unit) {
        retirements.addLast(retire)
    }

    /** Run at most one retirement. Return whether another pump is needed. */
    @Synchronized
    fun pumpRetirements(now: Long): Boolean {
        if (active == null && now >= readyAt && retirements.isNotEmpty()) {
            val ticket = ++nextTicket
            active = ticket
            try {
                retirements.removeFirst()(ticket)
            } finally {
                release(ticket, now)
            }
        }
        return retirements.isNotEmpty()
    }

    /** End a transaction in which nothing was submitted. The next one may begin at once. */
    @Synchronized
    fun cancelBeforeSubmission(ticket: Long) {
        if (active == ticket) active = null
    }

    /** End a transaction. The next one may begin [settleMs] milliseconds after [now]. */
    @Synchronized
    fun release(ticket: Long, now: Long, settleMs: Long = SettleMs) {
        if (active != ticket) return
        active = null
        readyAt = now + settleMs
    }
}
