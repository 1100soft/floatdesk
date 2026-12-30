package dev.floatdesk.client.net

import android.os.SystemClock
import org.json.JSONObject

/**
 * What the host reports about keyboard use. While the wearer types, gaze must not move the focus to
 * another window. Times are in [SystemClock.uptimeMillis].
 */
internal class TypingActivity(private val send: (ByteArray) -> Unit) {
    /** When the last key was pressed, or 0 if unknown. */
    @Volatile private var lastAt = 0L
    private var lastPoll = 0L
    @Volatile private var lastKey: String? = null
    /** The window that receives the keys. */
    @Volatile var window: Long? = null
    /** How long the keyboard must rest before gaze may change the focus. A setting. */
    var quietMs = 1000L

    fun locked(now: Long): Boolean = lastAt > 0 && now - lastAt < quietMs

    /** The last key or shortcut, shown for a moment after it was pressed. */
    fun label(now: Long): String? = lastKey?.takeIf { lastAt > 0 && now - lastAt < LabelMs }

    /** Ask the host for the state. Called each frame, sends every [PollMs]. */
    fun poll(now: Long) {
        if (now - lastPoll >= PollMs) {
            lastPoll = now
            send(Protocol.workspace(JSONObject().put("type", "typingState").toString()))
        }
    }

    fun onReply(reply: JSONObject) {
        window = reply.optLong("windowId").takeIf { it > 0L }
        lastKey =
            reply.optString("keyLabel", reply.optString("shortcut", "")).takeIf {
                it.isNotBlank() && it != "null"
            }
        if (reply.optBoolean("available"))
            lastAt = (SystemClock.uptimeMillis() - reply.optLong("ageMs", 60000)).coerceAtLeast(1)
    }

    fun clear() {
        lastAt = 0L
        window = null
        lastKey = null
    }

    private companion object {
        const val PollMs = 150L
        const val LabelMs = 1200L
    }
}
