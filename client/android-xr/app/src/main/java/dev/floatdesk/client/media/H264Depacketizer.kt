package dev.floatdesk.client.media

internal class H264Depacketizer {
    private var expectedSeq: Int? = null
    private val nals = ArrayList<ByteArray>()
    private var fu = ByteArray(0)
    private var fuSize = 0
    private var fuOpen = false
    private var lost = false
    private var damaged = false

    fun incomplete(): Boolean = fuOpen || nals.isNotEmpty()

    fun consumeLoss(): Boolean = lost.also { lost = false }

    fun restart() {
        reset()
        expectedSeq = null
        damaged = false
        lost = false
    }

    fun push(packet: ByteArray, length: Int): ByteArray? {
        if (length < 12) return null
        // Byte.toInt() sign-extends. 0x80 is a normal RTP version-2 header, and an
        // arithmetic shift of that sign-extended value is not 2, so every packet was dropped.
        val first = packet[0].toInt() and 0xFF
        if (first ushr 6 != 2) return null
        if (first and 0x3F != 0) return null
        val marker = packet[1].toInt() and 0x80 != 0
        val seq = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        val expected = expectedSeq
        expectedSeq = (seq + 1) and 0xFFFF
        if (expected != null && seq != expected) {
            reset()
            lost = true
            damaged = true
        }
        if (damaged) {
            if (marker) damaged = false
            return null
        }
        if (length <= 12) return null
        val nalType = packet[12].toInt() and 0x1F
        if (nalType == 28) {
            return pushFu(packet, length, marker)
        }
        if (nalType !in 1..23) return null
        if (fuOpen) {
            reset()
            return null
        }
        nals += packet.copyOfRange(12, length)
        return finish(marker)
    }

    private fun pushFu(packet: ByteArray, length: Int, marker: Boolean): ByteArray? {
        if (length < 15) return null
        val indicator = packet[12].toInt() and 0xFF
        val header = packet[13].toInt() and 0xFF
        val start = header and 0x80 != 0
        val end = header and 0x40 != 0
        if (start) {
            fuSize = 0
            appendFuByte((indicator and 0xE0) or (header and 0x1F))
            fuOpen = true
        } else if (!fuOpen) {
            reset()
            return null
        }
        appendFu(packet, 14, length)
        if (!end) return null
        val nal = fu.copyOf(fuSize)
        fuSize = 0
        fuOpen = false
        nals += nal
        return finish(marker)
    }

    private fun appendFuByte(value: Int) {
        ensureFu(1)
        fu[fuSize++] = value.toByte()
    }

    private fun appendFu(packet: ByteArray, from: Int, until: Int) {
        val count = until - from
        if (count <= 0) return
        ensureFu(count)
        packet.copyInto(fu, fuSize, from, until)
        fuSize += count
    }

    private fun ensureFu(extra: Int) {
        if (fuSize + extra <= fu.size) return
        var cap = if (fu.isEmpty()) 4096 else fu.size
        while (cap < fuSize + extra) cap *= 2
        fu = fu.copyOf(cap)
    }

    private fun finish(marker: Boolean): ByteArray? {
        if (!marker) return null
        var size = 0
        for (nal in nals) size += 4 + nal.size
        val out = ByteArray(size)
        var offset = 0
        for (nal in nals) {
            out[offset] = 0
            out[offset + 1] = 0
            out[offset + 2] = 0
            out[offset + 3] = 1
            nal.copyInto(out, offset + 4)
            offset += 4 + nal.size
        }
        nals.clear()
        return out
    }

    private fun reset() {
        nals.clear()
        fuSize = 0
        fuOpen = false
    }
}

/**
 * Wi-Fi delivers RTP a packet or two out of order. Treating that as a lost frame makes the decoder
 * drop everything until the next keyframe, which freezes the picture and the pointer with it.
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

    fun consumeRestart(): Boolean = restarted.also { restarted = false }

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

    fun expiredTail(nowMs: Long) = held.isEmpty() && nextSeq >= 0 && nowMs - lastPacketMs > 200

    fun repair(nowMs: Long, incomplete: Boolean): Pair<Int, Int>? {
        val id = source ?: return null
        if (nextSeq < 0 || nowMs - lastRepairMs < 8) return null
        val gap = held.isNotEmpty() && !held.containsKey(nextSeq)
        val tail = incomplete && held.isEmpty() && nowMs - lastPacketMs in 20..180
        if (!gap && !tail) return null
        lastRepairMs = nowMs
        return id to nextSeq
    }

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
