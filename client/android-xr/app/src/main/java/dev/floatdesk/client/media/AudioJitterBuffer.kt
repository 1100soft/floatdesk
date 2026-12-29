package dev.floatdesk.client.media

import java.nio.ByteBuffer
import java.util.TreeMap
import kotlin.math.abs

/**
 * Puts the packets of desktop sound in order and hides their uneven arrival.
 *
 * Playback starts with a small reserve of [ReservePackets]. A reserve that has run out is built up
 * again, and one that has grown, after a stall or because the clocks of the two computers differ,
 * is cut back, so that sound never falls far behind the picture. The caller plays and therefore
 * keeps the time. Each packet is 20 ms of Opus, as `crates/protocol/src/audio.rs` sends it.
 */
internal class AudioJitterBuffer {
    /** Payloads by sequence number, continued beyond its 16 bits. */
    private val held = TreeMap<Int, ByteArray>()
    private var source: Int? = null
    private var newest = 0
    private var next = 0
    private var filling = true

    fun push(packet: ByteArray, length: Int) {
        if (length <= HeaderBytes) return
        if (packet[0].toInt() and 0xC0 != 0x80 || packet[1].toInt() and 0x7F != PayloadType) return
        val header = ByteBuffer.wrap(packet)
        val sequence = header.getShort(2)
        val ssrc = header.getInt(8)
        var at = newest + (sequence - newest).toShort()
        if (source != ssrc || abs(at - newest) > RestartGap) {
            source = ssrc
            held.clear()
            at = sequence.toInt() and 0xFFFF
            newest = at
            next = at
            filling = true
        }
        if (at < next) return // Its turn has passed.
        newest = maxOf(newest, at)
        held[at] = packet.copyOfRange(HeaderBytes, length)
        if (newest - next >= MaxPackets) skipToReserve()
    }

    /**
     * The next packet to decode while [queuedMs] of sound still wait to be heard, or null to ask
     * again later. A lost packet is replaced by silence of the same length.
     */
    fun take(queuedMs: Int): ByteArray? {
        if (held.isEmpty()) {
            if (queuedMs <= 0) filling = true
            return null
        }
        if (filling) {
            if (newest - held.firstKey() + 1 < ReservePackets) return null
            next = held.firstKey()
            skipToReserve()
            filling = false
        }
        val packet = held.remove(next)
        // A late packet may still come while there is something to play.
        if (packet == null && queuedMs > LateMs) return null
        next++
        return packet ?: Silence
    }

    private fun skipToReserve() {
        next = maxOf(next, newest - ReservePackets + 1)
        held.headMap(next).clear()
    }

    companion object {
        const val PacketMs = 20
        /** 80 ms, which covers the delays that are usual on Wi-Fi. */
        const val ReservePackets = 4
        private const val HeaderBytes = 12
        private const val PayloadType = 111
        /** 200 ms. More sound than this is late and not a reserve. */
        private const val MaxPackets = 10
        /** Two seconds. A larger step in the numbers is another stream. */
        private const val RestartGap = 100
        /** Enough time to decode the replacement. */
        private const val LateMs = 10

        /** An empty stereo packet. The decoder fades into it, where missing samples would click. */
        val Silence = byteArrayOf(0xFC.toByte(), 0xFF.toByte(), 0xFE.toByte())
    }
}
