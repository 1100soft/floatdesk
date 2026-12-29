package dev.floatdesk.client.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import dev.floatdesk.client.geometry.ViewProjection
import dev.floatdesk.client.net.DetailDiagnostics
import java.io.File
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "Floatdesk"

internal class MonitorDecoder(
    private val socket: java.net.DatagramSocket,
    private val width: Int,
    private val height: Int,
    private val dumpFile: File? = null,
    private val onGap: () -> Unit = {},
    private val onFrame: () -> Unit = {},
    private val onNack: (Int, Int) -> Unit = { _, _ -> },
) {
    private val renderingActive = AtomicBoolean(true)
    private val running = AtomicBoolean(true)
    private val surface = AtomicReference<Surface?>(null)
    private val pending = ArrayBlockingQueue<ByteArray>(4)
    private val sps = AtomicReference<ByteArray?>(null)
    private val pps = AtomicReference<ByteArray?>(null)
    private val awaitingKey = AtomicBoolean(true)
    @Volatile private var lastPacketAt = 0L
    @Volatile private var lastAccessUnitAt = 0L
    @Volatile private var lastDecodedAt = 0L
    @Volatile private var lastRecoveryLogAt = 0L
    @Volatile private var lastRecoveryReason = ""
    @Volatile private var compositor: VideoCompositor? = null
    private val sharpness = AtomicReference(0f)

    fun sharpening(value: Float) {
        sharpness.set(value)
        compositor?.sharpen(value)
    }

    private val aim = AtomicReference(VideoAim())
    private val presentation = AtomicReference(ScreenPresentation())
    private val projection = AtomicReference<ViewProjection?>(null)
    private var receiveThread: Thread? = null
    private var decodeThread: Thread? = null

    fun start() {
        receiveThread = Thread({ receiveLoop() }, "floatdesk-net").also { it.start() }
        decodeThread = Thread({ decodeLoop() }, "floatdesk-decode").also { it.start() }
    }

    fun punch(host: InetSocketAddress) {
        runCatching {
            socket.send(DatagramPacket(byteArrayOf(0), 1, host))
        }
    }

    fun setRenderingActive(active: Boolean) {
        if (renderingActive.getAndSet(active) == active) return
        pending.clear()
        if (active) recover("visible stream resumed") else awaitingKey.set(true)
    }

    private val detailDiagnostics = AtomicReference(DetailDiagnostics())

    fun detailDebug(value: DetailDiagnostics) {
        detailDiagnostics.set(value)
        compositor?.detailDebug(value)
    }

    fun refreshOutput() {
        compositor?.output(surface.get(), true)
    }

    fun lastPresentedAt() = compositor?.lastPresentedAt ?: 0L

    fun streamProgress(now: Long): String {
        fun age(time: Long) = if (time == 0L) "never" else "${(now-time).coerceAtLeast(0)}ms"
        return "packet=${age(lastPacketAt)} access_unit=${age(lastAccessUnitAt)} decoded=${age(lastDecodedAt)} presented=${age(lastPresentedAt())} queue=${pending.size} awaiting_key=${awaitingKey.get()} surface=${surface.get()?.isValid==true}"
    }

    fun recoverOutput() {
        refreshOutput()
        recover("output recovery")
    }

    fun diagnosticSnapshot() = compositor?.diagnosticSnapshot()

    fun qualityOutputLimit(): Int = compositor?.outputLimit ?: 4096

    fun windowRenderer(): VideoCompositor? = compositor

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

    fun attach(next: Surface) {
        surface.set(next)
        // Dynamic streaming pauses baseline access units. Bind immediately rather than
        // waiting for decodeLoop's next baseline unit when switching native canvases.
        if (renderingActive.get()) compositor?.output(next)
    }

    fun detach() {
        surface.set(null)
        compositor?.output(null)
    }

    fun isHealthy(): Boolean =
        running.get() && receiveThread?.isAlive == true && decodeThread?.isAlive == true

    fun stop() {
        running.set(false)
        socket.close()
        receiveThread?.join(500)
        decodeThread?.join(500)
    }

    private fun receiveLoop() {
        val depacketizer = H264Depacketizer()
        val reorder = RtpReorder()
        val buffer = ByteArray(2048)
        val packet = java.net.DatagramPacket(buffer, buffer.size)
        var packets = 0
        var lastVideoActivity = System.nanoTime()
        var lastTimeoutLog = 0L
        try {
            socket.receiveBufferSize = 8 * 1024 * 1024
            socket.soTimeout = 20
        } catch (error: java.net.SocketException) {
            if (running.get()) Log.w(TAG, "Video socket unavailable during receiver startup", error)
            return
        }
        while (running.get()) {
            val ready =
                try {
                    packet.setLength(buffer.size)
                    socket.receive(packet)
                    lastPacketAt = android.os.SystemClock.elapsedRealtime()
                    lastVideoActivity = System.nanoTime()
                    packets += 1
                    if (packets == 1 || packets % 600 == 0) {
                        Log.i(
                            TAG,
                            "video packets=$packets last=${packet.length} surface=${surface.get() != null}",
                        )
                    }
                    reorder.push(buffer, packet.length, System.currentTimeMillis())
                } catch (_: java.net.SocketTimeoutException) {
                    reorder.flush(System.currentTimeMillis())
                } catch (_: java.net.SocketException) {
                    break
                }
            if (!renderingActive.get()) {
                lastVideoActivity = System.nanoTime()
                depacketizer.restart()
                reorder.consumeRestart()
                continue
            }
            val monotonicNow = System.nanoTime()
            if (monotonicNow - lastVideoActivity >= TimeUnit.SECONDS.toNanos(3)) {
                val elapsed = android.os.SystemClock.elapsedRealtime()
                if (elapsed - lastTimeoutLog >= 30_000L) {
                    Log.w(TAG, "video receive timeout ${streamProgress(elapsed)}")
                    lastTimeoutLog = elapsed
                }
                lastVideoActivity = monotonicNow
                depacketizer.restart()
                recover("video packets timed out")
            }
            if (reorder.consumeRestart()) {
                depacketizer.restart()
                recover("RTP source restarted")
            }
            for (copy in ready) {
                val accessUnit = depacketizer.push(copy, copy.size)
                if (depacketizer.consumeLoss()) recover("RTP packet loss")
                if (accessUnit == null) continue
                lastAccessUnitAt = android.os.SystemClock.elapsedRealtime()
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
                    continue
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

    private fun recover(reason: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val requestingKey = !awaitingKey.getAndSet(true)
        if (requestingKey || reason != lastRecoveryReason || now - lastRecoveryLogAt >= 5_000L) {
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

    private fun decodeLoop() {
        var codec: MediaCodec? = null
        var codecSurface: Surface? = null
        var configured: Pair<ByteArray, ByteArray>? = null
        var rendered = 0
        var sawKeyframe = false
        val byteDump = dumpFile != null
        val renderer =
            if (byteDump) null
            else
                runCatching { VideoCompositor(width, height) }
                    .onFailure {
                        Log.e(TAG, "Live video compositor unavailable; using direct decode", it)
                    }
                    .getOrNull()
        compositor = renderer
        renderer?.sharpen(sharpness.get())
        renderer?.detailDebug(detailDiagnostics.get())
        renderer?.overlay(aim.get())
        renderer?.presentation(presentation.get())
        renderer?.projection(projection.get())
        if (renderingActive.get()) renderer?.output(surface.get())
        var displayedSurface: Surface? = null
        while (running.get()) {
            if (!renderingActive.get()) {
                codec?.stop()
                codec?.release()
                codec = null
                codecSurface = null
                sawKeyframe = false
                if (displayedSurface != null) {
                    renderer?.output(null)
                    displayedSurface = null
                }
                // Transition methods clear the queue. Clearing it here could race
                // with a newly queued resume keyframe after the active flag changes.
                Thread.sleep(20)
                continue
            }
            val accessUnit =
                try {
                    pending.poll(2, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    null
                }
            if (accessUnit == null) {
                // Completed output must not wait for the next compressed frame.
                codec?.let { rendered += drain(it, rendered, byteDump) }
                continue
            }
            val display = surface.get()
            if (display !== displayedSurface) {
                renderer?.output(display)
                displayedSurface = display
            }
            val target = if (byteDump || display == null) null else renderer?.input ?: display
            val parameters = sps.get() to pps.get()
            if (
                codec != null &&
                    isKeyframe(accessUnit) &&
                    configured != null &&
                    (!configured!!.first.contentEquals(parameters.first) ||
                        !configured!!.second.contentEquals(parameters.second))
            ) {
                codec?.stop()
                codec?.release()
                codec = null
                codecSurface = null
                sawKeyframe = false
            }
            val surfaceReady = byteDump || target != null
            if (
                surfaceReady &&
                    parameters.first != null &&
                    parameters.second != null &&
                    (codec == null || (!byteDump && target != codecSurface))
            ) {
                codec?.stop()
                codec?.release()
                sawKeyframe = false
                codec = startCodec(target, parameters.first!!, parameters.second!!)
                configured = parameters.first!!.copyOf() to parameters.second!!.copyOf()
                codecSurface = target
                Log.i(TAG, "decoder ${if (codec == null) "failed" else "started"} ${width}x$height")
            }
            val active = codec
            if (active == null) {
                if (surfaceReady) onGap()
                continue
            }
            val keyframe = isKeyframe(accessUnit)
            if (keyframe) sawKeyframe = true
            if (!sawKeyframe) {
                onGap()
                continue
            }
            if (!queue(active, accessUnit, System.nanoTime() / 1000, keyframe, byteDump)) {
                sawKeyframe = false
                recover("decoder rejected access unit")
            }
            rendered += drain(active, rendered, byteDump)
        }
        codec?.stop()
        codec?.release()
        compositor = null
        renderer?.close()
    }

    private fun startCodec(target: Surface?, sps: ByteArray, pps: ByteArray): MediaCodec? {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        // This decoder ignores csd-1, so SPS and PPS both have to live in csd-0.
        // The access units stay Annex-B, matching the stream ffmpeg already decodes.
        format.setByteBuffer("csd-0", ByteBuffer.wrap(annexBParameterSets(sps, pps)))
        format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        return try {
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, target, null, 0)
            codec.start()
            codec
        } catch (err: Exception) {
            Log.e(TAG, "decoder configure failed", err)
            null
        }
    }

    private fun queue(
        codec: MediaCodec,
        accessUnit: ByteArray,
        ptsUs: Long,
        keyframe: Boolean,
        byteDump: Boolean,
    ): Boolean {
        try {
            // Never silently discard a reference picture while the codec is busy.
            var index = -1
            while (running.get() && index < 0) {
                index = codec.dequeueInputBuffer(10_000)
                if (index < 0) drain(codec, 0, byteDump)
            }
            if (index < 0) return false
            val input = codec.getInputBuffer(index)
            if (input == null || accessUnit.size > input.capacity()) {
                codec.queueInputBuffer(index, 0, 0, ptsUs, 0)
                Log.w(TAG, "access unit ${accessUnit.size} exceeds decoder input capacity")
                return false
            }
            input.clear()
            input.put(accessUnit)
            val flags = if (keyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            codec.queueInputBuffer(index, 0, accessUnit.size, ptsUs, flags)
            return true
        } catch (err: Exception) {
            Log.e(TAG, "queue failed", err)
            return false
        }
    }

    private fun drain(codec: MediaCodec, already: Int, byteDump: Boolean): Int {
        val info = MediaCodec.BufferInfo()
        var rendered = 0
        try {
            while (true) {
                val index = codec.dequeueOutputBuffer(info, 0)
                when {
                    index >= 0 -> {
                        // A Surface buffer reports a dummy size. A byte-buffer frame is the
                        // whole YUV picture, which is what the dump path checks.
                        val realFrame =
                            if (byteDump) info.size > width * height / 2 else info.size > 0
                        if (byteDump && realFrame) saveLuma(codec, index, info)
                        codec.releaseOutputBuffer(index, !byteDump && realFrame)
                        if (realFrame) {
                            onFrame()
                            rendered += 1
                            lastDecodedAt = android.os.SystemClock.elapsedRealtime()
                            val total = already + rendered
                            if (total == 1 || total % 30 == 0) {
                                Log.i(TAG, "rendered=$total bytes=${info.size}")
                            }
                        }
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                        Log.i(TAG, "decoder output ${codec.outputFormat}")
                    else -> return rendered
                }
            }
        } catch (err: Exception) {
            Log.e(TAG, "drain failed", err)
            return rendered
        }
    }

    private fun saveLuma(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
        val file = dumpFile ?: return
        if (file.length() > 0L) return
        val buffer = codec.getOutputBuffer(index) ?: return
        val stride =
            try {
                    codec.outputFormat.getInteger(MediaFormat.KEY_STRIDE)
                } catch (_: Exception) {
                    width
                }
                .coerceAtLeast(width)
        buffer.position(info.offset)
        val luma = ByteArray(width * height)
        var sum = 0L
        var sumSq = 0L
        for (row in 0 until height) {
            if (buffer.remaining() < stride) break
            for (col in 0 until width) {
                val sample = buffer.get().toInt() and 0xFF
                luma[row * width + col] = sample.toByte()
                sum += sample
                sumSq += sample * sample
            }
            val skip = stride - width
            if (skip > 0 && buffer.remaining() >= skip) buffer.position(buffer.position() + skip)
        }
        val count = (width * height).toDouble()
        val mean = sum / count
        val variance = sumSq / count - mean * mean
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { stream ->
            stream.write("P5\n$width $height\n255\n".toByteArray())
            stream.write(luma)
        }
        Log.i(
            TAG,
            "saved ${file.absolutePath} bytes=${file.length()} lumaVariance=${"%.1f".format(variance)}",
        )
    }
}
