package dev.floatdesk.client.workspace

import dev.floatdesk.client.input.PinchThresholds
import dev.floatdesk.client.input.ViewGestureSettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * The workspace as it is saved, without a temporary framing. The layout records hold the placement.
 * The poses beside them, in meters from the layout origin, serve if a record is missing.
 */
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
        .put("magnify_focused", workspace.magnifyFocused)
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
        .put("desktop_audio", workspace.desktopAudio)
        .put("detail_target_fps", workspace.detailTargetFps)
        .put("show_resources", workspace.showResources)
        .put(
            "pinch_thresholds_mm",
            workspace.pinchThresholds.run {
                JSONArray(listOf(leftIndexMm, rightIndexMm, leftMiddleMm, rightMiddleMm))
            },
        )
        // Older versions accept exactly four values above.
        .put(
            "ring_pinch_thresholds_mm",
            workspace.pinchThresholds.run { JSONArray(listOf(leftRingMm, rightRingMm)) },
        )
        .put("view_gestures", encodeViewGestures(workspace.viewGestures))
        .put("screen_spacing", workspace.screenSpacing.toDouble())
        .put("nearest_distance_m", workspace.nearestDistanceM.toDouble())
        .put("farthest_distance_m", workspace.farthestDistanceM.toDouble())
}

private fun encodeViewGestures(settings: ViewGestureSettings) =
    JSONObject()
        .put("gaze_check", settings.gazeCheck)
        .put("gaze_check_degrees", settings.gazeCheckDegrees.toDouble())
        .put("pan_speed_factor", settings.panSpeed.toDouble())
        .put("reverse_pan", settings.reversePan)
        .put("zoom_speed_factor", settings.zoomSpeed.toDouble())
        .put("push_to_zoom_in", settings.pushToZoomIn)
        .put("zoom_with_index", settings.zoomWithIndex)
        .put("gaze_check_palm", settings.gazeCheckPalm)
        .put("gaze_check_aim", settings.gazeCheckAim)
        .put("gaze_check_fist", settings.gazeCheckFist)
        .put("ring_pinch", settings.ringPinch)

private fun decodeViewGestures(json: JSONObject): ViewGestureSettings {
    val default = ViewGestureSettings()
    return ViewGestureSettings(
            gazeCheck = json.optBoolean("gaze_check", default.gazeCheck),
            gazeCheckDegrees = json.finiteFloat("gaze_check_degrees", default.gazeCheckDegrees),
            panSpeed = json.finiteFloat("pan_speed_factor", default.panSpeed),
            reversePan = json.optBoolean("reverse_pan", default.reversePan),
            zoomSpeed = json.finiteFloat("zoom_speed_factor", default.zoomSpeed),
            pushToZoomIn = json.optBoolean("push_to_zoom_in", default.pushToZoomIn),
            zoomWithIndex = json.optBoolean("zoom_with_index", default.zoomWithIndex),
            gazeCheckPalm = json.optBoolean("gaze_check_palm", default.gazeCheckPalm),
            gazeCheckAim = json.optBoolean("gaze_check_aim", default.gazeCheckAim),
            gazeCheckFist = json.optBoolean("gaze_check_fist", default.gazeCheckFist),
            ringPinch = json.optBoolean("ring_pinch", default.ringPinch),
        )
        .bounded()
}

/**
 * The contact distances. Invalid ones are replaced by the defaults, the ring finger's separately.
 */
