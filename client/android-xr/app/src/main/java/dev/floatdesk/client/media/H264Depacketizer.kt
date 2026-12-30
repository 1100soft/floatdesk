package dev.floatdesk.client.media

/**
 * Joins the RTP packets of one stream into H.264 access units in Annex-B form. An access unit is
 * everything up to a packet with the marker bit, which is one encoded picture.
 *
 * Packets must arrive in sequence order, see `RtpReorder`. After a gap, the rest of that access
 * unit is dropped and [consumeLoss] reports it once.
 */
internal class H264Depacketizer {
    private var expectedSeq: Int? = null
    private val nals = ArrayList<ByteArray>()
    private var fu = ByteArray(0)
    private var fuSize = 0
    private var fuOpen = false
    private var lost = false
    private var damaged = false

    /** Whether part of an access unit has arrived. */
    fun incomplete(): Boolean = fuOpen || nals.isNotEmpty()

    fun consumeLoss(): Boolean = lost.also { lost = false }

    /** Forget the stream, so that the next packet is accepted whatever its number. */
    fun restart() {
        reset()
        expectedSeq = null
        damaged = false
        lost = false
    }

    /** Take one packet, and return the access unit that it completes. */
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
