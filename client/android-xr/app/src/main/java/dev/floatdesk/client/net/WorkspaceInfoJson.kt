package dev.floatdesk.client.net

import org.json.JSONObject

internal fun parseWorkspaceInfo(text: String): WorkspaceInfo? = runCatching {
    val j = JSONObject(text)
    require(j.getString("type") == "status")
    fun modes(o: JSONObject): List<Pair<Int, Int>> {
        val a = o.optJSONArray("modes") ?: return emptyList()
        return (0 until a.length())
            .map {
                val m = a.getJSONArray(it)
                m.getInt(0) to m.getInt(1)
            }
            .filter { it.first > 0 && it.second > 0 }
            .distinct()
            .sortedBy { it.first.toLong() * it.second }
    }
    val a = j.getJSONArray("screens")
    val screens =
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            DesktopOutput(
                    o.getString("name"),
                    o.getInt("width"),
                    o.getInt("height"),
                    o.getInt("x"),
                    o.getInt("y"),
                    o.getBoolean("managed"),
                    o.getBoolean("primary"),
                    o.getInt("role"),
                    modes(o),
                    o.optDouble("refreshHz", 0.0),
                )
                .also { require(it.width > 0 && it.height > 0) }
        }
    WorkspaceInfo(
        screens,
        j.getInt("available"),
        modes(j),
        j.getLong("availableMemoryBytes"),
        j.getInt("cpuThreads"),
        j.getLong("recommendedPixels"),
        j.getInt("targetFps"),
        j.getString("estimate"),
        j.getBoolean("setupRequired"),
        j.optJSONArray("desktopLimits")?.let { it.getInt(0) to it.getInt(1) } ?: (32767 to 32767),
        j.optBoolean("windowFocus", false),
        j.optJSONArray("windows")?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                val w = a.getJSONObject(i)
                val id = w.getLong("id")
                val width = w.getInt("width")
                val height = w.getInt("height")
                if (id <= 0 || width <= 0 || height <= 0) null
                else
                    DesktopWindow(
                        id,
                        w.getInt("x"),
                        w.getInt("y"),
                        width,
                        height,
                        transientFor = w.optLong("transient_for").takeIf { it > 0 },
                        modal = w.optBoolean("modal"),
                    )
            }
        } ?: emptyList(),
        j.optBoolean("gazeFocus", false),
        j.optBoolean("windowMagnify", false),
        j.optJSONArray("systemWindows")?.let { rows ->
            (0 until rows.length()).mapNotNull { i ->
                val w = rows.getJSONObject(i)
                val id = w.getLong("id")
                val width = w.getInt("width")
                val height = w.getInt("height")
                if (id <= 0 || width <= 0 || height <= 0) null
                else
                    DesktopWindow(
                        id,
                        w.getInt("x"),
                        w.getInt("y"),
                        width,
                        height,
                        w.optBoolean("panel", false),
                    )
            }
        } ?: emptyList(),
        j.optBoolean("virtualScreensDisabled", false),
    )
}
    .getOrNull()
