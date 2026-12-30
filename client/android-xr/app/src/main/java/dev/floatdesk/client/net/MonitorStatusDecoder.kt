package dev.floatdesk.client.net

import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val FixedBytes = 8
private const val MaxScreens = 6
/** Tag of the extension with the primary screens, roles and names. */
private const val NamesExtension = 1

/**
 * Decode a display status, or return null if it is damaged.
 *
 * ```
 * 0  request ID u32
 * 4  ok u8, available u8, owned u8, message length u8
 * 8  message
 *    screen count u8, then per screen width and height u16
 *    per screen x and y i16
 *    extension tag u8
 * ```
 *
 * Hosts have appended the parts in this order over time, so any of them may be missing at the end.
 * An unknown extension is skipped.
 */
internal fun decodeMonitorStatus(payload: ByteArray): Packet.MonitorStatus? {
    if (payload.size < FixedBytes || payload[4].toInt() !in 0..1) return null
    val end = FixedBytes + payload.unsigned(7)
    if (payload.size < end) return null
    val screens = screenSizes(payload, end) ?: return null
    val positions = screenPositions(payload, end + 1 + screens.size * 4, screens.size)
    val names = screenNames(payload, end + 1 + screens.size * 8, screens.size) ?: return null
    return Packet.MonitorStatus(
        ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).int,
        payload[4].toInt() != 0,
        payload.unsigned(5),
        payload.unsigned(6),
        String(payload, FixedBytes, end - FixedBytes, Charsets.UTF_8),
        screens,
        positions,
        names.names,
        names.roles,
        names.primary,
    )
}

private fun ByteArray.unsigned(index: Int) = this[index].toInt() and 255

private fun screenSizes(payload: ByteArray, at: Int): List<Pair<Int, Int>>? {
    if (payload.size <= at) return emptyList()
    val count = payload.unsigned(at)
    if (count > MaxScreens || payload.size < at + 1 + count * 4) return null
    val sizes = ByteBuffer.wrap(payload, at + 1, count * 4).order(ByteOrder.LITTLE_ENDIAN)
    return List(count) {
        val w = sizes.short.toInt() and 65535
        val h = sizes.short.toInt() and 65535
        if (w < 160 || h < 160) return null
        w to h
    }
}

private fun screenPositions(payload: ByteArray, at: Int, count: Int): List<Pair<Int, Int>> {
    if (count == 0 || payload.size < at + count * 4) return emptyList()
    val points = ByteBuffer.wrap(payload, at, count * 4).order(ByteOrder.LITTLE_ENDIAN)
    return List(count) { points.short.toInt() to points.short.toInt() }
}

/** Names and roles by screen, and a bit per screen in [primary]. */
private class ScreenNames(val names: List<String>, val roles: List<Int>, val primary: Int)

/**
 * Read the optional names and roles of [count] screens at byte [at]. An older host leaves them out,
 * which gives empty lists. Null means that the packet is damaged.
 */
private fun screenNames(payload: ByteArray, at: Int, count: Int): ScreenNames? {
    if (payload.size <= at || payload[at].toInt() != NamesExtension)
        return ScreenNames(emptyList(), emptyList(), 0)
    if (payload.size < at + 2) return null
    val primary = payload.unsigned(at + 1)
    if (primary and ((1 shl count) - 1).inv() != 0) return null
    val names = mutableListOf<String>()
    val roles = mutableListOf<Int>()
    var cursor = at + 2
    repeat(count) {
        if (cursor + 2 > payload.size) return null
        val role = payload.unsigned(cursor++)
        val length = payload.unsigned(cursor++)
        if (role > 3 || cursor + length > payload.size) return null
        roles.add(role)
        names.add(String(payload, cursor, length, Charsets.UTF_8))
        cursor += length
    }
    return ScreenNames(names, roles, primary)
}
