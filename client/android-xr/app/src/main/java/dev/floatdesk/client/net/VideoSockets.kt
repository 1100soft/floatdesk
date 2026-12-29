package dev.floatdesk.client.net

import java.net.DatagramSocket

/**
 * The UDP ports for desktop video, one per monitor by index. The client's hello names the first
 * one, and all are open from the start because the number of monitors is not known yet.
 */
internal object VideoSockets {
    const val FirstPort = 48000
    const val Count = 6
    /** Desktop sound. `AudioPlayer` opens it only while there is something to play. */
    const val AudioPort = 48010
    /** Room for a keyframe burst while the receive thread is not scheduled. */
    const val ReceiveBufferBytes = 8 * 1024 * 1024

    fun openAll(open: (Int) -> DatagramSocket = ::openPort): List<DatagramSocket> =
        allOrNone(List(Count) { null }, open)

    /** Replace the sockets that a stopped decoder has closed. The others stay as they are. */
    fun reopenClosed(
        sockets: List<DatagramSocket>,
        open: (Int) -> DatagramSocket = ::openPort,
    ): List<DatagramSocket> =
        allOrNone(sockets.map { it.takeUnless(DatagramSocket::isClosed) }, open)

    /** If one port cannot be opened, those opened here are closed again and the error continues. */
    private fun allOrNone(
        sockets: List<DatagramSocket?>,
        open: (Int) -> DatagramSocket,
    ): List<DatagramSocket> {
        val opened = mutableListOf<DatagramSocket>()
        try {
            return sockets.mapIndexed { index, socket ->
                socket ?: open(FirstPort + index).also { opened += it }
            }
        } catch (error: Exception) {
            opened.forEach { it.close() }
            throw error
        }
    }

    private fun openPort(port: Int) =
        DatagramSocket(port).apply { receiveBufferSize = ReceiveBufferBytes }
}
