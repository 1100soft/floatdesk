package dev.floatdesk.client.net

import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Format a hardware address as `AA:BB:CC:DD:EE:FF`. Returns null for anything that is not the
 * address of one network card, such as a multicast address.
 */
internal fun normalizeWakeMac(value: String): String? {
    val hex = value.trim().replace(":", "").replace("-", "")
    if (!hex.matches(Regex("[0-9a-fA-F]{12}"))) return null
    if (hex.take(2).toInt(16) and 1 != 0 || hex == "000000000000") return null
    return hex.uppercase(Locale.ROOT).chunked(2).joinToString(":")
}

/**
 * Broadcast the packet that switches on the computer with this address: six bytes of 0xff and the
 * address 16 times. It is sent three times because nothing confirms it. Call it off main.
 */
internal suspend fun sendWakeOnLan(address: String) {
    val mac = normalizeWakeMac(address)?.split(":")?.map { it.toInt(16).toByte() } ?: return
    val payload =
        ByteArray(102) { index -> if (index < 6) 0xff.toByte() else mac[(index - 6) % mac.size] }
    try {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            val packet =
                DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), 9)
            repeat(3) { attempt ->
                if (attempt > 0) delay(400)
                socket.send(packet)
            }
        }
    } catch (error: java.io.IOException) {
        Log.w("Floatdesk", "Could not send Wake-on-LAN packet", error)
    }
}
