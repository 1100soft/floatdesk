package dev.floatdesk.client.desktop

import android.view.Surface
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.PixelDensity
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.input.PointerControl
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.MagnifierRayDrag
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore
import java.util.concurrent.atomic.AtomicReference

/**
 * What every desktop of the scene works with.
 *
 * [workspace], [handInputAllowed], [controlsOpen] and [preview] always hold the values of the
 * latest composition, so a frame loop or an input callback that was started earlier does not act on
 * old ones. [viewer] is the head pose in the space of the workspace root, or null while it is
 * unknown.
 */
internal class DesktopScope(
    val connection: DeskConnection,
    val store: WorkspaceStore,
    val submittedSurfaces: SubmittedSurfaces,
    val pointerControl: PointerControl,
    val handTracking: GrabTracking,
    val viewer: AtomicReference<Pose?>,
    val density: Density,
    val pixelDensity: PixelDensity,
    val workspace: State<WorkspaceFile>,
    val handInputAllowed: State<Boolean>,
    val controlsOpen: State<Boolean>,
    /** How the first desktop appears during a zoom, or null outside one. */
    val preview: State<DesktopPreview?>,
    /** Take over an edited workspace. Saving it is a separate step. */
    val onWorkspace: (WorkspaceFile) -> Unit,
    /** Tell the workspace whether the wearer is moving or resizing something. */
    val onManipulate: (Boolean) -> Unit,
    /** Report the entity that all poses of the workspace are relative to. */
    val onDeskRoot: (Entity) -> Unit,
)

/**
 * The state of the native surface and of one-handed edits of the desktop at [index].
 *
 * The input callback, the frame loop and the surface callbacks share it, all on the main thread.
 * Only [frozen] is Compose state, because only it is read while composing.
 */
internal class DesktopMonitorState(val index: Int) {
    /** The surface the video decoder of this desktop draws on. */
    val surface = AtomicReference<Surface?>(null)

    /** The still image that stands in for the video during a two-handed grab. */
    var frozen by mutableStateOf<FrozenMonitor?>(null)

    /** True while a corner handle is held. */
    var resizing = false

    /** True while one hand moves the desktop. */
    var moving = false

    /** When the current one-handed edit began, from `SystemClock.uptimeMillis`. */
    var gestureAt = 0L

    /** The size at the start of a resize, in scene units. */
    var resizeStartWidth = 1f
    var resizeStartHeight = 1f

    /** The placement changed in a way that the native shape has to follow at once. */
    var geometryPending = false

    val drag = MagnifierRayDrag()

    /** The hand that holds [drag]: `LEFT` or `RIGHT`. */
    var dragHand: String? = null

    /** A point on the desktop that was pinched before the hand was tracked. */
    var dragPending: FloatArray? = null

    /** Forget the one-handed drag. The caller decides whether [moving] ends too. */
    fun clearDrag() {
        dragHand = null
        dragPending = null
        drag.clear()
    }

    /**
     * Let the desktop follow [hand] from now on. [local] is the held point in the space of the
     * desktop. The other positions are in the space of the workspace root.
     */
    fun beginDrag(
        placement: MonitorPlacement,
        local: FloatArray,
        side: String?,
        hand: FloatArray?,
        head: Pose,
        unitsPerMeter: Float,
    ) {
        val contact = transformPoint(placement.pose, local)
        val pane =
            MagnifiedWindow(
                0,
                placement.pose,
                placement.physicalWidthM,
                placement.physicalHeightM,
                placement.pixelWidth,
                placement.pixelHeight,
                units = unitsPerMeter,
            )
        drag.begin(
            pane,
            head,
            head.position,
            subtract(contact, head.position),
            contact,
            hand,
        )
        dragHand = side
    }
}
