#!/usr/bin/env python3
"""Fail the video codecs in every stage and check that they are released and replaced."""

from pathlib import Path
import tempfile

from kotlin_harness import android_json, production, run_check

platform = """
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

internal object Log {
    fun i(tag: String, message: String) = 0
    fun w(tag: String, message: String, error: Throwable? = null) = 0
    fun e(tag: String, message: String, error: Throwable? = null) = 0
}
internal object SystemClock {
    val skipped = AtomicLong()
    fun elapsedRealtime() = System.nanoTime() / 1_000_000 + skipped.get()
    fun uptimeMillis() = elapsedRealtime()
}
internal class Surface { val isValid = true }
internal class WindowPatch
internal class ViewProjection
internal class VideoAim
internal class ScreenPresentation
internal class DetailDiagnostics
internal object RenderPolicy { val WindowFps = 30; val WindowDimension = 2048; val WindowPixels = 4_000_000L; val CanvasDimension = 2048; val CanvasPixels = 4_000_000L }
internal class VideoCompositor(val width: Int, val height: Int) {
    val outputPixels = 0 to 0
    val input = Surface()
    val lastPresentedAt = 0L
    val outputLimit = 4096
    fun output(surface: Surface?, force: Boolean = false) {}
    fun sharpen(value: Float) {}
    fun projection(value: ViewProjection?) {}
    fun presentation(value: ScreenPresentation) {}
    fun overlay(value: VideoAim) {}
    fun detailDebug(value: DetailDiagnostics) {}
    fun diagnosticSnapshot(): Any? = null
    fun close() { closed.incrementAndGet() }
    companion object { val closed = AtomicInteger() }
}
internal class MediaFormat {
    private val numbers = mutableMapOf<String, Int>()
    fun setByteBuffer(key: String, value: ByteBuffer) {}
    fun setInteger(key: String, value: Int) { numbers[key] = value }
    fun getInteger(key: String) = numbers.getValue(key)
    companion object {
        const val MIMETYPE_VIDEO_AVC = "video/avc"
        const val KEY_LOW_LATENCY = "low-latency"
        const val KEY_MAX_INPUT_SIZE = "max-input-size"
        const val KEY_STRIDE = "stride"
        fun createVideoFormat(mime: String, width: Int, height: Int) = MediaFormat()
    }
}
internal enum class Stage { CONFIGURE, START, INPUT, OUTPUT, STOP, INPUT_STALL }
/** Shows one picture for each access unit, and throws in the stages that it was created to fail in. */
internal class MediaCodec(private val failing: Set<Stage>) {
    class BufferInfo { var size = 0; var offset = 0 }
    private var finished = 0
    val outputFormat = MediaFormat()
    @Volatile var released = 0
    @Volatile var shown = 0
    var output: Surface? = null
    private fun enter(stage: Stage) {
        check(released == 0) { "$stage on a released codec" }
        if (stage in failing) throw IllegalStateException("$stage failed")
    }
    fun configure(format: MediaFormat, surface: Surface?, crypto: Any?, flags: Int) {
        enter(Stage.CONFIGURE)
        output = surface
    }
    fun start() = enter(Stage.START)
    fun stop() = enter(Stage.STOP)
    fun release() { released++ }
    var inputAttempts = 0
    fun dequeueInputBuffer(timeoutUs: Long): Int {
        enter(Stage.INPUT)
        inputAttempts++
        if (Stage.INPUT_STALL in failing) {
            check(inputAttempts < 100) { "test guard: stalled decoder did not time out" }
            SystemClock.skipped.addAndGet(timeoutUs / 1000)
            return -1
        }
        return 0
    }
    fun getInputBuffer(index: Int): ByteBuffer = ByteBuffer.allocate(64)
    fun getOutputBuffer(index: Int): ByteBuffer? = null
    fun queueInputBuffer(index: Int, offset: Int, size: Int, time: Long, flags: Int) { if (size > 0) finished++ }
    fun dequeueOutputBuffer(info: BufferInfo, timeoutUs: Long): Int {
        enter(Stage.OUTPUT)
        if (finished == 0) return -1
        finished--
        info.size = 1
        return 0
    }
    fun releaseOutputBuffer(index: Int, render: Boolean) { if (render) shown++ }
    companion object {
        const val BUFFER_FLAG_KEY_FRAME = 1
        const val INFO_OUTPUT_FORMAT_CHANGED = -2
        val created = CopyOnWriteArrayList<MediaCodec>()
        /** The stages in which each new codec fails, given how many there were before it. */
        @Volatile var failures: (Int) -> Set<Stage> = { emptySet() }
        fun createDecoderByType(type: String) = MediaCodec(failures(created.size)).also { created += it }
        fun reset(next: (Int) -> Set<Stage>) { created.clear(); failures = next }
    }
}
"""

