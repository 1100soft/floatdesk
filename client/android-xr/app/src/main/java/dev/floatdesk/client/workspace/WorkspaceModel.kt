package dev.floatdesk.client.workspace

import dev.floatdesk.client.input.PinchThresholds

internal data class Pose(
    val position: FloatArray = floatArrayOf(0f, 0f, 0f),
    val rotation: FloatArray = floatArrayOf(0f, 0f, 0f, 1f),
)

internal data class MonitorPlacement(
    val logicalMonitorUuid: String,
    val hostSourceId: String,
    val pose: Pose,
    val physicalWidthM: Float,
    val physicalHeightM: Float,
    val curvature: Float,
    val pixelWidth: Int,
    val pixelHeight: Int,
    val preferredRefreshHz: Int,
    val viewCenterU: Float = .5f,
    val viewCenterV: Float = .5f,
    val freePose: Boolean = false,
)

internal data class PanelPlacement(
    val pose: Pose = Pose(floatArrayOf(0f, -0.55f, -1.0f)),
    val widthM: Float = 0.80f,
    val heightM: Float = 0.48f,
)

internal data class FixedMagnifierPlacement(
    val id: String,
    val pose: Pose,
    val widthM: Float,
    val heightM: Float,
    val freePose: Boolean = false,
)

internal data class LayoutSeat(
    val offset: List<Float> = listOf(0f, 0f, 1f),
    val rotation: List<Float> = listOf(0f, 0f, 0f, 1f),
) {
    fun position(farthest: Float) = FloatArray(3) { offset[it] * farthest }
}

internal data class WorkspaceFile(
    val schemaVersion: Int = 1,
    val activeLayout: String = "Desk",
    val layouts: MutableMap<String, MutableList<MonitorPlacement>> = mutableMapOf(),
    val control: PanelPlacement = PanelPlacement(),
    val sphericalWarp: Boolean = false,
    val handMouse: Boolean = false,
    val wakeMac: String = "",
    val reverseHandScroll: Boolean = true,
    /** One- and two-hand manipulation are both available while layout is open; not persisted. */
    val layoutMode: Boolean = false,
    val desktopReference: Boolean = false,
    val referencePlacement: FixedMagnifierPlacement? = null,
    val layoutOrigin: Pose? = null,
    val layoutSeat: LayoutSeat = LayoutSeat(),
    val desktopHome: Pose? = null,
    val unfocusedDesktop: MonitorPlacement? = null,
    val cursorMapReference: Pose? = null,
    val screenSpacing: Float = 0f,
    val referenceUnitsPerMeter: Float? = null,
    val tapToFocus: Boolean = true,
    val dragToMove: Boolean = true,
    val dragGridColumns: Int = 0,
    val dragGridRows: Int = 0,
    val handsOff: Boolean = false,
    val cursorRemap: Boolean = true,
    val gazeToFocus: Boolean = false,
    val aimToMagnify: Boolean = false,
    val magnifyWindow: Boolean = false,
    val magnifySystemPanels: Boolean = false,
    val fixedMagnifiers: List<FixedMagnifierPlacement> = emptyList(),
    val systemPanels: List<FixedMagnifierPlacement> = emptyList(),
    val typingQuietMs: Long = 1000,
    val viewDetailDebug: Boolean = true,
    val encoderQuality: Int = 0,
    val encoderMbps: Float = 0f,
    val sharpening: Float = 0f,
    val detailTargetFps: Int = 30,
    val showResources: Boolean = true,
    val pinchThresholds: PinchThresholds = PinchThresholds.Default,
    val nearestDistanceM: Float = ViewLayers.DefaultNearestM,
    val farthestDistanceM: Float = ViewLayers.DefaultFarthestM,
    /** Loaded from a file laid out for the fixed 0.9–1.5 m layers; not persisted. */
    val legacyDistances: Boolean = false,
) {
    val layoutModeActive
        get() = layoutMode

    val handMouseActive
        get() = handMouse && !layoutModeActive && !handsOff

    val focusMode
        get() = !layoutModeActive && !handsOff && tapToFocus

    val windowGrabMode
        get() = !layoutModeActive && !handsOff && dragToMove

    fun fistFollowAllowed(suppressed: Boolean) = !handsOff && !suppressed

    fun followRequested(latched: Boolean, holdingFist: Boolean, suppressed: Boolean) =
        latched || (holdingFist && fistFollowAllowed(suppressed))
}

internal fun WorkspaceFile.monitorAt(index: Int): MonitorPlacement? {
    return layouts[activeLayout]?.getOrNull(index)
}
