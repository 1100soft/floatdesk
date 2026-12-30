package dev.floatdesk.client.net

import dev.floatdesk.client.cursor.CursorTopology
import kotlin.math.round
import org.json.JSONArray
import org.json.JSONObject

/**
 * The `cursorMap` message: where the desktop and the panes appear to the wearer, so that the host
 * can move the pointer between them. Points are rounded to make repeats of the same map equal.
 */
internal fun CursorTopology.toCursorMapJson(): String {
    fun number(v: Float) = round(v * 10000f) / 10000f
    val rows = patches.map { p ->
        JSONObject()
            .put("key", p.key)
            .put(
                "points",
                JSONArray(p.points.map { JSONArray(listOf(number(it.first), number(it.second))) }),
            )
            .put(
                "source",
                JSONArray(listOf(p.source.left, p.source.top, p.source.right, p.source.bottom)),
            )
            .put("depth", p.depth)
    }
    return JSONObject()
        .put("type", "cursorMap")
        .put("scale", JSONArray(listOf(scale.first, scale.second)))
        .put("surfaces", JSONArray(rows))
        .toString()
}
