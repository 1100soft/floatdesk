package dev.floatdesk.client.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

/**
 * Plays the desktop's sound while the connection is open, the wearer wants it and the app is in
 * use.
 *
 * It shares nothing with the video, so neither can stop the other. The host sends sound only while
 * [requestedPort] names a port, which each hello repeats. The functions may be called on any
 * thread.
 */
internal class AudioPlayer(private val port: Int) {
    private var open = false
    /** Off until the saved setting is known. */
    private var enabled = false
    private var active = true
    @Volatile private var playback: Playback? = null

    /** Where the host should send sound now, or 0. */
    val requestedPort
        get() = if (playback == null) 0 else port

    @Synchronized
    fun setOpen(value: Boolean) {
        open = value
        update()
    }

    @Synchronized
    fun setEnabled(value: Boolean) {
        enabled = value
        update()
    }

    @Synchronized
    fun setActive(value: Boolean) {
        active = value
        update()
    }

    private fun update() {
        val wanted = open && enabled && active
        if (!wanted) {
            playback?.close()
            playback = null
        } else if (playback == null) {
            playback =
                try {
                    // Set here, because close() may come before the thread runs at all.
                    val socket = DatagramSocket(port).apply { soTimeout = PollMs }
                    Playback(socket).also { it.start() }
                } catch (error: IOException) {
                    Log.w("Floatdesk", "Desktop audio port unavailable", error)
                    null
                }
        }
    }

    /** One thread that receives, decodes and plays until [close], which frees the port at once. */
    private class Playback(private val socket: DatagramSocket) {
        private val packet = DatagramPacket(ByteArray(MaxPacketBytes), MaxPacketBytes)
        private val jitter = AudioJitterBuffer()

        fun start() = Thread({ run() }, "floatdesk-audio").start()

        fun close() = socket.close()

        private fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            var reported = false
            while (!socket.isClosed) {
                try {
                    OpusDecoder().use { decoder -> Output().use { play(decoder, it) } }
                } catch (error: Exception) {
                    if (socket.isClosed) return
                    // The system may take the codec or the output away. Later ones can work again.
                    if (!reported) Log.w("Floatdesk", "Desktop audio interrupted", error)
                    reported = true
                    SystemClock.sleep(RetryMs)
                }
            }
        }

        private fun play(decoder: OpusDecoder, output: Output) {
            var progressAt = SystemClock.elapsedRealtime()
            while (true) {
                receive()
                val before = decoder.pending
                decoder.drain(output::write)
                val now = SystemClock.elapsedRealtime()
                if (before == 0 || decoder.pending < before) progressAt = now
                if (now - progressAt > StallMs) throw IOException("Opus decoder stalled")
                while (decoder.ready()) {
                    val queuedMs = output.queuedMs() + decoder.pending * AudioJitterBuffer.PacketMs
                    if (queuedMs >= QueueMs) break
                    decoder.submit(jitter.take(queuedMs) ?: break)
                }
            }
        }

        /** Wait briefly for a packet. The rest of the loop has to run without one, too. */
        private fun receive() {
            packet.length = MaxPacketBytes
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                return
            }
            jitter.push(packet.data, packet.length)
        }
    }

    /** The speaker, and how much it still has to play. */
    private class Output : AutoCloseable {
        private val track: AudioTrack
        /** Samples per channel. It wraps around like the position of the track. */
        private var written = 0

        init {
            val format =
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OpusDecoder.RateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            val attributes =
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
                    .build()
            val smallest =
                AudioTrack.getMinBufferSize(
                    OpusDecoder.RateHz,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
            track =
                AudioTrack.Builder()
                    .setAudioFormat(format)
                    .setAudioAttributes(attributes)
                    .setBufferSizeInBytes(maxOf(smallest, 2 * QueueMs * SamplesPerMs * SampleBytes))
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build()
            try {
                // By default a track waits until its buffer is full, which never happens here.
                track.startThresholdInFrames = AudioJitterBuffer.PacketMs * SamplesPerMs
                track.play()
            } catch (error: RuntimeException) {
                track.release()
                throw error
            }
        }

        fun queuedMs(): Int = maxOf(written - track.playbackHeadPosition, 0) / SamplesPerMs

        fun write(samples: ByteBuffer) {
            val size = samples.remaining()
            val result = track.write(samples, size, AudioTrack.WRITE_BLOCKING)
            if (result < 0) throw IOException("audio output failed: $result")
            written += result / SampleBytes
        }

        override fun close() = track.release()
    }

    private companion object {
        const val MaxPacketBytes = 1500
        const val PollMs = 5
        /** Decoded sound to keep ready. The rest of the reserve waits in the jitter buffer. */
        const val QueueMs = 40
        const val StallMs = 1000L
        const val RetryMs = 2000L
        const val SamplesPerMs = OpusDecoder.RateHz / 1000
        /** One 16-bit sample for each of the two channels. */
        const val SampleBytes = 4
    }
}
