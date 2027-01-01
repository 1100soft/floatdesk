package dev.floatdesk.client.workspace

import dev.floatdesk.client.input.PinchThresholds
import dev.floatdesk.client.input.ViewFinger
import dev.floatdesk.client.input.ViewGestureSettings

/**
 * A place and an orientation. [position] is x, y, z with y up and -z forward, and [rotation] is a
 * unit quaternion x, y, z, w. Unless a declaration says otherwise it is in the space of the
 * workspace root, in scene units.
 *
 * It is compared by identity of its arrays, because arrays have no value equality. Compare the
 * contents where that matters.
 */
internal data class Pose(
    val position: FloatArray = floatArrayOf(0f, 0f, 0f),
    val rotation: FloatArray = floatArrayOf(0f, 0f, 0f, 1f),
)

/**
 * Where one host screen is placed.
 *
 * Despite their names, the sizes are in scene units, like the pose;
 * [WorkspaceFile.referenceUnitsPerMeter] tells how many make a meter. [hostSourceId] is the output
 * of the host and [logicalMonitorUuid] its identity in the saved file. [viewCenterU] and
 * [viewCenterV] are the point of the image, from 0 to 1, that the curve and the viewing distance
 * refer to. With [freePose] the wearer placed it by hand and it keeps its own distance. [curvature]
 * and [preferredRefreshHz] are saved but not used.
 */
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

/** Saved place of the panel with the basic controls. */
internal data class PanelPlacement(
    val pose: Pose = Pose(floatArrayOf(0f, -0.55f, -1.0f)),
    val widthM: Float = 0.80f,
    val heightM: Float = 0.48f,
)

/**
 * Saved place of a pane that stays in the workspace. [id] is its slot, not a window. With
 * [freePose] the wearer has chosen its depth as well.
 */
internal data class FixedMagnifierPlacement(
    val id: String,
    val pose: Pose,
    val widthM: Float,
    val heightM: Float,
    val freePose: Boolean = false,
)

/**
 * Where the viewer sits in the layout, relative to its origin. [offset] counts in farthest viewing
 * distances, so that it stays right when that distance changes.
 */
internal data class LayoutSeat(
    val offset: List<Float> = listOf(0f, 0f, 1f),
    val rotation: List<Float> = listOf(0f, 0f, 0f, 1f),
) {
    fun position(farthest: Float) = FloatArray(3) { offset[it] * farthest }
}

/**
 * Everything about the workspace that is saved, and a few values that are not, which say so.
 *
 * [layouts] holds the screens of each layout by name. [layoutOrigin] is the point that the whole
 * arrangement turns and moves around, and [layoutSeat] the place of the viewer relative to it.
 * [referenceUnitsPerMeter] is the scale of the scene in which all poses and sizes here were
 * written. [desktopHome] is the pose the desktop returns to, and [unfocusedDesktop] its placement
 * before it was framed on a window. [cursorMapReference] is the viewpoint for which shell panels
 * are curved. The mouse map once used it too, hence the name. [screenSpacing] is the gap between
 * screens in the image, as a share of their size.
 *
 * Change it only by copying. [layouts] is mutable, but no one may modify a map that has been
 * published.
 */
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
    /** Magnifiers without a pin follow the focus of the host. */
    val magnifyFocused: Boolean = true,
    val magnifyWindow: Boolean = false,
    val magnifySystemPanels: Boolean = false,
    val fixedMagnifiers: List<FixedMagnifierPlacement> = emptyList(),
    val systemPanels: List<FixedMagnifierPlacement> = emptyList(),
    val typingQuietMs: Long = 1000,
    val viewDetailDebug: Boolean = true,
    val encoderQuality: Int = 0,
    val encoderMbps: Float = 0f,
    val sharpening: Float = 0f,
    val desktopAudio: Boolean = true,
    val detailTargetFps: Int = 30,
    val showResources: Boolean = true,
    val pinchThresholds: PinchThresholds = PinchThresholds.Default,
    val viewGestures: ViewGestureSettings = ViewGestureSettings(),
    val nearestDistanceM: Float = ViewLayers.DefaultNearestM,
    val farthestDistanceM: Float = ViewLayers.DefaultFarthestM,
    /** Loaded from a file laid out for the fixed 0.9–1.5 m layers; not persisted. */
    val legacyDistances: Boolean = false,
) {
    val layoutModeActive
        get() = layoutMode

    val handMouseActive
        get() = handMouse && !layoutModeActive && !handsOff

    /**
     * The fingers whose pinches on the desktop pan and zoom it. Index and middle do while they are
     * not mouse buttons. The ring finger is no button and is free in either case.
     */
    val viewFingers: Set<ViewFinger>
        get() =
            if (layoutModeActive || handsOff) emptySet()
            else
                buildSet {
                    if (!handMouse) {
                        add(ViewFinger.INDEX)
                        add(ViewFinger.MIDDLE)
                    }
                    if (viewGestures.ringPinch) add(ViewFinger.RING)
                }

    val focusMode
        get() = !layoutModeActive && !handsOff && tapToFocus

    val windowGrabMode
        get() = !layoutModeActive && !handsOff && dragToMove

    fun fistFollowAllowed(suppressed: Boolean) = !handsOff && !suppressed

    fun followRequested(latched: Boolean, holdingFist: Boolean, suppressed: Boolean) =
        latched || (holdingFist && fistFollowAllowed(suppressed))
}

/** The placement of the screen at [index] in the active layout. */
internal fun WorkspaceFile.monitorAt(index: Int): MonitorPlacement? {
    return layouts[activeLayout]?.getOrNull(index)
}