checks = """
private val spsNal = byteArrayOf(0x67, 1)
private val ppsNal = byteArrayOf(0x68, 1)
private val keyNal = byteArrayOf(0x65, 1)
private fun annexB(vararg nals: ByteArray) = nals.fold(ByteArray(0)) { all, nal -> all + byteArrayOf(0, 0, 0, 1) + nal }
private val keyframe = annexB(spsNal, ppsNal, keyNal)
private val delta = annexB(byteArrayOf(0x41, 1))

private fun waitFor(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000L
    while (!condition()) {
        check(System.nanoTime() < deadline) { "timed out: $what" }
        Thread.sleep(2)
    }
}
private fun checkReleased(stage: Any) {
    for (codec in MediaCodec.created) check(codec.released == 1) { "$stage: released ${codec.released} times" }
}

private class Bench {
    val asked = AtomicInteger()
    val reasons = mutableListOf<String>()
    var decoded = 0
    val output = Surface()
    val codec = DesktopCodec(1280, 720, null, { true }, { asked.incrementAndGet() }, { decoded++ }, { reasons += it })
    fun feed(unit: ByteArray, to: Surface? = output) = codec.decode(unit, to, spsNal, ppsNal)
    fun skip(ms: Long) { SystemClock.skipped.addAndGet(ms) }
}

/** Every failing stage gives up the codec once, asks for a keyframe and starts another after a delay. */
private fun checkReplacement() {
    for (stage in Stage.entries - Stage.STOP) {
        // Stopping a failed codec throws as well, which must not prevent its release.
        MediaCodec.reset { if (it == 0) setOf(stage, Stage.STOP) else emptySet() }
        val bench = Bench()
        bench.feed(keyframe)
        check(MediaCodec.created.size == 1 && bench.reasons.size == 1) { "$stage: ${bench.reasons}" }
        checkReleased(stage)
        if (stage == Stage.INPUT_STALL) check(MediaCodec.created.single().inputAttempts <= 51)
        bench.skip(300)
        bench.feed(keyframe)
        val asked = bench.asked.get()
        bench.codec.idle()
        check(MediaCodec.created.size == 1 && bench.asked.get() == asked) { "$stage: no delay" }
        bench.skip(300)
        // An idle desktop sends nothing, so the codec has to ask for the keyframe that it needs.
        bench.codec.idle()
        check(bench.asked.get() == asked + 1) { "$stage: does not ask for a keyframe" }
        bench.feed(keyframe)
        check(MediaCodec.created.size == 2 && bench.decoded == 1) { "$stage: not replaced" }
        bench.codec.release()
        checkReleased(stage)
    }
}

private fun checkBackoff() {
    MediaCodec.reset { setOf(Stage.START) }
    val bench = Bench()
    bench.feed(keyframe)
    for ((attempt, delay) in listOf(500L, 1000L, 2000L, 4000L, 5000L, 5000L).withIndex()) {
        bench.skip(delay - 200)
        bench.feed(keyframe)
        check(MediaCodec.created.size == attempt + 1) { "attempt ${attempt + 2} before $delay ms" }
        bench.skip(250)
        bench.feed(keyframe)
        check(MediaCodec.created.size == attempt + 2) { "no attempt ${attempt + 2} after $delay ms" }
    }
    // A failure on one output says nothing about another.
    bench.feed(keyframe, Surface())
    check(MediaCodec.created.size == 8)
    // A decoded picture ends the backoff.
    MediaCodec.reset { if (it == 1) setOf(Stage.INPUT) else emptySet() }
    bench.skip(6000)
    bench.feed(keyframe)
    check(bench.decoded == 1)
    bench.feed(keyframe, Surface())
    bench.skip(550)
    bench.feed(keyframe)
    check(MediaCodec.created.size == 3) { "backoff survived a decoded picture" }
    check(MediaCodec.created.map { it.released } == listOf(1, 1, 0))
}


/** A picture that does not fit is a problem of the stream and not of the codec. */
private fun checkOversized() {
    MediaCodec.reset { emptySet() }
    val bench = Bench()
    bench.feed(keyframe)
    bench.feed(delta + ByteArray(100))
    check(bench.reasons == listOf("decoder rejected access unit") && bench.decoded == 1)
    bench.feed(delta)
    check(bench.decoded == 1) { "decoded without the reference picture" }
    bench.feed(keyframe)
    check(MediaCodec.created.size == 1 && bench.decoded == 2)
}

/** The whole desktop path over loopback, with a host that answers keyframe requests. */
private fun checkDesktopStream() {
    MediaCodec.reset { if (it == 0) setOf(Stage.INPUT, Stage.STOP) else emptySet() }
    val closed = VideoCompositor.closed.get()
    val loopback = InetAddress.getLoopbackAddress()
    val socket = DatagramSocket(0, loopback)
    val requests = AtomicInteger()
    val decoder = MonitorDecoder(socket, 1280, 720, onGap = { requests.incrementAndGet() })
    decoder.attach(Surface())
    var sequence = 0
    DatagramSocket(0, loopback).use { host ->
        fun send(marker: Boolean, nal: ByteArray) {
            val packet = ByteArray(12) + nal
            packet[0] = 0x80.toByte()
            packet[1] = (if (marker) 0xe0 else 0x60).toByte()
            packet[2] = (sequence shr 8).toByte()
            packet[3] = sequence.toByte()
            sequence++
            host.send(DatagramPacket(packet, packet.size, loopback, socket.localPort))
        }
        fun sendKeyframe() { send(false, spsNal); send(false, ppsNal); send(true, keyNal) }
        decoder.start()
        sendKeyframe()
        waitFor("the first codec to fail") { MediaCodec.created.firstOrNull()?.released == 1 && requests.get() > 0 }
        val before = requests.get()
        SystemClock.skipped.addAndGet(600)
        waitFor("a keyframe request") { requests.get() > before }
        sendKeyframe()
        waitFor("a picture from the second codec") { MediaCodec.created.getOrNull(1)?.shown == 1 }
        check(decoder.isHealthy())
        decoder.setRenderingActive(false)
        waitFor("the hidden stream to release its codec") { MediaCodec.created[1].released == 1 }
    }
    decoder.stop()
    waitFor("the compositor to close") { VideoCompositor.closed.get() == closed + 1 }
    checkReleased("desktop stream")
}

/** A window stream ends at the first failure. It reports it once and leaves no codec behind. */
private fun checkWindowStream() {
    for (stage in Stage.entries) {
        MediaCodec.reset { setOf(stage) }
        val messages = CopyOnWriteArrayList<String>()
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val address = InetSocketAddress(server.inetAddress, server.localPort)
            val video = WindowVideo(address, 1, 7, { 30 }, VideoCompositor(640, 480), { messages += it })
            server.accept().use { host ->
                val input = DataInputStream(host.getInputStream())
                val output = DataOutputStream(host.getOutputStream())
                val request = ByteArray(input.readInt()).also(input::readFully)
                val asked = JSONObject(String(request))
                check(asked.getLong("windowId") == 7L)
                check(asked.getInt("frameWidth") == 640 && asked.getInt("frameHeight") == 480) { "the host cannot keep the size" }
                val header = JSONObject().put("windowId", 7).put("width", 640).put("height", 480)
                    .put("bytes", keyframe.size).toString().toByteArray()
                output.writeInt(header.size)
                output.write(header)
                output.write(keyframe)
                output.flush()
                if (stage == Stage.STOP) {
                    // Nothing has failed, so the stream asks for the next frame. Closing it stops the codec.
                    input.readInt()
                    check(MediaCodec.created.single().shown == 1)
                    video.close() // Before the host closes: a lost connection would be reported.
                } else waitFor("$stage to be reported") { messages.isNotEmpty() }
            }
            video.close()
        }
        checkReleased(stage)
        check(messages.size == if (stage == Stage.STOP) 0 else 1) { "$stage: $messages" }
    }
}

fun main() {
    checkReplacement()
    checkBackoff()
    checkOversized()
    checkDesktopStream()
    checkWindowStream()
    println("Passed: codecs that fail in any stage are released once and replaced with a bounded delay")
}
"""

code = (
    production(
        "MonitorDecoder.kt",
        "DesktopCodec.kt",
        "AvcCodec.kt",
        "LumaDump.kt",
        "H264Depacketizer.kt",
        "RtpReorder.kt",
        "AnnexB.kt",
        "WindowCaptureRetry.kt",
        "WindowVideo.kt",
        "WindowCaptureFormat.kt",
    )
    + platform
    + checks
)
with tempfile.TemporaryDirectory(prefix="floatdesk-android-json-") as directory:
    run_check(
        "DecoderRecoveryCheck",
        code,
        classpath=(str(android_json(Path(directory))),),
    )
