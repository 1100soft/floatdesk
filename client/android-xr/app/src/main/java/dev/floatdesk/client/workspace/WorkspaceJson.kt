package dev.floatdesk.client.workspace

import dev.floatdesk.client.input.PinchThresholds
import org.json.JSONArray
import org.json.JSONObject

internal fun encodeWorkspace(workspace: WorkspaceFile): JSONObject {
    val authored = workspace.withoutDesktopFocus()
    val records = authored.toLayoutRecords()
    return encode(authored.inOriginFrame().copy(schemaVersion = 2))
        .put("layout_records", records.toJson())
        .also {
            if (workspace.legacyDistances) it.remove("farthest_distance_m")
        }
}

private fun encode(workspace: WorkspaceFile): JSONObject {
    val layouts = JSONObject()
    for ((name, monitors) in workspace.layouts) {
        val array = JSONArray()
        for (monitor in monitors) array.put(encodeMonitor(monitor))
        layouts.put(name, array)
    }
    return JSONObject()
        .put("schema_version", workspace.schemaVersion)
        .put("active_layout", workspace.activeLayout)
        .put("layouts", layouts)
        .put("control", encodePanel(workspace.control))
        .put("spherical_warp", workspace.sphericalWarp)
        .put("reverse_hand_scroll", workspace.reverseHandScroll)
        .put("wake_mac", workspace.wakeMac)
        .put("hand_mouse", workspace.handMouse)
        .put("desktop_reference", workspace.desktopReference)
        .put("tap_to_focus", workspace.tapToFocus)
        .put("drag_to_move", workspace.dragToMove)
        .put("drag_grid_columns", workspace.dragGridColumns)
        .put("drag_grid_rows", workspace.dragGridRows)
        .put("hands_off", workspace.handsOff)
        .put("cursor_remap", workspace.cursorRemap)
        .put("window_grab_mode", workspace.windowGrabMode)
        .put("focus_mode", workspace.focusMode)
        .put("gaze_to_focus", workspace.gazeToFocus)
        .put("aim_to_magnify", workspace.aimToMagnify)
        .put("magnify_window", workspace.magnifyWindow)
        .put("typing_quiet_ms", workspace.typingQuietMs)
        .put("magnify_system_panels", workspace.magnifySystemPanels)
        .put("fixed_magnifiers", encodePlacements(workspace.fixedMagnifiers))
        .put("system_panels", encodePlacements(workspace.systemPanels))
        .put("reference_placement", encodePlacements(listOfNotNull(workspace.referencePlacement)))
        .put(
            "desktop_home",
            workspace.desktopHome?.let {
                JSONObject()
                    .put("position", JSONArray(it.position.toList()))
                    .put("rotation", JSONArray(it.rotation.toList()))
            },
        )
        .put("view_detail_debug", workspace.viewDetailDebug)
        .put("encoder_quality", workspace.encoderQuality)
        .put("encoder_mbps", workspace.encoderMbps)
        .put("sharpening", workspace.sharpening)
        .put("detail_target_fps", workspace.detailTargetFps)
        .put("show_resources", workspace.showResources)
        .put(
            "pinch_thresholds_mm",
            JSONArray(
                listOf(
                    workspace.pinchThresholds.leftIndexMm,
                    workspace.pinchThresholds.rightIndexMm,
                    workspace.pinchThresholds.leftMiddleMm,
                    workspace.pinchThresholds.rightMiddleMm,
                )
            ),
        )
        .put("screen_spacing", workspace.screenSpacing.toDouble())
        .put("nearest_distance_m", workspace.nearestDistanceM.toDouble())
        .put("farthest_distance_m", workspace.farthestDistanceM.toDouble())
}

private fun encodeMonitor(monitor: MonitorPlacement): JSONObject {
    return JSONObject()
        .put("logical_monitor_uuid", monitor.logicalMonitorUuid)
        .put("host_source_id", monitor.hostSourceId)
        .put(
            "pose_in_workspace",
            JSONObject()
                .put("position", JSONArray(monitor.pose.position.toList()))
                .put("rotation", JSONArray(monitor.pose.rotation.toList())),
        )
        .put("physical_width_m", monitor.physicalWidthM.toDouble())
        .put("physical_height_m", monitor.physicalHeightM.toDouble())
        .put("curvature", monitor.curvature.toDouble())
        .put("pixel_width", monitor.pixelWidth)
        .put("pixel_height", monitor.pixelHeight)
        .put("preferred_refresh_hz", monitor.preferredRefreshHz)
        .put("view_center_u", monitor.viewCenterU.toDouble())
        .put("view_center_v", monitor.viewCenterV.toDouble())
        .put("free_pose", monitor.freePose)
}

