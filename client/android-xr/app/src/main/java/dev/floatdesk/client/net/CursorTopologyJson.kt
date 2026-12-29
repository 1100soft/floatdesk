package dev.floatdesk.client.net

import dev.floatdesk.client.cursor.CursorTopology

internal fun CursorTopology.toCursorMapJson(): String {
    fun number(v: Float) = kotlin.math.round(v * 10000f) / 10000f
    val rows = patches.map { p ->
        org.json
            .JSONObject()
            .put("key", p.key)
            .put(
                "points",
                org.json.JSONArray(
                    p.points.map { org.json.JSONArray(listOf(number(it.first), number(it.second))) }
                ),
            )
            .put(
                "source",
                org.json.JSONArray(
                    listOf(p.source.left, p.source.top, p.source.right, p.source.bottom)
                ),
            )
            .put("depth", p.depth)
    }
    return org.json
        .JSONObject()
        .put("type", "cursorMap")
        .put("scale", org.json.JSONArray(listOf(scale.first, scale.second)))
        .put("surfaces", org.json.JSONArray(rows))
        .toString()
}
