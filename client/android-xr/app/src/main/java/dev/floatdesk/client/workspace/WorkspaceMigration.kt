package dev.floatdesk.client.workspace

import org.json.JSONObject

/**
 * Turns the parsed contents of `workspace.json`, of any version, into the current model.
 *
 * `WorkspaceStore.load` calls these steps in order. Settings that only changed their name are
 * handled where they are decoded, in `WorkspaceJson.kt`. Everything here is pure: the store decides
 * whether to write the result back.
 *
 * Versions of the file:
 * - Schema 1 stored desktop and control poses in tracking space, together with the origin and the
 *   viewer they were relative to ([LegacyPlacementKeys]).
 * - Schema 2 stores every pose in the origin frame and adds `layout_records`, which hold each
 *   object's position and size independent of the viewing-distance range. The records are the
 *   placement. The per-object poses in meters beside them are the fallback for a missing record.
 */

/** Keys that only schema 1 wrote. Their presence marks poses that are not in the origin frame. */
internal val LegacyPlacementKeys =
    listOf(
        "layout_origin",
        "viewer_reference",
        "viewer_units_per_meter",
        "anchor_uuid",
        "support_basis",
        "cursor_map_reference",
    )

/**
 * @property workspace the workspace in meters, seated at the identity pose.
 * @property records the saved placement that [workspace] was resolved from.
 * @property outdated whether the file should be rewritten in the current form.
 */
internal class SavedWorkspace(
    val workspace: WorkspaceFile,
    val records: LayoutRecords,
    val outdated: Boolean,
)

internal fun readSavedWorkspace(json: JSONObject): SavedWorkspace {
    val decoded = decodeWorkspace(json)
    val legacy = json.optInt("schema_version", 1) < 2 || LegacyPlacementKeys.any(json::has)
    val inOrigin =
        if (legacy) decoded.inOriginFrame()
        else decoded.copy(layoutOrigin = Pose(), referenceUnitsPerMeter = 1f)

    val savedRecords = json.optJSONObject("layout_records")
    val intact = savedRecords?.let { runCatching { decodeLayoutRecords(it) }.getOrNull() }
    val records =
        intact
            ?: recoverLayoutRecords(savedRecords ?: JSONObject()) { seat ->
                (if (legacy || savedRecords == null) decoded else inOrigin)
                    .copy(layoutSeat = seat)
                    .toLayoutRecords()
            }

    val seated = inOrigin.withLayoutRecords(records).seatOrigin(Pose(), 1f, 1f)
    return SavedWorkspace(
        seated.copy(schemaVersion = 2, cursorMapReference = seated.workspaceSeat(1f)),
        records,
        outdated = intact == null || legacy,
    )
}

/**
 * Whether the desktop was saved while framed on a focused region. Focus is temporary and is no
 * longer saved, but older files hold the framed desktop pose in place of the authored one.
 */
internal fun WorkspaceFile.hasSavedFocus(): Boolean =
    layouts[activeLayout]?.firstOrNull()?.let { it.viewCenterU != .5f || it.viewCenterV != .5f } ==
        true

/** Take screen sizes from [previous] by screen identity, or null when neither has a screen. */
internal fun WorkspaceFile.withDesktopSizesFrom(previous: WorkspaceFile): WorkspaceFile? {
    val before = previous.layouts[activeLayout].orEmpty().associateBy { it.logicalMonitorUuid }
    val screens = layouts[activeLayout].orEmpty()
    if (before.isEmpty() || screens.isEmpty()) return null
    val resized = screens.map { screen ->
        before[screen.logicalMonitorUuid]?.let {
            screen.copy(
                physicalWidthM = it.physicalWidthM,
                physicalHeightM = it.physicalHeightM,
            )
        } ?: screen
    }
    return copy(
        layouts = layouts.toMutableMap().also { it[activeLayout] = resized.toMutableList() }
    )
}
