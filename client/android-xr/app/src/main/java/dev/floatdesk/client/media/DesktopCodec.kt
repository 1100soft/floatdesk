package dev.floatdesk.client.media

import android.media.MediaCodec
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import dev.floatdesk.client.net.WindowCaptureRetry

/**
 * The hardware decoder of one desktop stream: when it is created, what it is fed, and what happens
 * when it fails. `MonitorDecoder` owns one and calls it only from its decode thread.
 *
 * A codec that throws is released at once. Another is built after a delay that grows from half a
 * second to five seconds while failures continue and starts over once a frame has been decoded, so
 * a codec that can never start does not spin. Decoding resumes only at a keyframe, so a failure
 * also asks for one through [recover] and keeps asking through [onGap] until the replacement has
 * started.
 */
internal class DesktopCodec(
    private val width: Int,
    private val height: Int,
    /** When present, frames are decoded into byte buffers and saved here instead of shown. */
    private val dump: LumaDump?,
    /** False once the stream is stopping, which ends the wait for a free input buffer. */
    private val running: () -> Boolean,
    /** Asks the host for a keyframe. Called often; the connection limits the request rate. */
    private val onGap: () -> Unit,
    private val onDecoded: () -> Unit,
    /** Drops queued access units and asks for a keyframe, logging the given reason. */
    private val recover: (String) -> Unit,
) {
    private var codec: MediaCodec? = null
    /** Output the current codec was configured with, or the one that the last attempt failed on. */
    private var codecOutput: Surface? = null
    /** SPS and PPS the current codec was configured with. */
    private var configured: Pair<ByteArray, ByteArray>? = null
    /** Whether the current codec has been given a keyframe, without which it cannot decode. */
    private var sawKeyframe = false
    private var framesDecoded = 0

    private val retry = WindowCaptureRetry()
    /** True from a codec failure until a replacement has started. */
    private var replacing = false
    /** Earliest time for the next attempt, in `elapsedRealtime` milliseconds. */
    private var replaceAt = 0L

    /**
     * Feeds one Annex-B access unit and releases any finished frames to [output]. The codec is
     * created here once an output and both parameter sets are known, and replaced when the output
     * changes or a keyframe arrives with different parameter sets.
     */
    fun decode(accessUnit: ByteArray, output: Surface?, sps: ByteArray?, pps: ByteArray?) {
        val outputReady = dump != null || output != null
        val keyframe = isKeyframe(accessUnit)
        val previous = configured
        if (
            codec != null &&
                keyframe &&
                previous != null &&
                (!previous.first.contentEquals(sps) || !previous.second.contentEquals(pps))
        )
            release()
        if (
            outputReady &&
                sps != null &&
                pps != null &&
                (codec == null || (dump == null && output !== codecOutput))
        ) {
            if (!replacementDue(output)) return
            start(output, sps, pps)
        }
        val active = codec
        if (active == null) {
            if (outputReady) onGap()
            return
        }
        if (keyframe) sawKeyframe = true
        if (!sawKeyframe) {
            onGap()
            return
        }
        try {
            if (!queue(active, accessUnit, keyframe)) {
                sawKeyframe = false
                recover("decoder rejected access unit")
            }
            drain(active)
        } catch (error: Exception) {
            fail("decoder failed while decoding", error)
        }
    }

    /**
     * Called while no access unit is waiting. Finished frames are shown without waiting for the
     * next access unit, and a failed codec keeps asking for the keyframe that will start its
     * replacement.
     */
    fun idle() {
        val active = codec
        if (active != null)
            try {
                drain(active)
            } catch (error: Exception) {
                fail("decoder failed while draining", error)
            }
        else if (replacing && SystemClock.elapsedRealtime() >= replaceAt) onGap()
    }

    /** Gives up the codec. The next keyframe passed to [decode] starts another one. */
    fun release() {
        codec?.stopAndRelease()
        codec = null
        codecOutput = null
        sawKeyframe = false
    }

    /** A failure on one output says nothing about another, so a changed output is tried at once. */
    private fun replacementDue(output: Surface?) =
        !replacing || output !== codecOutput || SystemClock.elapsedRealtime() >= replaceAt

    private fun start(output: Surface?, sps: ByteArray, pps: ByteArray) {
        release()
        try {
            codec = startAvcDecoder(avcFormat(width, height, annexBParameterSets(sps, pps)), output)
            configured = sps to pps
            codecOutput = output
            replacing = false
            Log.i(TAG, "decoder started ${width}x$height")
        } catch (error: Exception) {
            codecOutput = output
            fail("decoder failed to start ${width}x$height", error)
        }
    }

    private fun fail(reason: String, error: Exception) {
        val output = codecOutput
        val delayMs = retry.nextDelayMs()
        Log.e(TAG, "$reason; next attempt in ${delayMs}ms", error)
        release()
        codecOutput = output
        replacing = true
        replaceAt = SystemClock.elapsedRealtime() + delayMs
        recover(reason)
    }

    /**
     * Hands one access unit to [codec], waiting for a free input buffer because a skipped reference
     * picture would corrupt every frame after it. Returns false when the unit does not fit or the
     * stream is stopping. Throws when the codec has failed.
     */
    private fun queue(codec: MediaCodec, accessUnit: ByteArray, keyframe: Boolean): Boolean {
        val presentationTimeUs = System.nanoTime() / 1000
        var index = -1
        val deadline = SystemClock.elapsedRealtime() + InputDeadlineMs
        while (running() && index < 0) {
            index = codec.dequeueInputBuffer(InputWaitUs)
            if (index < 0) {
                drain(codec)
                check(!running() || SystemClock.elapsedRealtime() < deadline) {
                    "decoder input stalled"
                }
            }
        }
        if (index < 0) return false
        val input = codec.getInputBuffer(index)
        if (input == null || accessUnit.size > input.capacity()) {
            codec.queueInputBuffer(index, 0, 0, presentationTimeUs, 0)
            Log.w(TAG, "access unit ${accessUnit.size} exceeds decoder input capacity")
            return false
        }
        input.clear()
        input.put(accessUnit)
        val flags = if (keyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        codec.queueInputBuffer(index, 0, accessUnit.size, presentationTimeUs, flags)
        return true
    }

    /** Releases every finished frame without waiting. Throws when the codec has failed. */
    private fun drain(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index >= 0 -> {
                    // A frame decoded to a Surface reports a placeholder size. One decoded to a
                    // byte buffer reports the size of the whole picture.
                    val isFrame = dump?.isPicture(info.size) ?: (info.size > 0)
                    if (isFrame) dump?.save(codec, index, info)
                    codec.releaseOutputBuffer(index, dump == null && isFrame)
                    if (isFrame) countFrame(info.size)
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                    Log.i(TAG, "decoder output ${codec.outputFormat}")
                else -> return
            }
        }
    }

    private fun countFrame(bytes: Int) {
        retry.reset()
        onDecoded()
        framesDecoded += 1
        if (framesDecoded == 1 || framesDecoded % FramesPerLogLine == 0)
            Log.i(TAG, "rendered=$framesDecoded bytes=$bytes")
    }

    private companion object {
        const val TAG = "Floatdesk"
        /** Longest single wait for a free input buffer, in microseconds. */
        const val InputWaitUs = 10_000L
        /** Replace an unresponsive decoder after the same input deadline as a window decoder. */
        const val InputDeadlineMs = 500L
        const val FramesPerLogLine = 30
    }
}
