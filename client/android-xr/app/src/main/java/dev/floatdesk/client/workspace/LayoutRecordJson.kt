package dev.floatdesk.client.workspace

import org.json.JSONArray
import org.json.JSONObject

internal fun LayoutRecords.toJson() =
    JSONObject()
        .put(
            "seat",
            JSONObject()
                .put("offset", JSONArray(seat.offset))
                .put("rotation", JSONArray(seat.rotation)),
        )
        .put(
            "desktops",
            JSONObject().also { out ->
                desktops.forEach { (name, rows) -> out.put(name, encodeRecords(rows)) }
            },
        )
        .put("control", control.toJson())
        .put("magnifiers", encodeRecords(magnifiers))
        .put("panels", encodeRecords(panels))
        .put("reference", reference?.toJson())

internal fun decodeLayoutRecords(json: JSONObject): LayoutRecords {
    val seat = json.getJSONObject("seat")
    val desktops = json.getJSONObject("desktops")
    return LayoutRecords(
        LayoutSeat(seat.getJSONArray("offset").floats(3), seat.getJSONArray("rotation").floats(4)),
        desktops.keys().asSequence().associateWith { decodeRecords(desktops.getJSONArray(it)) },
        decodeRecord(json.getJSONObject("control")),
        decodeRecords(json.getJSONArray("magnifiers")),
        decodeRecords(json.getJSONArray("panels")),
        json.optJSONObject("reference")?.let(::decodeRecord),
    )
}

private fun encodeRecords(rows: List<LayoutRecord>) = JSONArray(rows.map { it.toJson() })

private fun decodeRecords(rows: JSONArray) =
    List(rows.length()) { decodeRecord(rows.getJSONObject(it)) }

private fun LayoutRecord.toJson() =
    JSONObject()
        .put("id", id)
        .put("depth_fraction", depthFraction.toDouble())
        .put("eye_offset", JSONArray(eyeOffset))
        .put("rotation", JSONArray(rotation))
        .put("width", width.toDouble())
        .put("height", height.toDouble())

private fun decodeRecord(json: JSONObject) =
    LayoutRecord(
        json.getString("id"),
        json.getDouble("depth_fraction").toFloat().also { require(it in 0f..1f) },
        json.getJSONArray("eye_offset").floats(3),
        json.getJSONArray("rotation").floats(4),
        json.getDouble("width").toFloat().also { require(it.isFinite() && it > 0f) },
        json.getDouble("height").toFloat().also { require(it.isFinite() && it > 0f) },
    )

private fun JSONArray.floats(size: Int): List<Float> {
    require(length() == size)
    return List(size) { getDouble(it).toFloat().also { value -> require(value.isFinite()) } }
}
