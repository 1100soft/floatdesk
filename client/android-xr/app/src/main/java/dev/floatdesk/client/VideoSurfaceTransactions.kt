package dev.floatdesk.client

/** Holds a video surface allocation or replacement through its first presented frame. */
internal class VideoSurfaceTransactions {
    companion object {
        const val PresentationTimeoutMs=1500L
        const val SettleMs=300L
    }

    private var nextTicket=0L
    private var active:Long?=null
    private var readyAt=0L

    @Synchronized
    fun acquire(now:Long):Long? {
        if(active!=null || now<readyAt)return null
        return (++nextTicket).also{active=it}
    }

    @Synchronized
    fun cancelBeforeSubmission(ticket:Long) {
        if(active==ticket)active=null
    }

    @Synchronized
    fun release(ticket:Long,now:Long) {
        if(active!=ticket)return
        active=null
        readyAt=now+SettleMs
    }
}
