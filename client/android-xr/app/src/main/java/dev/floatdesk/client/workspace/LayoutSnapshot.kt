package dev.floatdesk.client.workspace

import org.json.JSONArray
import org.json.JSONObject

/** The layout as an entry of the layout history. */
internal fun encodeLayoutSnapshot(state: WorkspaceFile): JSONObject {
    val workspace = state.withoutDesktopFocus()
    val records = workspace.toLayoutRecords()
    val screens = JSONObject()
    for ((name, rows) in workspace.layouts) {
        screens.put(
            name,
            JSONArray(
                rows.map { screen ->
                    JSONObject()
                        .put("id", screen.logicalMonitorUuid)
                        .put("source", screen.hostSourceId)
                        .put("curvature", screen.curvature.toDouble())
                        .put("pixel_width", screen.pixelWidth)
                        .put("pixel_height", screen.pixelHeight)
                        .put("refresh_hz", screen.preferredRefreshHz)
                        .put("free_pose", screen.freePose)
                }
            ),
        )
    }
    val freeSupport =
        (workspace.fixedMagnifiers +
                workspace.systemPanels +
                listOfNotNull(workspace.referencePlacement))
            .filter { it.freePose }
            .map { it.id }
    return JSONObject()
        .put("active_layout", workspace.activeLayout)
        .put("records", records.toJson())
        .put("screens", screens)
        .put("free_support", JSONArray(freeSupport))
}

/**
 * Put the layout of a history entry into the current workspace. Settings that are not part of a
 * layout stay.
 */
internal fun decodeLayoutSnapshot(snapshot: JSONObject, workspace: WorkspaceFile): WorkspaceFile? =
    runCatching {
        val active = snapshot.getString("active_layout")
        val records = decodeLayoutRecords(snapshot.getJSONObject("records"))
        val metadata = snapshot.getJSONObject("screens")
        val freeSupport =
            snapshot.getJSONArray("free_support").let { rows ->
                List(rows.length()) { rows.getString(it) }.toSet()
            }
        val layouts =
            records.desktops
                .mapValues { (name, rows) ->
                    val descriptors = metadata.getJSONArray(name)
                    require(descriptors.length() == rows.size)
                    rows
                        .mapIndexed { index, record ->
                            val screen = descriptors.getJSONObject(index)
                            require(screen.getString("id") == record.id)
                            MonitorPlacement(
                                record.id,
                                screen.getString("source"),
                                Pose(),
                                1f,
                                1f,
                                screen.getDouble("curvature").toFloat(),
                                screen.getInt("pixel_width"),
                                screen.getInt("pixel_height"),
                                screen.getInt("refresh_hz"),
                                freePose = screen.getBoolean("free_pose"),
                            )
                        }
                        .toMutableList()
                }
                .toMutableMap()
        require(!layouts[active].isNullOrEmpty())
        fun support(row: LayoutRecord) =
            FixedMagnifierPlacement(row.id, Pose(), 1f, 1f, row.id in freeSupport)
        val origin =
            workspace.layoutOrigin ?: workspace.layouts[workspace.activeLayout]?.firstOrNull()?.pose
        val placed =
            workspace
                .copy(
                    activeLayout = active,
                    layouts = layouts,
                    layoutOrigin = origin ?: Pose(),
                    unfocusedDesktop = null,
                    fixedMagnifiers = records.magnifiers.map(::support),
                    systemPanels = records.panels.map(::support),
                    referencePlacement = records.reference?.let(::support),
                )
                .withLayoutRecords(records)
        val units = placed.referenceUnitsPerMeter ?: 1f
        placed.copy(
            desktopHome = placed.layouts[active]?.firstOrNull()?.pose,
            cursorMapReference = placed.workspaceSeat(units),
        )
    }
    .getOrNull()

internal fun sameLayoutSnapshot(a: JSONObject, b: JSONObject): Boolean {
    if (
        listOf("active_layout", "screens", "free_support").any {
            a.opt(it)?.toString() != b.opt(it)?.toString()
        }
    )
        return false
    val left =
        runCatching { decodeLayoutRecords(a.getJSONObject("records")) }.getOrNull() ?: return false
    val right = decodeLayoutRecords(b.getJSONObject("records"))
    return left.samePlacement(right)
}