internal fun decodeWorkspace(json: JSONObject): WorkspaceFile {
    val layoutsJson = json.optJSONObject("layouts") ?: JSONObject()
    val layouts = mutableMapOf<String, MutableList<MonitorPlacement>>()
    for (name in layoutsJson.keys()) {
        val array = layoutsJson.optJSONArray(name) ?: continue
        val monitors = mutableListOf<MonitorPlacement>()
        for (i in 0 until array.length()) {
            monitors += decodeMonitor(array.getJSONObject(i))
        }
        layouts[name] = monitors
    }
    return WorkspaceFile(
            schemaVersion = json.optInt("schema_version", 1),
            activeLayout = json.optString("active_layout", "Desk"),
            layouts = layouts,
            control = json.optJSONObject("control")?.let { decodePanel(it) } ?: PanelPlacement(),
            sphericalWarp = json.optBoolean("spherical_warp", false),
            tapToFocus = json.optBoolean("tap_to_focus", true),
            dragToMove = json.optBoolean("drag_to_move", true),
            handsOff = json.optBoolean("hands_off", false),
            dragGridColumns = json.optInt("drag_grid_columns", 0).coerceIn(0, 3),
            dragGridRows = json.optInt("drag_grid_rows", 0).coerceIn(0, 3),
            cursorRemap = json.optBoolean("cursor_remap", true),
            gazeToFocus =
                json.optBoolean("gaze_to_focus", json.optBoolean("magnify_window", false)),
            aimToMagnify = json.optBoolean("aim_to_magnify", false),
            magnifyWindow = json.optBoolean("magnify_window", false),
            magnifySystemPanels = json.optBoolean("magnify_system_panels", false),
            fixedMagnifiers = decodePlacements(json.optJSONArray("fixed_magnifiers")),
            systemPanels = decodePlacements(json.optJSONArray("system_panels")),
            typingQuietMs = json.optLong("typing_quiet_ms", 1000).coerceIn(0, 10000),
            viewDetailDebug = json.optBoolean("view_detail_debug", true),
            encoderQuality = json.optInt("encoder_quality", 0).coerceIn(0, 2),
            encoderMbps =
                json
                    .optDouble("encoder_mbps", 0.0)
                    .toFloat()
                    .takeIf { it.isFinite() }
                    ?.coerceIn(0f, 200f) ?: 0f,
            sharpening =
                json
                    .optDouble("sharpening", 0.0)
                    .toFloat()
                    .takeIf { it.isFinite() }
                    ?.coerceIn(0f, 1.5f) ?: 0f,
            detailTargetFps = json.optInt("detail_target_fps", 30).coerceIn(5, 120),
            showResources = json.optBoolean("show_resources", true),
            pinchThresholds =
                json
                    .optJSONArray("pinch_thresholds_mm")
                    ?.takeIf { it.length() == 4 }
                    ?.let { a ->
                        PinchThresholds(
                                a.optDouble(0, Double.NaN).toFloat(),
                                a.optDouble(1, Double.NaN).toFloat(),
                                a.optDouble(2, Double.NaN).toFloat(),
                                a.optDouble(3, Double.NaN).toFloat(),
                            )
                            .takeIf { it.valid() }
                    } ?: PinchThresholds.Default,
            reverseHandScroll = json.optBoolean("reverse_hand_scroll", true),
            wakeMac = json.optString("wake_mac", ""),
            handMouse =
                json.optBoolean(
                    "hand_mouse",
                    json.optBoolean("mouse_gestures", false) &&
                        json.optString("interaction_mode", "MOUSE") == "MOUSE",
                ),
            desktopReference = json.optBoolean("desktop_reference", false),
            referencePlacement =
                decodePlacements(json.optJSONArray("reference_placement")).firstOrNull(),
            cursorMapReference =
                json.optJSONObject("cursor_map_reference")?.let {
                    Pose(floatArray(it, "position", 3), floatArray(it, "rotation", 4))
                },
            desktopHome =
                json.optJSONObject("desktop_home")?.let {
                    Pose(floatArray(it, "position", 3), floatArray(it, "rotation", 4))
                },
            layoutOrigin =
                (json.optJSONObject("layout_origin") ?: json.optJSONObject("support_basis"))?.let {
                    Pose(floatArray(it, "position", 3), floatArray(it, "rotation", 4))
                },
            referenceUnitsPerMeter =
                json.optDouble("viewer_units_per_meter", Double.NaN).toFloat().takeIf {
                    it.isFinite() && it > 0f
                },
            screenSpacing =
                json
                    .optDouble("screen_spacing", 0.0)
                    .toFloat()
                    .takeIf { it.isFinite() }
                    ?.coerceIn(0f, .15f)
                    ?.let { kotlin.math.round(it * 1000) / 1000f } ?: 0f,
        )
        .let { decoded ->
            val legacy = !json.has("farthest_distance_m") && layouts.values.any { it.isNotEmpty() }
            val nearest =
                ViewLayers.clampNearest(
                    json
                        .optDouble("nearest_distance_m", ViewLayers.DefaultNearestM.toDouble())
                        .toFloat()
                )
            val farthest =
                if (legacy) 1.5f
                else
                    json
                        .optDouble("farthest_distance_m", ViewLayers.DefaultFarthestM.toDouble())
                        .toFloat()
            decoded.copy(
                nearestDistanceM = nearest,
                farthestDistanceM = ViewLayers.clampFarthest(nearest, farthest),
                legacyDistances = legacy,
            )
        }
}

