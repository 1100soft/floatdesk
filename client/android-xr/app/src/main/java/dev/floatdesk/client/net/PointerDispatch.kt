package dev.floatdesk.client.net

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Owns outgoing input coalescing and discards queued edges across connection epochs. */
internal class PointerDispatch(
    private val outgoing: () -> Handler?,
    private val connected: () -> Boolean,
    private val hasMonitor: (Int) -> Boolean,
    private val inputEpoch: AtomicInteger,
    private val running: () -> Boolean,
    private val control: () -> DatagramSocket?,
    private val remote: () -> InetSocketAddress?,
) {
    private val pointerSeq = AtomicInteger()
    private val clickSeq = AtomicInteger()
    private var pointerDragging = false

    private data class DragPoint(
        val monitor: Int,
        val u: Float,
        val v: Float,
        val key: String?,
        val epoch: Int,
    )

    private var lastDragPoint: DragPoint? = null
    private val padSeq = AtomicInteger()
    private val pendingPad = AtomicReference<ByteArray?>(null)
    private val padFlushPosted = AtomicBoolean(false)
    private var padFingers = 0
    private val pendingPointer = AtomicReference<ByteArray?>(null)
    private val pointerFlushPosted = AtomicBoolean(false)

    fun clearPending() {
        pendingPointer.set(null)
        pendingPad.set(null)
    }

    fun reset() {
        clearPending()
        resetEdges()
        padFlushPosted.set(false)
    }

    fun resetEdges() {
        pointerDragging = false
        lastDragPoint = null
        padFingers = 0
    }

    fun resetPointerFlush() {
        pointerFlushPosted.set(false)
    }

    fun movePointer(
        monitor: Int,
        x: Float,
        y: Float,
        dragging: Boolean = false,
        spaceKey: String? = null,
    ) {
        if (!connected() || !hasMonitor(monitor) || x !in 0f..1f || y !in 0f..1f) {
            if (!dragging) releasePointer()
            return
        }
        queuePointer(monitor, x, y, dragging, spaceKey)
    }

    private fun queuePointer(
        monitor: Int,
        x: Float,
        y: Float,
        dragging: Boolean,
        spaceKey: String?,
        epoch: Int = inputEpoch.get(),
    ) {
        if (dragging) lastDragPoint = DragPoint(monitor, x, y, spaceKey, epoch)
        else lastDragPoint = null
        val sequence = pointerSeq.incrementAndGet()
        val packet =
            if (spaceKey == null) Protocol.pointerMove(monitor, x, y, sequence, dragging)
            else
                Protocol.workspace(
                    org.json
                        .JSONObject()
                        .put("type", "handPointer")
                        .put("monitor", monitor)
                        .put("u", x)
                        .put("v", y)
                        .put("sequence", sequence)
                        .put("dragging", dragging)
                        .put("key", spaceKey)
                        .toString()
                )
        if (dragging != pointerDragging) {
            pointerDragging = dragging
            pendingPointer.set(null)
            // Button edges must not disappear into a newer coalesced motion frame.
            outgoing()?.post { if (inputEpoch.get() == epoch) send(packet) }
        } else {
            pendingPointer.set(packet)
            schedulePointerFlush()
        }
    }

    /** Release using the last queued drag coordinates when its presentation no longer maps. */
    fun releasePointer() {
        val point = lastDragPoint ?: return
        if (!pointerDragging || !connected() || point.epoch != inputEpoch.get()) return
        // If the monitor catalogue was cleared, the host may still accept the last index.
        val monitor = if (!hasMonitor(point.monitor) && hasMonitor(0)) 0 else point.monitor
        queuePointer(monitor, point.u, point.v, false, point.key, point.epoch)
    }

    fun clickPointer(
        monitor: Int,
        x: Float,
        y: Float,
        button: Int,
        targetWindowId: Long? = null,
        captureOwnerId: Long? = null,
    ) {
        if (!connected() || !hasMonitor(monitor)) {
            Log.i(
                "FloatdeskPinch",
                "click rejected before queue button=$button monitor=$monitor connected=${connected()} hasMonitor=${hasMonitor(monitor)}",
            )
            return
        }
        val sequence = clickSeq.incrementAndGet()
        val epoch = inputEpoch.get()
        val requestedAt = System.nanoTime() / 1_000_000
        val packet =
            if (targetWindowId != null && captureOwnerId != null)
                Protocol.workspace(
                    org.json
                        .JSONObject()
                        .put("type", "windowClick")
                        .put("windowId", targetWindowId)
                        .put("ownerId", captureOwnerId)
                        .put("monitor", monitor)
                        .put("u", x)
                        .put("v", y)
                        .put("button", button)
                        .put("sequence", sequence)
                        .toString()
                )
            else Protocol.pointerClick(monitor, x, y, button, sequence)
        val handler =
            outgoing()
                ?: run {
                    Log.i(
                        "FloatdeskPinch",
                        "click rejected before queue sequence=$sequence reason=no-handler",
                    )
                    return
                }
        // Atomic click commands are deduplicated by the host. Retries cannot become extra clicks.
        handler.post {
            if (inputEpoch.get() != epoch) {
                Log.i(
                    "FloatdeskPinch",
                    "click discarded sequence=$sequence reason=input-epoch-changed queued=$epoch current=${inputEpoch.get()}",
                )
                return@post
            }
            send(packet)
            Log.i(
                "FloatdeskPinch",
                "click sent sequence=$sequence button=$button queueMs=${System.nanoTime()/1_000_000-requestedAt} epoch=$epoch",
            )
        }
        handler.postDelayed({ if (inputEpoch.get() == epoch) send(packet) }, 20)
        handler.postDelayed({ if (inputEpoch.get() == epoch) send(packet) }, 60)
    }

    fun touchpad(fingers: Int, x: Float, y: Float) {
        if (!connected()) return
        val epoch = inputEpoch.get()
        val packet = Protocol.touchpad(fingers, x, y, padSeq.incrementAndGet())
        val handler = outgoing() ?: return
        if (fingers != padFingers) {
            padFingers = fingers
            pendingPad.set(null)
            handler.post { if (inputEpoch.get() == epoch) send(packet) }
            if (fingers == 0) {
                for (delay in listOf(20L, 60L)) handler.postDelayed(
                    { if (inputEpoch.get() == epoch) send(packet) },
                    delay,
                )
            }
        } else {
            pendingPad.set(packet)
            schedulePadFlush()
        }
    }

    private fun schedulePadFlush() {
        val handler = outgoing() ?: return
        if (padFlushPosted.compareAndSet(false, true))
            handler.post {
                if (running()) pendingPad.getAndSet(null)?.let { send(it) }
                padFlushPosted.set(false)
                if (pendingPad.get() != null) schedulePadFlush()
            }
    }

    private fun schedulePointerFlush() {
        val handler = outgoing() ?: return
        if (pointerFlushPosted.compareAndSet(false, true)) handler.post { flushPointer() }
    }

    private fun flushPointer() {
        if (running()) pendingPointer.getAndSet(null)?.let { send(it) }
        pointerFlushPosted.set(false)
        if (pendingPointer.get() != null) schedulePointerFlush()
    }

    fun send(bytes: ByteArray) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val epoch = inputEpoch.get()
            outgoing()?.post { if (inputEpoch.get() == epoch) send(bytes) }
            return
        }
        val socket = control() ?: return
        val address = remote() ?: return
        runCatching { socket.send(DatagramPacket(bytes, bytes.size, address)) }
            .onFailure { if (running()) Log.w("Floatdesk", "Control datagram send failed", it) }
    }
}
