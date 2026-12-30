package dev.floatdesk.client.net

import android.os.Handler
import androidx.compose.runtime.mutableStateOf
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.input.FocusResult
import dev.floatdesk.client.input.FocusTarget
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

/**
 * The two ways to focus a window on the host: chosen by the wearer, which also frames the window in
 * the scene, and by gaze, which only moves the keyboard focus. Of each kind only the newest request
 * counts. It is repeated until the host answers or the time is up. Requests are made on main and
 * answers arrive on the control thread. States change on main.
 */
internal class FocusRequests(
    private val main: Handler,
    private val outgoing: () -> Handler?,
    private val send: (ByteArray) -> Unit,
    private val nextId: () -> Int,
) {
    val result = mutableStateOf<FocusResult?>(null)
    val busy = mutableStateOf(false)
    /** Why the last gaze request failed, or empty. */
    val gazeError = mutableStateOf("")

    /** Request ID, 0 if none is open, or -1 while one is being made. */
    private val pending = AtomicInteger()
    private val gazePending = AtomicInteger()

    /** Returns false if another request is open or there is no connection. */
    fun request(target: FocusTarget): Boolean {
        val handler = outgoing() ?: return false
        if (!pending.compareAndSet(0, -1)) return false
        val id = nextId()
        pending.set(id)
        busy.value = true
        val json = JSONObject().put("type", "focus").put("requestId", id)
        if (target.windowId != null) json.put("windowId", target.windowId)
        else json.put("screen", target.screen)
        json.put("contactU", target.contactU).put("contactV", target.contactV)
        val packet = Protocol.workspace(json.toString())
        for (delay in RetryMs) handler.postDelayed(
            { if (pending.get() == id) send(packet) },
            delay,
        )
        main.postDelayed(
            {
                if (pending.compareAndSet(id, 0)) {
                    busy.value = false
                    result.value = FocusResult(id, false, null, "Focus request timed out")
                }
            },
            TimeoutMs,
        )
        return true
    }

    /** The host refuses the request if a key was pressed within the last [quietMs]. */
    fun requestGaze(window: Long, quietMs: Long) {
        val handler = outgoing() ?: return
        val id = nextId()
        gazePending.set(id)
        gazeError.value = ""
        val packet =
            Protocol.workspace(
                JSONObject()
                    .put("type", "gazeFocus")
                    .put("quietMs", quietMs)
                    .put("requestId", id)
                    .put("windowId", window)
                    .toString()
            )
        for (delay in GazeRetryMs) handler.postDelayed(
            { if (gazePending.get() == id) send(packet) },
            delay,
        )
        main.postDelayed(
            {
                if (gazePending.compareAndSet(id, 0))
                    gazeError.value = "Gaze focus request timed out"
            },
            GazeTimeoutMs,
        )
    }

    fun cancelGaze() {
        gazePending.set(0)
    }

    /** Forget open requests. The caller resets [busy] and [result] on main. */
    fun clear() {
        pending.set(0)
        gazePending.set(0)
    }

    fun onGazeResult(reply: JSONObject) {
        if (gazePending.compareAndSet(reply.optInt("requestId"), 0))
            main.post {
                gazeError.value =
                    if (reply.optBoolean("ok")) ""
                    else
                        reply.optString(
                            "message",
                            "Could not focus window",
                        )
            }
    }

    fun onResult(reply: JSONObject) {
        val id = reply.optInt("requestId")
        if (id > 0 && pending.compareAndSet(id, 0))
            main.post {
                val rect = focusedRect(reply)
                busy.value = false
                result.value =
                    FocusResult(
                        id,
                        reply.optBoolean("ok") && rect != null,
                        rect,
                        reply.optString("message"),
                    )
            }
    }

    /** The focused area in normalized desktop coordinates, or null unless it lies within it. */
    private fun focusedRect(reply: JSONObject): FocusRect? {
        val a = reply.optJSONArray("rect")
        if (a == null || a.length() != 4) return null
        return FocusRect(
                a.getDouble(0).toFloat(),
                a.getDouble(1).toFloat(),
                a.getDouble(2).toFloat(),
                a.getDouble(3).toFloat(),
            )
            .takeIf {
                it.left >= 0 &&
                    it.top >= 0 &&
                    it.right <= 1 &&
                    it.bottom <= 1 &&
                    it.right > it.left &&
                    it.bottom > it.top
            }
    }

    private companion object {
        val RetryMs = longArrayOf(0L, 300L, 900L, 1800L)
        const val TimeoutMs = 3500L
        val GazeRetryMs = longArrayOf(0L, 300L, 900L)
        const val GazeTimeoutMs = 2000L
    }
}