private fun encodePanel(panel: PanelPlacement): JSONObject {
    return JSONObject()
        .put(
            "pose_in_workspace",
            JSONObject()
                .put("position", JSONArray(panel.pose.position.toList()))
                .put("rotation", JSONArray(panel.pose.rotation.toList())),
        )
        .put("physical_width_m", panel.widthM.toDouble())
        .put("physical_height_m", panel.heightM.toDouble())
}

private fun decodePanel(json: JSONObject): PanelPlacement {
    val pose = json.optJSONObject("pose_in_workspace") ?: JSONObject()
    return PanelPlacement(
        pose = Pose(floatArray(pose, "position", 3), floatArray(pose, "rotation", 4)),
        widthM = json.optDouble("physical_width_m", 0.8).toFloat(),
        heightM = json.optDouble("physical_height_m", 0.48).toFloat(),
    )
}

private fun decodeMonitor(json: JSONObject): MonitorPlacement {
    val pose = json.optJSONObject("pose_in_workspace") ?: JSONObject()
    return MonitorPlacement(
        logicalMonitorUuid = json.optString("logical_monitor_uuid"),
        hostSourceId = json.optString("host_source_id"),
        pose = Pose(floatArray(pose, "position", 3), floatArray(pose, "rotation", 4)),
        physicalWidthM = json.optDouble("physical_width_m", 0.6).toFloat(),
        physicalHeightM = json.optDouble("physical_height_m", 0.34).toFloat(),
        curvature = json.optDouble("curvature", 0.0).toFloat(),
        pixelWidth = json.optInt("pixel_width"),
        pixelHeight = json.optInt("pixel_height"),
        preferredRefreshHz = json.optInt("preferred_refresh_hz", 60),
        viewCenterU =
            json.optDouble("view_center_u", .5).toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                ?: .5f,
        freePose = json.optBoolean("free_pose", false),
        viewCenterV =
            json.optDouble("view_center_v", .5).toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                ?: .5f,
    )
}

private fun floatArray(json: JSONObject, name: String, size: Int): FloatArray {
    val array = json.optJSONArray(name)
    val out = FloatArray(size)
    if (array == null) {
        if (size == 4) out[3] = 1f
        return out
    }
    for (i in 0 until minOf(size, array.length())) out[i] = array.optDouble(i).toFloat()
    if (size == 4 && array.length() < 4) out[3] = 1f
    return out
}

private fun encodePlacements(rows: List<FixedMagnifierPlacement>) =
    JSONArray(
        rows.map { p ->
            JSONObject()
                .put("id", p.id)
                .put(
                    "pose",
                    JSONObject()
                        .put("position", JSONArray(p.pose.position.toList()))
                        .put("rotation", JSONArray(p.pose.rotation.toList())),
                )
                .put("width_m", p.widthM)
                .put("height_m", p.heightM)
                .put("free_pose", p.freePose)
        }
    )

private fun decodePlacements(array: JSONArray?): List<FixedMagnifierPlacement> =
    array?.let { a ->
        (0 until a.length()).mapNotNull { i ->
            runCatching {
                val p = a.getJSONObject(i)
                val pose = p.getJSONObject("pose")
                val w = p.getDouble("width_m").toFloat()
                val h = p.getDouble("height_m").toFloat()
                require(w.isFinite() && h.isFinite() && w > 0f && h > 0f)
                FixedMagnifierPlacement(
                    p.getString("id"),
                    Pose(floatArray(pose, "position", 3), floatArray(pose, "rotation", 4)),
                    w,
                    h,
                    p.optBoolean("free_pose", false),
                )
            }
                .getOrNull()
        }
    } ?: emptyList()
