package dev.floatdesk.client.palm

import org.json.JSONArray
import org.json.JSONObject

/** The stored form. It names actions, so an older version ignores the ones it does not know. */
internal fun PalmCustomLayout.encode(): String {
    val cells = JSONObject()
    positions.forEach { (action, point) ->
        cells.put(action.name, JSONArray(listOf(point.column, point.row)))
    }
    return JSONObject()
        .put("positions", cells)
        .put(
            "labels",
            JSONArray(
                labels.map {
                    JSONArray(listOf(it.point.column, it.point.row, it.text))
                }
            ),
        )
        .toString()
}

/** Read the stored form. Null if it is missing or damaged, and the page then uses its default. */
internal fun PalmCustomLayout.Companion.read(value: String?): PalmCustomLayout? =
    value?.let { raw ->
        runCatching {
            val objectValue = JSONObject(raw)
            val cells = objectValue.getJSONObject("positions")
            val labels = objectValue.getJSONArray("labels")
            PalmCustomLayout(
                PalmAction.entries
                    .mapNotNull { action ->
                        cells.optJSONArray(action.name)?.let {
                            action to PalmGridPoint(it.getInt(0), it.getInt(1))
                        }
                    }
                    .toMap(),
                List(labels.length()) { index ->
                    val label = labels.getJSONArray(index)
                    PalmMenuLabel(
                        PalmGridPoint(label.getInt(0), label.getInt(1)),
                        label.getString(2),
                    )
                },
            )
        }
            .getOrNull()
    }
