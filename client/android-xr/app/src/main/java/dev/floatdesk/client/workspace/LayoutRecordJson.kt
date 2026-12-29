package dev.floatdesk.client.workspace

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Counterpart of [decodeLayoutRecords]. The names are part of the saved file. */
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

/** Decode complete records. Throws when any part is missing or invalid. */
internal fun decodeLayoutRecords(json: JSONObject): LayoutRecords {
    val desktops = json.getJSONObject("desktops")
    return LayoutRecords(
        decodeSeat(json.getJSONObject("seat")),
        desktops.keys().asSequence().associateWith { decodeRecords(desktops.getJSONArray(it)) },
        decodeRecord(json.getJSONObject("control")),
        decodeRecords(json.getJSONArray("magnifiers")),
        decodeRecords(json.getJSONArray("panels")),
        json.optJSONObject("reference")?.let(::decodeRecord),
    )
}

/**
 * Decode what is usable from damaged or missing records. Each object without a usable record takes
 * the one [fromPoses] derives from the object's own saved pose, given the seat to measure from.
 */
internal fun recoverLayoutRecords(
    json: JSONObject,
    fromPoses: (LayoutSeat) -> LayoutRecords,
): LayoutRecords {
    val defaultSeat = LayoutSeat()
    val savedSeat = json.optJSONObject("seat")
    val seat =
        LayoutSeat(
            savedSeat?.optJSONArray("offset").recoverFloats(defaultSeat.offset),
            savedSeat?.optJSONArray("rotation").recoverFloats(defaultSeat.rotation),
        )
    val derived = fromPoses(seat)
    fun rows(saved: JSONArray?, derived: List<LayoutRecord>): List<LayoutRecord> {
        val byId =
            (0 until (saved?.length() ?: 0))
                .mapNotNull { saved?.optJSONObject(it) }
                .associateBy { it.opt("id") as? String }
        return derived.map { fallback -> byId[fallback.id].recoverRecord(fallback) }
    }
    val desktops = json.optJSONObject("desktops")
    return LayoutRecords(
        seat,
        derived.desktops.mapValues { (name, screens) ->
            rows(desktops?.optJSONArray(name), screens)
        },
        json.optJSONObject("control").recoverRecord(derived.control),
        rows(json.optJSONArray("magnifiers"), derived.magnifiers),
        rows(json.optJSONArray("panels"), derived.panels),
        derived.reference?.let { json.optJSONObject("reference").recoverRecord(it) },
    )
}

private fun JSONObject?.recoverRecord(fallback: LayoutRecord): LayoutRecord {
    if (this == null || opt("id") != fallback.id) return fallback
    fun number(name: String, default: Float, valid: (Float) -> Boolean): Float =
        optDouble(name).toFloat().takeIf { it.isFinite() && valid(it) } ?: default
    return fallback.copy(
        depthFraction = number("depth_fraction", fallback.depthFraction) { it in 0f..1f },
        eyeOffset = optJSONArray("eye_offset").recoverFloats(fallback.eyeOffset),
        rotation = optJSONArray("rotation").recoverFloats(fallback.rotation),
        width = number("width", fallback.width) { it > 0f },
        height = number("height", fallback.height) { it > 0f },
    )
}

private fun JSONArray?.recoverFloats(defaults: List<Float>): List<Float> =
    defaults.mapIndexed { i, default ->
        this?.optDouble(i)?.toFloat()?.takeIf { it.isFinite() } ?: default
    }

private fun decodeSeat(json: JSONObject) =
    LayoutSeat(json.getJSONArray("offset").floats(3), json.getJSONArray("rotation").floats(4))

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
        json.getDouble("depth_fraction").toFloat().also {
            if (it !in 0f..1f) throw JSONException("Invalid depth fraction")
        },
        json.getJSONArray("eye_offset").floats(3),
        json.getJSONArray("rotation").floats(4),
        json.getDouble("width").toFloat().also {
            if (!it.isFinite() || it <= 0f) throw JSONException("Invalid record size")
        },
        json.getDouble("height").toFloat().also {
            if (!it.isFinite() || it <= 0f) throw JSONException("Invalid record size")
        },
    )

private fun JSONArray.floats(size: Int): List<Float> {
    if (length() != size) throw JSONException("Invalid vector length")
    return List(size) {
        getDouble(it).toFloat().also { value ->
            if (!value.isFinite()) throw JSONException("Invalid vector component")
        }
    }
}
