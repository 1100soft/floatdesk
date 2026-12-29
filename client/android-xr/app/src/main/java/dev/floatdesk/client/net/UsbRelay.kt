package dev.floatdesk.client.net

import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Makes the computer at the other end of a USB cable look like a host in the local network.
 *
 * The host publishes a TCP port on the headset through adb. This class connects to it and passes
 * datagrams between that connection and [Endpoint], an address on the headset itself. Its beacons
 * arrive at the beacon socket, control packets sent to [Endpoint] reach the host, and answers,
 * video and sound come to the sockets that receive them anyway. Whoever talks to the host only
 * needs the address, and [HostDiscovery] decides when to use it. Window streams are TCP already and
 * use their own published port.
 *
 * The frames are described in `crates/protocol/src/tunnel.rs`. One object serves one connection of
 * the app: [start] once, then [stop].
 */
internal class UsbRelay(
    private val tunnel: InetSocketAddress = Endpoint,
    private val endpoint: InetSocketAddress = Endpoint,
    private val log: (String) -> Unit = {},
) {
    private val running = AtomicBoolean(false)
    private val lost = AtomicBoolean(false)
    @Volatile private var startedAt = 0L
    /** The first attempt to connect has an outcome. */
    @Volatile private var tried = false
    @Volatile private var link: Link? = null

    /** The host has been heard over the cable, and the connection still exists. */
    @Volatile
    var connected = false
        private set

    fun start() {
        if (!running.compareAndSet(false, true)) return
        startedAt = System.nanoTime()
        Thread({ connectLoop() }, "floatdesk-usb").start()
    }

    /** Returns at once. The threads end by themselves when their sockets are closed. */
    fun stop() {
        running.set(false)
        link?.close()
    }

    /** Whether the connection ended since the last call. */
    fun consumeLoss(): Boolean = lost.getAndSet(false)

    /**
     * True for a moment after [start], until it is known whether there is a cable. A search in the
     * local network waits for this, so that a session does not start on Wi-Fi and then move.
     */
    fun undecided(): Boolean =
        !tried && System.nanoTime() - startedAt < DecisionMs * 1_000_000 && running.get()

    private fun connectLoop() {
        while (running.get()) {
            try {
                Link().use { it.receive() }
            } catch (error: IOException) {
                // Without a cable the connection is refused, again and again.
                if (connected && running.get()) log("USB connection ended: $error")
            }
            link = null
            if (connected) lost.set(true)
            connected = false
            tried = true
            if (running.get()) Thread.sleep(RetryMs)
        }
    }

    /** One connection to the host, and the socket at [endpoint] while it exists. */
    private inner class Link : AutoCloseable {
        private val stream = Socket()
        private val local: DatagramSocket
        /** The control socket is replaced now and then, so its port is taken from its packets. */
        @Volatile private var controlPort = 0

        init {
            try {
                stream.tcpNoDelay = true
                stream.soTimeout = SilenceMs
                stream.connect(tunnel, ConnectMs)
                local = DatagramSocket(endpoint)
            } catch (error: IOException) {
                stream.close()
                throw error
            }
            link = this
            if (!running.get()) close() // stop() may have come before there was a link to close.
        }

        override fun close() {
            stream.close()
            local.close()
        }

        /** Deliver what the host sends until the connection ends. */
        fun receive() {
            Thread({ forward() }, "floatdesk-usb-out").start()
            val input = DataInputStream(stream.getInputStream().buffered(ReadBufferBytes))
            val header = ByteArray(FrameHeaderBytes)
            val datagram = ByteArray(MaxDatagramBytes)
            while (true) {
                input.readFully(header)
                val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val length = fields.getShort().toInt() and 0xFFFF
                val port = fields.getShort().toInt() and 0xFFFF
                input.readFully(datagram, 0, length)
                if (!connected) {
                    connected = true
                    log("USB connection to the host opened")
                }
                deliver(port, datagram, length)
                tried = true
            }
        }

        private fun deliver(port: Int, datagram: ByteArray, length: Int) {
            val target =
                when {
                    port == ControlFrame -> controlPort
                    port == BeaconPort || isStreamPort(port) -> port
                    else -> 0
                }
            if (target == 0) return
            try {
                local.send(DatagramPacket(datagram, length, Loopback, target))
            } catch (error: IOException) {
                // Nobody listens there, as with any datagram. A closed socket ends the connection.
                if (local.isClosed) throw error
            }
        }

        /** Pass the app's control packets to the host. */
        private fun forward() {
            val packet = DatagramPacket(ByteArray(MaxDatagramBytes), MaxDatagramBytes)
            val output =
                try {
                    stream.getOutputStream()
                } catch (_: IOException) {
                    return close()
                }
            try {
                while (true) {
                    packet.length = MaxDatagramBytes
                    local.receive(packet)
                    // Stream sockets send a byte to open firewalls. There is none on a cable.
                    if (isStreamPort(packet.port) || packet.length == 0) continue
                    controlPort = packet.port
                    output.write(frame(ControlFrame, packet.data, packet.length))
                }
            } catch (_: IOException) {
                close() // Ends the other direction, which reports it.
            }
        }
    }

    companion object {
        private const val Port = 47000
        private const val BeaconPort = 47001
        private const val ControlFrame = 0
        private const val FrameHeaderBytes = 4
        private const val MaxDatagramBytes = 65535
        private const val ReadBufferBytes = 64 * 1024
        private const val ConnectMs = 500
        private const val RetryMs = 1000L
        private const val DecisionMs = 500L
        /** The host sends a beacon every second. */
        private const val SilenceMs = 5000

        // InetAddress.getLoopbackAddress() is the IPv6 one on Android.
        private val Loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        /**
         * The address of a host on the cable. The host publishes its control port here, and the
         * port for window streams at the usual distance from it.
         */
        val Endpoint = InetSocketAddress(Loopback, Port)

        private fun isStreamPort(port: Int) =
            port == VideoSockets.AudioPort ||
                port in VideoSockets.FirstPort until VideoSockets.FirstPort + VideoSockets.Count

        fun frame(port: Int, datagram: ByteArray, length: Int): ByteArray =
            ByteBuffer.allocate(FrameHeaderBytes + length)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putShort(length.toShort())
                .putShort(port.toShort())
                .put(datagram, 0, length)
                .array()
    }
}
