package dev.floatdesk.client.desktop

import android.os.SystemClock
import android.view.Surface
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.VideoSurfaceTransactions

/**
 * The turn of one desktop to create its curved canvas, or to resize the video on it.
 *
 * Only one video surface of the whole app may be created or replaced at a time, and the next one
 * has to wait until a frame of this one is visible. The desktop therefore holds a ticket from the
 * creation of its canvas until its first frame, a timeout or a failure. See
 * `docs/xr-crash-routes.md`.
 */
internal class DesktopSurfaceTicket(
    private val index: Int,
    private val connection: DeskConnection,
) {
    private val tag = NativeTag("desktop:$index", curved = true)
    private var ticket: Long? = null
    private var deadline = Long.MAX_VALUE

    /** The new surface, once the decoder draws on it. */
    private var output: Surface? = null

    /** The wait for a ticket has been journaled. */
    private var queued = false

    /** Give the ticket back when the frame has appeared or takes too long. Call once per frame. */
    fun check() {
        val display = output
        if (display != null && connection.desktopPresented(index, display)) settle("presented")
        else if (SystemClock.uptimeMillis() >= deadline) settle("timeout")
    }

    /** Give the ticket back, if there is one. */
    fun settle(reason: String) {
        val held = ticket ?: return
        ticket = null
        output = null
        NativeJournal.record(
            tag,
            "settled",
            "ticket=$held reason=$reason settle_ms=${VideoSurfaceTransactions.SettleMs}",
        )
        connection.videoSurfaceTransactions.release(held, SystemClock.uptimeMillis())
    }

    /**
     * Take the turn for another video size, or return false when it has to wait. The caller ends it
     * with [settle].
     *
     * The turn has to cover the whole resize, which takes several frames. The renderer may stop if
     * another pane creates a surface in between.
     */
    fun beginResize(): Boolean {
        if (ticket != null) return false
        val now = SystemClock.uptimeMillis()
        val acquired = connection.videoSurfaceTransactions.acquire(now) ?: return false
        ticket = acquired
        deadline = now + VideoSurfaceTransactions.PresentationTimeoutMs
        NativeJournal.record(tag, "started", "ticket=$acquired operation=resize")
        return true
    }

    /** The decoder now draws on [display]. */
    fun bound(display: Surface) {
        if (ticket != null) output = display
    }

    /**
     * Run [update] now if native code may take a shape of [bytes] bytes in this frame, and tell
     * whether it ran. [createsCanvas] says that it creates the curved canvas, which needs a ticket.
     */
    fun submit(createsCanvas: Boolean, bytes: Long, update: () -> Unit): Boolean {
        if (ticket != null) return false
        val transactions = connection.videoSurfaceTransactions
        if (!createsCanvas)
            return transactions.isIdle(SystemClock.uptimeMillis()) &&
                connection.tryDesktopShapeUpdate(index, bytes, update)
        if (!queued) {
            NativeJournal.record(
                tag,
                "queued",
                "timeout_ms=${VideoSurfaceTransactions.PresentationTimeoutMs}",
            )
            queued = true
        }
        val acquired = transactions.acquire(SystemClock.uptimeMillis()) ?: return false
        var started = false
        try {
            return connection.tryDesktopShapeUpdate(index, bytes) {
                started = true
                ticket = acquired
                deadline =
                    SystemClock.uptimeMillis() + VideoSurfaceTransactions.PresentationTimeoutMs
                queued = false
                NativeJournal.record(tag, "started", "ticket=$acquired")
                update()
            }
        } finally {
            if (!started) transactions.cancelBeforeSubmission(acquired)
        }
    }
}
