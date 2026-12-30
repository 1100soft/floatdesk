package dev.floatdesk.client.net

import android.os.Handler
import dev.floatdesk.client.input.WindowMove
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

/**
 * Window actions such as close, maximize and move, repeated until the host confirms them. The host
 * recognizes a repeated request ID and acts once.
 */
internal class WindowActionRequests(
    private val main: Handler,
    private val outgoing: () -> Handler?,
    private val send: (ByteArray) -> Unit,
) {
    private val waiting = ConcurrentHashMap<Int, ByteArray>()

    /** [move] gives the position, and for a resize also the size, in host pixels. */
    fun submit(id: Int, window: Long, action: String, move: WindowMove?) {
        val json =
            JSONObject()
                .put("type", "windowAction")
                .put("requestId", id)
                .put("windowId", window)
                .put("action", action)
        move?.let {
            json.put("x", it.x).put("y", it.y)
            it.width?.let { w -> json.put("width", w) }
            it.height?.let { h -> json.put("height", h) }
        }
        val packet = Protocol.workspace(json.toString())
        send(packet)
        waiting[id] = packet
        for (delay in RetryMs) outgoing()
            ?.postDelayed(
                { if (waiting[id] === packet) send(packet) },
                delay,
            )
        main.postDelayed({ waiting.remove(id) }, ExpiryMs)
    }

    fun onResult(reply: JSONObject) {
        waiting.remove(reply.optInt("requestId"))
    }

    fun clear() = waiting.clear()

    private companion object {
        val RetryMs = longArrayOf(300L, 900L)
        const val ExpiryMs = 2000L
    }
}
