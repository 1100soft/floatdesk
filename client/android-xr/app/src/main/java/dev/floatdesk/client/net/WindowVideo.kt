package dev.floatdesk.client.net

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import dev.floatdesk.client.media.VideoCompositor
import dev.floatdesk.client.media.avcFormat
import dev.floatdesk.client.media.isKeyframe
import dev.floatdesk.client.media.nalType
import dev.floatdesk.client.media.splitAnnexB
import dev.floatdesk.client.media.startAvcDecoder
import dev.floatdesk.client.media.stopAndRelease
import dev.floatdesk.client.surface.RenderPolicy
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import org.json.JSONObject

/**
 * An extra place where a window capture is drawn, with callbacks that tell its owner where the
 * captured window lies on the desktop. All callbacks except [clear] run on the compositor's or the
 * stream's thread; the `Long` is the frame's presentation time in microseconds.
 */
internal data class WindowDestination(
    val surface: Surface,
    /** Where the captured source lies on the desktop. */
    val frame: (Long, WindowPatch) -> Unit,
    val clear: () -> Unit,
    /** Size of the encoded frames in pixels. */
    val size: (Int, Int) -> Unit = { _, _ -> },
    /** Areas covered by other windows: left, top, right, bottom in normalized coordinates each. */
    val mask: (Long, FloatArray) -> Unit = { _, _ -> },
)

/**
 * The stream of one window: a TCP connection on which the client asks for one frame at a time, and
 * the decoder that turns the answers into pictures on [destination].
 *
 * `WindowCapturePool` creates one per captured window. Everything happens on the thread this class
 * starts. Any error ends the stream and is reported once through [failed]; there is no retry here,
 * because the panes that show the window decide when to try again. The host answers a request with
 * a length-prefixed JSON header and, unless the window is paused or unchanged, one access unit.
 */
