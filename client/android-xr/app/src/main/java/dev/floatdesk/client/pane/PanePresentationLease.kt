package dev.floatdesk.client.pane

import android.os.SystemClock
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.VideoSurfaceTransactions
import kotlinx.coroutines.delay

/**
 * The shared ticket for replacing a pane surface. It is held from before the old surface is retired
 * until the new one presents, so that only one surface changes at a time. It is given back after a
 * timeout when nothing presents.
 */
internal class PanePresentationLease(
    private val resources: MagnifierResources,
    private val connection: DeskConnection,
) {
    private var ticket: Long? = null

    /** Uptime in milliseconds. */
    private var presentationDeadline = Long.MAX_VALUE

    val held
        get() = ticket != null

    /** Wait for the ticket. None is requested while the headset is too hot. */
    suspend fun acquire() {
        NativeJournal.record(
            resources.tag(),
            "queued",
            "timeout_ms=${VideoSurfaceTransactions.PresentationTimeoutMs}",
        )
        while (ticket == null) {
            if (!connection.thermalPaused.value)
                ticket =
                    connection.videoSurfaceTransactions.acquire(
                        android.os.SystemClock.uptimeMillis()
                    )
            if (ticket == null) delay(32)
        }
        NativeJournal.record(resources.tag(), "started", "ticket=$ticket")
    }

    /** Start the timeout, once the new surface can present. */
    fun awaitPresentation() {
        if (ticket != null)
            presentationDeadline =
                android.os.SystemClock.uptimeMillis() +
                    VideoSurfaceTransactions.PresentationTimeoutMs
    }

    /** Give the ticket back when the surface presents or takes too long. [now] is uptime. */
    fun update(shown: Boolean, now: Long) {
        if (shown) settle("presented") else if (now >= presentationDeadline) settle("timeout")
    }

    fun settle(reason: String) {
        val lease = ticket ?: return
        ticket = null
        NativeJournal.record(
            resources.tag(),
            "settled",
            "ticket=$lease reason=$reason settle_ms=${VideoSurfaceTransactions.SettleMs}",
        )
        connection.videoSurfaceTransactions.release(
            lease,
            android.os.SystemClock.uptimeMillis(),
        )
    }
}
