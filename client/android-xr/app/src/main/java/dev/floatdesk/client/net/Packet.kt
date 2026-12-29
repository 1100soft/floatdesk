package dev.floatdesk.client.net

/** One video stream of the host: its size in pixels, and the UDP port and RTP source it uses. */
internal data class MonitorHello(
    val index: Int,
    val width: Int,
    val height: Int,
    val port: Int,
    val ssrc: Int,
    val name: String,
)

/**
 * A part of the host's cursor. The position is normalized to the stream of [monitor], the hotspot
 * and bitmap are in pixels, and [pixels] are BGRA.
 */
internal data class CursorFragment(
    val monitor: Int,
    val visible: Boolean,
    val hotspotX: Int,
    val hotspotY: Int,
    val normX: Float,
    val normY: Float,
    val shapeId: Long,
    val timestampNs: Long,
    val bitmapW: Int,
    val bitmapH: Int,
    val fragIndex: Int,
    val fragCount: Int,
    val pixels: ByteArray,
)

/** The packets that the host sends. */
internal sealed interface Packet {
    /** State or a reply as JSON, told apart by its `type`. */
    data class Workspace(val json: String) : Packet

    /**
     * The answer to a display request, or with [requestId] 0 a change that the host noticed. All
     * lists have one entry per screen, or none if the host does not send them.
     */
    data class MonitorStatus(
        val requestId: Int,
        val ok: Boolean,
        val available: Int,
        val owned: Int,
        val message: String,
        val screens: List<Pair<Int, Int>> = emptyList(),
        val positions: List<Pair<Int, Int>> = emptyList(),
        val names: List<String> = emptyList(),
        val roles: List<Int> = emptyList(),
        /** Bit n is set if screen n is primary. */
        val primary: Int = 0,
    ) : Packet

    /** Whether the host is restarting its encoders. */
    data class StreamState(val reloading: Boolean) : Packet

    data class HostHello(val sessionId: Long, val monitors: List<MonitorHello>) : Packet

    data class Cursor(val fragment: CursorFragment) : Packet

    /** The host's broadcast. [listenPort] is its control port. */
    data class Beacon(val listenPort: Int, val name: String) : Packet

    /** A packet that only newer clients know. */
    data class Ignored(val kind: Int) : Packet
}