internal class WindowVideo
@JvmOverloads
constructor(
    private val host: InetSocketAddress,
    private val session: Long,
    private val id: Long,
    /** The most frames per second, asked before each frame. */
    private val fps: () -> Int,
    video: VideoCompositor,
    /** Called on the stream's thread with a message for the user. Not called after [stop]. */
    private val failed: (String) -> Unit,
    private val destination: Surface = video.input,
    /** Called just before a frame enters the decoder, with its presentation time and header. */
    private val beforeFrame: ((Long, JSONObject) -> Unit)? = null,
    private val rootCapture: Boolean = false,
) : AutoCloseable {
    @Volatile private var active = true
    @Volatile private var running = true
    @Volatile private var socket: Socket? = null

    /** The host keeps to this size if it can, because another one replaces [destination]. */
    private val frameSize = video.width to video.height

    // Used only on the stream's thread.
    private var codec: MediaCodec? = null
    private var codecSize = 0 to 0

    private val thread = Thread({ run() }, "floatdesk-window-video").also { it.start() }

    /** While inactive the host keeps the connection but sends no frames. */
    fun setActive(value: Boolean) {
        active = value
    }

    /** Ends the stream without waiting for its thread. */
    fun stop() {
        running = false
        runCatching { socket?.close() }
    }

    /** Ends the stream and waits up to 1.5 seconds until its decoder no longer draws. */
    override fun close() {
        stop()
        if (Thread.currentThread() !== thread) thread.join(1500)
    }

    private fun run() {
        try {
            Socket().use { connection ->
                socket = connection
                connection.connect(host, 1000)
                connection.soTimeout = 2000
                connection.tcpNoDelay = true
                val input = DataInputStream(connection.getInputStream())
                val output = DataOutputStream(connection.getOutputStream())
                while (running) {
                    if (!active) Thread.sleep(250)
                    requestFrame(output)
                    receiveFrame(input)
                }
            }
        } catch (e: Exception) {
            if (running) {
                Log.w("Floatdesk", "Window stream failed", e)
                failed(e.message?.takeIf { it.isNotBlank() } ?: "Window magnification stopped")
            }
        } finally {
            socket = null
            codec?.stopAndRelease()
        }
    }

    private fun requestFrame(output: DataOutputStream) {
        val request =
            JSONObject()
                .put("sessionId", session)
                .put("windowId", id)
                .put("fps", fps())
                .put("maxDimension", RenderPolicy.WindowDimension)
                .put("maxPixels", RenderPolicy.WindowPixels)
                .put("padded", true)
                .put("frameWidth", frameSize.first)
                .put("frameHeight", frameSize.second)
                .put("rootCapture", rootCapture)
                .put("skipIdentical", true)
                .put("paused", !active)
                .toString()
                .toByteArray()
        output.writeInt(request.size)
        output.write(request)
        output.flush()
    }

    private fun receiveFrame(input: DataInputStream) {
        val headerBytes = input.readInt()
        require(headerBytes in 1..MaxHeaderBytes)
        val header = ByteArray(headerBytes)
        input.readFully(header)
        val meta = JSONObject(String(header))
        require(meta.getLong("windowId") == id)
        if (meta.optString("type") in setOf("window-paused-v1", "window-unchanged-v1")) {
            codec?.let { drain(it) }
            return
        }
        val width = meta.getInt("width")
        val height = meta.getInt("height")
        require(WindowCaptureFormat.valid(width, height))
        val length = meta.getInt("bytes")
        require(length in 1..MaxFrameBytes)
        val accessUnit = ByteArray(length)
        input.readFully(accessUnit)
        val decoder =
            codec?.takeIf { codecSize == width to height }
                ?: replaceDecoder(width, height, accessUnit)
        decode(decoder, accessUnit, meta)
    }

    /** Starts a decoder for a new frame size, which the host always begins with a keyframe. */
    private fun replaceDecoder(width: Int, height: Int, accessUnit: ByteArray): MediaCodec {
        codec?.stopAndRelease()
        codec = null
        val parameterSets = ByteArrayOutputStream()
        splitAnnexB(accessUnit)
            .filter { nalType(it) in 7..8 }
            .forEach {
                parameterSets.write(byteArrayOf(0, 0, 0, 1))
                parameterSets.write(it)
            }
        require(parameterSets.size() > 0)
        val format = avcFormat(width, height, parameterSets.toByteArray())
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MaxFrameBytes)
        return startAvcDecoder(format, destination).also {
            codec = it
            codecSize = width to height
        }
    }

    private fun decode(codec: MediaCodec, accessUnit: ByteArray, meta: JSONObject) {
        drain(codec)
        var slot = codec.dequeueInputBuffer(InputWaitUs)
        val deadline = SystemClock.uptimeMillis() + InputDeadlineMs
        while (slot < 0 && running && SystemClock.uptimeMillis() < deadline) {
            drain(codec)
            slot = codec.dequeueInputBuffer(InputWaitUs)
        }
        check(slot >= 0)
        val buffer = codec.getInputBuffer(slot)!!
        require(buffer.capacity() >= accessUnit.size)
        buffer.clear()
        buffer.put(accessUnit)
        val presentationTimeUs = System.nanoTime() / 1000
        beforeFrame?.invoke(presentationTimeUs, meta)
        codec.queueInputBuffer(
            slot,
            0,
            accessUnit.size,
            presentationTimeUs,
            if (isKeyframe(accessUnit)) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0,
        )
        drain(codec)
    }

    /** Releases finished frames without waiting. They are drawn only while the stream is active. */
    private fun drain(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index < 0) return
            codec.releaseOutputBuffer(index, active)
        }
    }

    private companion object {
        const val MaxHeaderBytes = 64 * 1024
        const val MaxFrameBytes = 8 * 1024 * 1024
        /** Longest single wait for a free input buffer, in microseconds. */
        const val InputWaitUs = 10_000L
        /** A decoder that takes no input for this long is treated as failed. */
        const val InputDeadlineMs = 500L
    }
}
