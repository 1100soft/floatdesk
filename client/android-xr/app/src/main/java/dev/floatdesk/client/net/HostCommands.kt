package dev.floatdesk.client.net

import dev.floatdesk.client.cursor.CursorLocation
import org.json.JSONArray
import org.json.JSONObject

/** Packets that ask the host to change something, and the cursor reply. All carry JSON. */
internal object HostCommands {
    /**
     * Whether the host should capture and send the desktop, and at most how many pictures per
     * second. Without [maxFps] the host uses its own rate.
     */
    fun renderState(active: Boolean, maxFps: Int? = null) =
        Protocol.workspace(
            JSONObject()
                .put("type", "renderState")
                .put("active", active)
                .putOpt("maxFps", maxFps)
                .toString()
        )

    fun encoderSettings(quality: Int, bitrateMbps: Float) =
        Protocol.workspace(
            JSONObject()
                .put("type", "encoderSettings")
                .put("quality", quality)
                .put("bitrateMbps", bitrateMbps)
                .toString()
        )

    /**
     * A display change for the output called [name]. The host's `monitor_pool.rs` defines [action].
     */
    fun display(id: Int, action: Int, name: String, width: Int, height: Int) =
        Protocol.workspace(
            JSONObject()
                .put("type", "command")
                .put("requestId", id)
                .put("action", action)
                .put("name", name)
                .put("width", width)
                .put("height", height)
                .toString()
        )

    /** New top-left corners for all [screens], in the same order and in host pixels. */
    fun arrangement(
        id: Int,
        screens: List<DesktopOutput>,
        positions: List<Pair<Int, Int>>,
    ): ByteArray {
        val rows = JSONArray()
        screens.forEachIndexed { i, s ->
            rows.put(
                JSONObject()
                    .put("name", s.name)
                    .put("x", positions[i].first)
                    .put("y", positions[i].second)
                    .put("width", s.width)
                    .put("height", s.height)
            )
        }
        return Protocol.workspace(
            JSONObject()
                .put("type", "command")
                .put("action", 5)
                .put("requestId", id)
                .put("positions", rows)
                .toString()
        )
    }

    /** The pane that shows the cursor, from a `cursorOwner` reply, or null if there is none. */
    fun cursorLocation(reply: JSONObject): CursorLocation? =
        reply
            .optString("key")
            .takeIf { it.isNotEmpty() }
            ?.let {
                CursorLocation(
                    it,
                    reply.optDouble("u").toFloat(),
                    reply.optDouble("v").toFloat(),
                    reply.optDouble("x").toFloat(),
                    reply.optDouble("y").toFloat(),
                    reply.optDouble("sourceX", reply.optDouble("x")).toFloat(),
                    reply.optDouble("sourceY", reply.optDouble("y")).toFloat(),
                )
            }
}
