package dev.floatdesk.client.net

import org.json.JSONArray
import org.json.JSONObject

/**
 * Parse the host's `status` message, or return null if it is another message or a required field is
 * missing or wrong. Fields that newer hosts added are optional and default to off. Positions and
 * sizes are host pixels.
 */
internal fun parseWorkspaceInfo(text: String): WorkspaceInfo? = runCatching {
    parseStatus(JSONObject(text))
}
    .getOrNull()

/** Throws when a required field is missing or wrong. */
private fun parseStatus(j: JSONObject): WorkspaceInfo {
    require(j.getString("type") == "status")
    val screens = j.getJSONArray("screens")
    return WorkspaceInfo(
        List(screens.length()) { parseScreen(screens.getJSONObject(it)) },
        j.getInt("available"),
        parseModes(j),
        j.getInt("cpuThreads"),
        j.getLong("recommendedPixels"),
        j.getInt("targetFps"),
        j.getString("estimate"),
        j.getBoolean("setupRequired"),
        j.optJSONArray("desktopLimits")?.let { it.getInt(0) to it.getInt(1) } ?: (32767 to 32767),
        j.optBoolean("windowFocus", false),
        parseWindows(j.optJSONArray("windows")) { row, window ->
            window.copy(
                transientFor = row.optLong("transient_for").takeIf { it > 0 },
                modal = row.optBoolean("modal"),
            )
        },
        j.optBoolean("gazeFocus", false),
        j.optBoolean("windowMagnify", false),
        parseWindows(j.optJSONArray("systemWindows")) { row, window ->
            window.copy(
                panel = row.optBoolean("panel", false),
                transientFor = row.optLong("transient_for").takeIf { it > 0 },
            )
        },
        j.optBoolean("virtualScreensDisabled", false),
        j.optLong("activeWindow").takeIf { it > 0 },
    )
}

private fun parseScreen(row: JSONObject) =
    DesktopOutput(
            row.getString("name"),
            row.getInt("width"),
            row.getInt("height"),
            row.getInt("x"),
            row.getInt("y"),
            row.getBoolean("managed"),
            row.getBoolean("primary"),
            row.getInt("role"),
            parseModes(row),
            row.optDouble("refreshHz", 0.0),
        )
        .also { require(it.width > 0 && it.height > 0) }

/** The sizes in `modes`, each once, from the fewest pixels to the most. */
private fun parseModes(row: JSONObject): List<Pair<Int, Int>> {
    val modes = row.optJSONArray("modes") ?: return emptyList()
    return List(modes.length()) {
            val mode = modes.getJSONArray(it)
            mode.getInt(0) to mode.getInt(1)
        }
        .filter { it.first > 0 && it.second > 0 }
        .distinct()
        .sortedBy { it.first.toLong() * it.second }
}

/**
 * Windows without an ID or an area are left out. [details] adds the fields that only one of the two
 * window lists has.
 */
private fun parseWindows(
    rows: JSONArray?,
    details: (JSONObject, DesktopWindow) -> DesktopWindow,
): List<DesktopWindow> =
    (0 until (rows?.length() ?: 0)).mapNotNull { i ->
        val row = rows!!.getJSONObject(i)
        val window =
            DesktopWindow(
                row.getLong("id"),
                row.getInt("x"),
                row.getInt("y"),
                row.getInt("width"),
                row.getInt("height"),
            )
        if (window.id <= 0 || window.width <= 0 || window.height <= 0) null
        else details(row, window)
    }
