package dev.floatdesk.client.net

import java.util.concurrent.atomic.AtomicInteger

/** One in-flight display request with retries under the original operation ID. */
internal class DisplayRequests(
    private val pending: AtomicInteger,
    private val sequence: AtomicInteger,
    private val markBusy: () -> Unit,
    private val send: (ByteArray) -> Unit,
    private val scheduleMain: (Long, () -> Unit) -> Unit,
    private val report: (String) -> Unit,
    private val reconcile: () -> Unit,
) {
    fun begin(): Int? {
        if (!pending.compareAndSet(0, -1)) return null
        val id = sequence.incrementAndGet()
        pending.set(id)
        markBusy()
        return id
    }

    fun submit(
        id: Int,
        packet: ByteArray,
        readOnly: Boolean,
        scheduleOutgoing: (Long, () -> Unit) -> Unit,
    ) {
        for (delay in retryTimes) {
            scheduleOutgoing(delay) { if (pending.get() == id) send(packet) }
        }
        scheduleMain(3000L) {
            if (pending.get() == id) {
                report(if (readOnly) "Checking screen state…" else "Applying screen changes…")
            }
        }
        scheduleMain(25000L) {
            if (pending.compareAndSet(id, 0)) {
                // A timed-out mutation may already have applied. Reconcile by querying the host.
                report("Waiting for the host; checking screen state…")
                reconcile()
            }
        }
    }

    private companion object {
        val retryTimes = longArrayOf(0L, 300L, 900L, 1800L, 3000L, 5000L, 8000L, 12000L, 18000L)
    }
}
