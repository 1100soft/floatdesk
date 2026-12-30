package dev.floatdesk.client.media

import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes the 20 ms Opus packets of desktop sound to 16-bit stereo at 48 kHz, on one thread. Errors
 * of the codec are thrown as [IllegalStateException].
 */
internal class OpusDecoder : AutoCloseable {
    private val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private var freeInput = -1
    private var submitted = 0L
    private var finished = 0L

    init {
        try {
            codec.configure(format(), null, null, 0)
            codec.start()
        } catch (error: RuntimeException) {
            codec.release()
            throw error
        }
    }

    /** Packets that were submitted and have not come out yet. */
    val pending
        get() = (submitted - finished).toInt()

    /** Whether [submit] may be called now. */
    fun ready(): Boolean {
        if (freeInput < 0) freeInput = codec.dequeueInputBuffer(0)
        return freeInput >= 0
    }

    fun submit(packet: ByteArray) {
        check(freeInput >= 0) { "no free input buffer" }
        val input = checkNotNull(codec.getInputBuffer(freeInput))
        input.clear()
        input.put(packet)
        // The time only numbers the packets, so that one without output cannot distort the count.
        codec.queueInputBuffer(freeInput, 0, packet.size, submitted * PacketUs, 0)
        freeInput = -1
        submitted++
    }

    /** Pass everything that is decoded to [play]. The buffer is only valid during the call. */
    fun drain(play: (ByteBuffer) -> Unit) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (index < 0) return
            finished = maxOf(finished, (info.presentationTimeUs + PacketUs / 2) / PacketUs + 1)
            val samples = checkNotNull(codec.getOutputBuffer(index))
            samples.position(info.offset).limit(info.offset + info.size)
            if (samples.hasRemaining()) play(samples)
            codec.releaseOutputBuffer(index, false)
        }
    }

    override fun close() = codec.release()

    companion object {
        const val RateHz = 48_000
        private const val PacketUs = AudioJitterBuffer.PacketMs * 1000L
        /** Samples that an Opus encoder puts before the sound. */
        private const val LeadSamples = 312
        /** What a decoder needs after a seek. Android asks for it although nothing seeks here. */
        private const val PrerollNanos = 80_000_000L

        private fun format(): MediaFormat {
            val head =
                ByteBuffer.allocate(19)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .put("OpusHead".toByteArray(Charsets.US_ASCII))
                    .put(1) // Version
                    .put(2) // Channels
                    .putShort(LeadSamples.toShort())
                    .putInt(RateHz)
                    .putShort(0) // Gain
                    .put(0) // Channel order
            head.flip()
            return MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RateHz, 2).apply {
                // Without all three, the decoder takes the first packets of sound for them.
                setByteBuffer("csd-0", head)
                setByteBuffer("csd-1", nanos(LeadSamples * 1_000_000_000L / RateHz))
                setByteBuffer("csd-2", nanos(PrerollNanos))
            }
        }

        private fun nanos(value: Long): ByteBuffer =
            ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value).apply { flip() }
    }
}