private fun decodePinchThresholds(json: JSONObject): PinchThresholds {
    fun distances(key: String, count: Int) =
        json
            .optJSONArray(key)
            ?.takeIf { it.length() == count }
            ?.let { saved -> List(count) { saved.optDouble(it, Double.NaN).toFloat() } }
    val default = PinchThresholds.Default
    val shared =
        distances("pinch_thresholds_mm", 4)
            ?.let { (leftIndex, rightIndex, leftMiddle, rightMiddle) ->
                PinchThresholds(leftIndex, rightIndex, leftMiddle, rightMiddle)
            }
            ?.takeIf { it.valid() } ?: default
    return distances("ring_pinch_thresholds_mm", 2)
        ?.let { (left, right) -> shared.copy(leftRingMm = left, rightRingMm = right) }
        ?.takeIf { it.valid() } ?: shared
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

/**
 * Read a saved workspace. Missing or damaged fields get their defaults, so that one bad value does
 * not lose the rest.
 */
internal fun decodeWorkspace(json: JSONObject): WorkspaceFile {
    val layoutsJson = json.optJSONObject("layouts") ?: JSONObject()
    val layouts = mutableMapOf<String, MutableList<MonitorPlacement>>()
    for (name in layoutsJson.keys()) {
        val array = layoutsJson.optJSONArray(name) ?: continue
        val monitors = mutableListOf<MonitorPlacement>()
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let { monitors += decodeMonitor(it) }
        }
        layouts[name] = monitors
    }
    return WorkspaceFile(
            schemaVersion = json.optInt("schema_version", 1),
            activeLayout = json.stringOrDefault("active_layout", "Desk"),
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
            magnifyFocused = json.optBoolean("magnify_focused", true),
            magnifyWindow = json.optBoolean("magnify_window", false),
            magnifySystemPanels = json.optBoolean("magnify_system_panels", false),
            fixedMagnifiers = decodePlacements(json.optJSONArray("fixed_magnifiers")),
            systemPanels = decodePlacements(json.optJSONArray("system_panels")),
            typingQuietMs = json.optLong("typing_quiet_ms", 1000).coerceIn(0, 10000),
            viewDetailDebug = json.optBoolean("view_detail_debug", true),
            encoderQuality = json.optInt("encoder_quality", 0).coerceIn(0, 2),
            encoderMbps = json.finiteFloat("encoder_mbps", 0f).coerceIn(0f, 200f),
            sharpening = json.finiteFloat("sharpening", 0f).coerceIn(0f, 1.5f),
            desktopAudio = json.optBoolean("desktop_audio", true),
            detailTargetFps = json.optInt("detail_target_fps", 30).coerceIn(5, 120),
            showResources = json.optBoolean("show_resources", true),
            pinchThresholds = decodePinchThresholds(json),
            viewGestures =
                json.optJSONObject("view_gestures")?.let(::decodeViewGestures)
                    ?: ViewGestureSettings(),
            reverseHandScroll = json.optBoolean("reverse_hand_scroll", true),
            wakeMac = json.stringOrDefault("wake_mac", ""),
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
                json.finiteFloat("screen_spacing", 0f).coerceIn(0f, .15f).let {
                    kotlin.math.round(it * 1000) / 1000f
                },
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
        widthM = json.positiveFloat("physical_width_m", 0.8f),
        heightM = json.positiveFloat("physical_height_m", 0.48f),
    )
}

private fun decodeMonitor(json: JSONObject): MonitorPlacement {
    val pose = json.optJSONObject("pose_in_workspace") ?: JSONObject()
    return MonitorPlacement(
        logicalMonitorUuid = json.stringOrDefault("logical_monitor_uuid", ""),
        hostSourceId = json.stringOrDefault("host_source_id", ""),
        pose = Pose(floatArray(pose, "position", 3), floatArray(pose, "rotation", 4)),
        physicalWidthM = json.positiveFloat("physical_width_m", 0.6f),
        physicalHeightM = json.positiveFloat("physical_height_m", 0.34f),
        curvature = json.finiteFloat("curvature", 0f),
        pixelWidth = json.optInt("pixel_width"),
        pixelHeight = json.optInt("pixel_height"),
        preferredRefreshHz = json.optInt("preferred_refresh_hz", 60),
        viewCenterU = json.finiteFloat("view_center_u", .5f).coerceIn(0f, 1f),
        freePose = json.optBoolean("free_pose", false),
        viewCenterV = json.finiteFloat("view_center_v", .5f).coerceIn(0f, 1f),
    )
}

/** A string field, defaulting JSON null or a value of the wrong type. */
private fun JSONObject.stringOrDefault(name: String, default: String): String =
    opt(name) as? String ?: default

/** The number at [name], or [default] when missing, nonnumeric or nonfinite. */
private fun JSONObject.finiteFloat(name: String, default: Float): Float =
    optDouble(name).toFloat().takeIf { it.isFinite() } ?: default

private fun JSONObject.positiveFloat(name: String, default: Float): Float =
    finiteFloat(name, default).takeIf { it > 0f } ?: default

/** A position of 3 or quaternion of 4, defaulting individual invalid components. */
private fun floatArray(json: JSONObject, name: String, size: Int): FloatArray {
    val array = json.optJSONArray(name)
    val out = FloatArray(size)
    if (array == null) {
        if (size == 4) out[3] = 1f
        return out
    }
    for (i in 0 until minOf(size, array.length())) out[i] =
        array.optDouble(i).toFloat().takeIf { it.isFinite() } ?: if (size == 4 && i == 3) 1f else 0f
    if (size == 4 && array.length() < 4) out[3] = 1f
    if (size == 4 && out.all { it == 0f }) out[3] = 1f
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
