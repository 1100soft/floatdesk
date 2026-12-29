#!/usr/bin/env python3
"""Run the headset side of the USB relay against a host over real loopback sockets.

Uses free ports, so it never reaches the live host or a published port.
"""

from kotlin_harness import production, run_check


code = (
    "import java.net.*\nimport java.io.*\n"
    + production("UsbRelay.kt", "VideoSockets.kt")
    + """
private val local: InetAddress = InetAddress.getByAddress(byteArrayOf(127,0,0,1))
private fun until(what: String, condition: () -> Boolean) {
 val end = System.nanoTime() + 10_000_000_000
 while (!condition()) { check(System.nanoTime() < end) { "timed out: $what" }; Thread.sleep(2) }
}
private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
private fun DatagramSocket.next(): DatagramPacket = DatagramPacket(ByteArray(2048),2048).also { soTimeout = 5000; receive(it) }
private fun DatagramPacket.content() = data.copyOf(length).toList()
private fun InputStream.exactly(count: Int) = ByteArray(count).also { DataInputStream(this).readFully(it) }.toList()

fun main() {
 // The same bytes as in crates/protocol/src/tunnel.rs.
 check(UsbRelay.frame(48000,bytes(1,2,3,99),3).toList() == bytes(3,0,0x80,0xBB,1,2,3).toList())
 check(UsbRelay.Endpoint.address.hostAddress == "127.0.0.1" && UsbRelay.Endpoint.port == 47000)

 val free = DatagramSocket(0,local).use { it.localPort }
 val endpoint = InetSocketAddress(local,free)
 val server = ServerSocket(0,4,local)
 val relay = UsbRelay(InetSocketAddress(local,server.localPort),endpoint)
 check(!relay.undecided())
 relay.start()
 val host = server.accept()
 // An adb port without a host behind it accepts and closes. That is not a connection.
 host.close()
 until("the refusal") { !relay.undecided() }
 check(!relay.connected && !relay.consumeLoss())

 val second = server.accept()
 val control = DatagramSocket(0,local)
 val greeting = UsbRelay.frame(0,bytes(7),1)
 // In pieces, and before the headset has sent anything: no control socket is known yet.
 second.getOutputStream().run { write(greeting,0,2); flush(); Thread.sleep(20); write(greeting,2,greeting.size-2) }
 until("the connection") { relay.connected }
 control.send(DatagramPacket(bytes(1,2),2,endpoint))
 check(second.getInputStream().exactly(6) == bytes(2,0,0,0,1,2).toList())
 second.getOutputStream().write(UsbRelay.frame(0,bytes(8,9),2) + UsbRelay.frame(0,bytes(5),1))
 val answer = control.next()
 check(answer.content() == bytes(8,9).toList())
 check(answer.socketAddress == endpoint) { "the reply does not come from the address that was contacted" }
 check(control.next().content() == bytes(5).toList())

 // After the control socket was replaced, answers go to the new one.
 val replaced = DatagramSocket(0,local)
 replaced.send(DatagramPacket(bytes(3),1,endpoint))
 check(second.getInputStream().exactly(5) == bytes(1,0,0,0,3).toList())
 second.getOutputStream().write(UsbRelay.frame(0,bytes(4),1))
 check(replaced.next().content() == bytes(4).toList())

 // Only the ports of the app are reachable from the cable.
 val other = DatagramSocket(0,local)
 second.getOutputStream().write(UsbRelay.frame(other.localPort,bytes(6),1))
 other.soTimeout = 200
 check(runCatching { other.receive(DatagramPacket(ByteArray(8),8)) }.exceptionOrNull() is SocketTimeoutException)

 second.close()
 until("the loss") { !relay.connected }
 until("its report") { relay.consumeLoss() }
 check(!relay.consumeLoss())
 server.accept().use { third ->
  third.getOutputStream().write(greeting)
  until("the next connection") { relay.connected }
  relay.stop()
  check(third.getInputStream().read() == -1)
 }
 // A connection of the app that follows at once can use the same address.
 DatagramSocket(endpoint).close()
 until("the end") { Thread.getAllStackTraces().keys.none { it.name.startsWith("floatdesk-usb") } }
 println("PASS USB relay: frames, replies from the contacted address, replaced control socket, closed ports, loss, retry and stop")
}
"""
)
run_check("UsbRelayCheck", code)
