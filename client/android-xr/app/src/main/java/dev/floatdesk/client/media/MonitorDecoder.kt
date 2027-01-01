package dev.floatdesk.client.media

import android.os.SystemClock
import android.util.Log
import android.view.Surface
import dev.floatdesk.client.geometry.ViewProjection
import dev.floatdesk.client.net.DetailDiagnostics
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Receives and shows one desktop video stream: RTP packets come in on [socket], are reassembled
 * into H.264 access units, decoded by `DesktopCodec` and drawn by a `VideoCompositor`.
 *
 * `DeskConnection` creates one per monitor and replaces it when the stream format changes. Two
 * threads run between [start] and [stop]: "floatdesk-net" receives, and "floatdesk-decode" owns the
 * codec and creates the compositor. The setters may be called from any thread, before or after the
 * compositor exists; each value is stored first so that a new compositor picks it up.
 *
 * H.264 frames build on each other, so after any loss the stream is useless until the next
 * keyframe. Every recovery path therefore drops what is queued, asks for a keyframe and ignores
 * other access units until it arrives.
 *
 * The device check `DecoderIdleSmoke` reads the private fields `compositor`, `sps`, `pps` and
 * `pending` by name.
 */
internal class MonitorDecoder(
    private val socket: DatagramSocket,
    private val width: Int,
    private val height: Int,
    /** When set, the first frame is saved here and nothing is shown. See `LumaDump`. */
    private val dumpFile: File? = null,
    /** Asks the host for a keyframe. Called for every unusable access unit, from either thread. */
    private val onGap: () -> Unit = {},
    /** Called on the decode thread for every decoded frame. */
    private val onFrame: () -> Unit = {},
    /** Asks the host to resend an RTP packet, given its source identifier and sequence number. */
    private val onNack: (Int, Int) -> Unit = { _, _ -> },
) {
    private val running = AtomicBoolean(true)
    private val renderingActive = AtomicBoolean(true)
    private var receiveThread: Thread? = null
    private var decodeThread: Thread? = null

    // Handed from the receive thread to the decode thread.
    private val pending = ArrayBlockingQueue<ByteArray>(PendingAccessUnits)
    private val sps = AtomicReference<ByteArray?>(null)
    private val pps = AtomicReference<ByteArray?>(null)
    /** True while access units are ignored because the next usable one is a keyframe. */
    private val awaitingKey = AtomicBoolean(true)

    // The latest value of everything the compositor is told.
    private val surface = AtomicReference<Surface?>(null)
    private val sharpness = AtomicReference(0f)
    private val aim = AtomicReference(VideoAim())
    private val presentation = AtomicReference(ScreenPresentation())
    private val projection = AtomicReference<ViewProjection?>(null)
    private val detailDiagnostics = AtomicReference(DetailDiagnostics())
    @Volatile private var compositor: VideoCompositor? = null

    // Times in elapsedRealtime milliseconds, 0 for never. They only feed log lines.
    @Volatile private var lastPacketAt = 0L
    @Volatile private var lastAccessUnitAt = 0L
    @Volatile private var lastDecodedAt = 0L
    @Volatile private var lastRecoveryLogAt = 0L
    @Volatile private var lastRecoveryReason = ""

    fun start() {
        receiveThread = Thread({ receiveLoop() }, "floatdesk-net").also { it.start() }
        decodeThread = Thread({ decodeLoop() }, "floatdesk-decode").also { it.start() }
    }

    /**
     * Closes the socket and waits up to half a second for each thread. The decode thread releases
     * the codec and the compositor itself, which can finish after this returns.
     */
    fun stop() {
        running.set(false)
        socket.close()
        receiveThread?.join(500)
        decodeThread?.join(500)
    }

    fun isHealthy(): Boolean =
        running.get() && receiveThread?.isAlive == true && decodeThread?.isAlive == true

    /** Sends one byte to [host] so that firewalls on the way let its video packets back in. */
    fun punch(host: InetSocketAddress) {
        runCatching {
            socket.send(DatagramPacket(byteArrayOf(0), 1, host))
        }
    }

    /** Pauses or resumes decoding. While paused the codec is released but the socket stays open. */
    fun setRenderingActive(active: Boolean) {
        if (renderingActive.getAndSet(active) == active) return
        pending.clear()
        if (active) recover("visible stream resumed") else awaitingKey.set(true)
    }

    /**
     * Shows the stream on [next]. The compositor is told directly because an idle desktop may not
     * send another access unit for a long time.
     */
    fun attach(next: Surface) {
        surface.set(next)
        if (renderingActive.get()) compositor?.output(next)
    }

    fun detach() {
        surface.set(null)
        compositor?.output(null)
    }

    fun refreshOutput() {
        compositor?.output(surface.get(), true)
    }

    fun releaseOutput() {
        compositor?.output(null)
    }

    /** The size that the desktop was last drawn at, or null before its first frame. */
    fun outputPixels() = compositor?.outputPixels?.takeIf { it.first > 2 && it.second > 2 }

    fun recoverOutput() {
        refreshOutput()
        recover("output recovery")
    }

    fun sharpening(value: Float) {
        sharpness.set(value)
        compositor?.sharpen(value)
    }

    fun projection(value: ViewProjection?) {
        projection.set(value)
        compositor?.projection(value)
    }

    fun presentation(value: ScreenPresentation) {
        presentation.set(value)
        compositor?.presentation(value)
    }

    fun overlay(value: VideoAim) {
        aim.set(value)
        compositor?.overlay(value)
    }

    fun detailDebug(value: DetailDiagnostics) {
        detailDiagnostics.set(value)
        compositor?.detailDebug(value)
    }

    fun diagnosticSnapshot() = compositor?.diagnosticSnapshot()

    fun qualityOutputLimit(): Int = compositor?.outputLimit ?: 4096

    /** The compositor, or null before it is ready and when the codec renders directly. */
    fun windowRenderer(): VideoCompositor? = compositor

    fun lastPresentedAt() = compositor?.lastPresentedAt ?: 0L

    private fun streamProgress(now: Long): String {
        fun age(time: Long) = if (time == 0L) "never" else "${(now-time).coerceAtLeast(0)}ms"
        return "packet=${age(lastPacketAt)} access_unit=${age(lastAccessUnitAt)} decoded=${age(lastDecodedAt)} presented=${age(lastPresentedAt())} queue=${pending.size} awaiting_key=${awaitingKey.get()} surface=${surface.get()?.isValid==true}"
    }

    /** Runs on "floatdesk-net" until [stop] closes the socket. */
    private fun receiveLoop() {
        val depacketizer = H264Depacketizer()
        val reorder = RtpReorder()
        val buffer = ByteArray(PacketBytes)
        val packet = DatagramPacket(buffer, buffer.size)
        var packets = 0
        var lastVideoActivityNs = System.nanoTime()
        var lastSilenceLogAt = 0L
        try {
            socket.receiveBufferSize = SocketBufferBytes
            socket.soTimeout = ReceiveTimeoutMs
        } catch (error: SocketException) {
            if (running.get()) Log.w(TAG, "Video socket unavailable during receiver startup", error)
            return
        }
        while (running.get()) {
            val ready =
                try {
                    packet.setLength(buffer.size)
                    socket.receive(packet)
                    lastPacketAt = SystemClock.elapsedRealtime()
                    lastVideoActivityNs = System.nanoTime()
                    packets += 1
                    if (packets == 1 || packets % PacketsPerLogLine == 0) {
                        Log.i(
                            TAG,
                            "video packets=$packets last=${packet.length} surface=${surface.get() != null}",
                        )
                    }
                    reorder.push(buffer, packet.length, System.currentTimeMillis())
                } catch (_: SocketTimeoutException) {
                    reorder.flush(System.currentTimeMillis())
                } catch (_: SocketException) {
                    break
                }
            if (!renderingActive.get()) {
                lastVideoActivityNs = System.nanoTime()
                depacketizer.restart()
                reorder.consumeRestart()
                continue
            }
            val nowNs = System.nanoTime()
            if (nowNs - lastVideoActivityNs >= SilenceBeforeRecoveryNs) {
                val elapsed = SystemClock.elapsedRealtime()
                if (elapsed - lastSilenceLogAt >= SilenceLogIntervalMs) {
                    Log.w(TAG, "video receive timeout ${streamProgress(elapsed)}")
                    lastSilenceLogAt = elapsed
                }
                lastVideoActivityNs = nowNs
                depacketizer.restart()
                recover("video packets timed out")
            }
            if (reorder.consumeRestart()) {
                depacketizer.restart()
                recover("RTP source restarted")
            }
            for (ordered in ready) {
                val accessUnit = depacketizer.push(ordered, ordered.size)
                if (depacketizer.consumeLoss()) recover("RTP packet loss")
                if (accessUnit != null) queueAccessUnit(accessUnit)
            }
            val now = System.currentTimeMillis()
            reorder.repair(now, depacketizer.incomplete())?.let { (source, sequence) ->
                onNack(source, sequence)
            }
            if (depacketizer.incomplete() && reorder.expiredTail(now)) {
                depacketizer.restart()
                recover("Video repair timed out")
            }
        }
    }

    /** Remembers the parameter sets in [accessUnit] and queues it unless a keyframe is awaited. */
    private fun queueAccessUnit(accessUnit: ByteArray) {
        lastAccessUnitAt = SystemClock.elapsedRealtime()
        visitAnnexB(accessUnit) { start, end ->
            if (start < end)
                when (accessUnit[start].toInt() and 0x1F) {
                    7 -> sps.set(accessUnit.copyOfRange(start, end))
                    8 -> pps.set(accessUnit.copyOfRange(start, end))
                }
        }
        val keyframe = isKeyframe(accessUnit)
        if (awaitingKey.get() && !keyframe) {
            onGap()
            return
        }
        if (keyframe) awaitingKey.set(false)
        if (!pending.offer(accessUnit)) {
            recover("compressed queue overflow")
            if (keyframe) {
                awaitingKey.set(false)
                pending.offer(accessUnit)
            }
        }
    }

    /** Drops queued access units and waits for a keyframe. Safe to call from any thread. */
    private fun recover(reason: String) {
        val now = SystemClock.elapsedRealtime()
        val requestingKey = !awaitingKey.getAndSet(true)
        if (
            requestingKey ||
                reason != lastRecoveryReason ||
                now - lastRecoveryLogAt >= RecoveryLogIntervalMs
        ) {
            Log.w(
                TAG,
                "video recovery reason=$reason request_keyframe=$requestingKey ${streamProgress(now)}",
            )
            lastRecoveryReason = reason
            lastRecoveryLogAt = now
        }
        pending.clear()
        onGap()
    }

    /**
     * Creates the compositor, then feeds the codec until [stop]. The compositor is created here
     * because it waits for its own GL thread to become ready.
     */
    private fun decodeLoop() {
        val dump = dumpFile?.let { LumaDump(it, width, height) }
        val codec =
            DesktopCodec(
                width,
                height,
                dump,
                running = running::get,
                onGap = onGap,
                onDecoded = {
                    onFrame()
                    lastDecodedAt = SystemClock.elapsedRealtime()
                },
                recover = ::recover,
            )
        val renderer = if (dump == null) startCompositor() else null
        var displayedSurface: Surface? = null
        try {
            while (running.get()) {
                if (!renderingActive.get()) {
                    codec.release()
                    if (displayedSurface != null) {
                        renderer?.output(null)
                        displayedSurface = null
                    }
                    // setRenderingActive clears the queue. Clearing it here could race with a
                    // resume keyframe that was queued just after the active flag changed.
                    Thread.sleep(HiddenPollMs)
                    continue
                }
                val accessUnit =
                    try {
                        pending.poll(AccessUnitWaitMs, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        null
                    }
                if (accessUnit == null) {
                    codec.idle()
                    continue
                }
                val display = surface.get()
                if (display !== displayedSurface) {
                    renderer?.output(display)
                    displayedSurface = display
                }
                val output =
                    if (dump != null || display == null) null else renderer?.input ?: display
                codec.decode(accessUnit, output, sps.get(), pps.get())
            }
        } finally {
            codec.release()
            compositor = null
            renderer?.close()
        }
    }

    /**
     * Creates the compositor and gives it the state that was set before it existed. Returns null
     * when EGL cannot be set up; the codec then renders straight to the attached surface.
     */
    private fun startCompositor(): VideoCompositor? {
        val renderer =
            runCatching { VideoCompositor(width, height) }
                .onFailure {
                    Log.e(TAG, "Live video compositor unavailable; using direct decode", it)
                }
                .getOrNull() ?: return null
        // Published first: a setter that runs from here on reaches the compositor itself.
        compositor = renderer
        renderer.sharpen(sharpness.get())
        renderer.detailDebug(detailDiagnostics.get())
        renderer.overlay(aim.get())
        renderer.presentation(presentation.get())
        renderer.projection(projection.get())
        if (renderingActive.get()) renderer.output(surface.get())
        return renderer
    }

    private companion object {
        const val TAG = "Floatdesk"
        /** Compressed access units held while the codec is busy, before the stream starts over. */
        const val PendingAccessUnits = 4
        /** Larger than any RTP packet the host sends. */
        const val PacketBytes = 2048
        const val SocketBufferBytes = 8 * 1024 * 1024
        /** Receive timeout, which also bounds how late a lost packet is noticed. */
        const val ReceiveTimeoutMs = 20
        const val AccessUnitWaitMs = 2L
        const val PacketsPerLogLine = 600
        const val HiddenPollMs = 20L
        /** How long the stream may be silent before the host is asked for a new keyframe. */
        const val SilenceBeforeRecoveryNs = 3_000_000_000L
        const val SilenceLogIntervalMs = 30_000L
        /** Shortest time between two log lines for the same recovery reason. */
        const val RecoveryLogIntervalMs = 5_000L
    }
}
