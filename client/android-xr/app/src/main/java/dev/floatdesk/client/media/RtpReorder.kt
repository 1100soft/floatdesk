package dev.floatdesk.client.media

/**
 * Wi-Fi delivers RTP a packet or two out of order. Treating that as a lost frame makes the decoder
 * drop everything until the next keyframe, which freezes the picture and the pointer with it.
 *
 * A missing packet is waited for until 60 ms have passed or 256 packets are held. Sequence numbers
 * are 16 bits and wrap around. All times are in milliseconds of one clock.
 */
internal class RtpReorder {
    private val held = HashMap<Int, ByteArray>()
    private var nextSeq = -1
    private var holeSince = 0L
    private var source: Int? = null
    private val retiredSources = linkedSetOf<Int>()
    private var lastPacketMs = 0L
    private var restarted = false
    private var lastRepairMs = 0L

    /** Whether the host started a new stream since the last call. */
    fun consumeRestart(): Boolean = restarted.also { restarted = false }

    /** Take one packet, and return those that are now in order. */
    fun push(packet: ByteArray, length: Int, nowMs: Long): List<ByteArray> {
        if (length < 12) return emptyList()
        val seq = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        val ssrc =
            (8..11).fold(0) { value, index -> (value shl 8) or (packet[index].toInt() and 0xFF) }
        if (ssrc in retiredSources) return emptyList()
        val behindAfterIdle =
            nextSeq >= 0 && ((seq - nextSeq) and 0xFFFF) > 0x8000 && nowMs - lastPacketMs >= 1000
        if (source != ssrc || behindAfterIdle) {
            if (source != null) {
                restarted = true
                if (source != ssrc) {
                    retiredSources.add(source!!)
                    if (retiredSources.size > 4) retiredSources.remove(retiredSources.first())
                }
            }
            source = ssrc
            held.clear()
            nextSeq = seq
            holeSince = 0L
        }
        lastPacketMs = nowMs
        if (nextSeq < 0) nextSeq = seq
        val ahead = (seq - nextSeq) and 0xFFFF
        if (ahead > 0x8000) return flush(nowMs)
        if (ahead > 256) {
            held.clear()
            nextSeq = seq
            holeSince = 0L
        }
        held[seq] = packet.copyOf(length)
        return flush(nowMs)
    }

    /** Whether no packet has come for so long that the end of an access unit is lost. */
    fun expiredTail(nowMs: Long) = held.isEmpty() && nextSeq >= 0 && nowMs - lastPacketMs > 200

    /** The stream and number of a packet to ask for again, at most once in 8 ms. */
    fun repair(nowMs: Long, incomplete: Boolean): Pair<Int, Int>? {
        val id = source ?: return null
        if (nextSeq < 0 || nowMs - lastRepairMs < 8) return null
        val gap = held.isNotEmpty() && !held.containsKey(nextSeq)
        val tail = incomplete && held.isEmpty() && nowMs - lastPacketMs in 20..180
        if (!gap && !tail) return null
        lastRepairMs = nowMs
        return id to nextSeq
    }

    /** Return what is in order now, giving up a missing packet that is overdue. */
    fun flush(nowMs: Long): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        while (true) {
            val ready = held.remove(nextSeq)
            if (ready != null) {
                out.add(ready)
                nextSeq = (nextSeq + 1) and 0xFFFF
                holeSince = 0L
                continue
            }
            if (held.isEmpty() || nextSeq < 0) break
            if (holeSince == 0L) holeSince = nowMs
            if (nowMs - holeSince < 60 && held.size < 256) break
            nextSeq = (nextSeq + 1) and 0xFFFF
            holeSince = nowMs
        }
        return out
    }
}
