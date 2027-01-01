// The composition of one popup sheet, for the menus of a magnifier and for the popups of the
// panels.
package dev.floatdesk.client.pane

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.Pose
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay

/** How often a sheet looks whether its owner is there, in ms. */
private const val OwnerPollMs = 250L

/** What all popup sheets of the scene have in common. */
internal class PopupSheetScene(
    val session: Session,
    val root: Entity,
    val connection: DeskConnection,
    val viewer: AtomicReference<Pose?>,
    val tracking: GrabTracking,
    val submittedSurfaces: SubmittedSurfaces,
    val contacts: MagnifierContacts,
    val curved: Boolean,
)

/**
 * Show [sheet], or hide it and keep the surface if it is null. [first] is the menu that the sheet
 * was laid out for. This must stay in the composition while the workspace is hidden, or the surface
 * would be created again each time.
 *
 * The surface is created ahead of the first menu, as soon as [ownerShown] finds its owner.
 *
 * @param seat the viewer that the sheet is projected for, or null for the head
 * @param ownerId the window of a magnifier, or null for panel popups
 * @param below keys of panes that the sheet must be in front of
 * @param attachedAt a point at the depth of the pane that the menus belong to
 */
@Composable
internal fun PopupSheetPane(
    scene: PopupSheetScene,
    state: PopupSheetState,
    sheet: PopupSheet?,
    first: Long?,
    ownerShown: () -> Boolean,
    seat: Pose? = null,
    ownerId: Long? = null,
    below: Set<String> = emptySet(),
    attachedAt: FloatArray? = null,
) {
    SideEffect { state.layOut(sheet, first) }
    LaunchedEffect(state, scene.curved) {
        if (!scene.curved) return@LaunchedEffect
        while (!ownerShown()) delay(OwnerPollMs)
        state.prepare = true
    }
    DisposableEffect(state, sheet?.pane?.id) {
        onDispose { state.releaseContacts(scene.contacts) }
    }
    WindowMagnifierPanel(
        scene.session,
        scene.root,
        sheet?.pane,
        scene.connection,
        false,
        scene.viewer,
        { scene.tracking.unitsPerMeter },
        scene.tracking,
        scene.submittedSurfaces,
        onReady = {},
        onError = { message -> Log.w("Floatdesk", message) },
        onHover = { side, uv, contact ->
            state.contact(scene.contacts, side, uv, contact, SystemClock.uptimeMillis())
        },
        onPlacement = { _, _ -> },
        onMoving = {},
        topologyKey = state.key,
        projectionMode = scene.curved,
        allowManipulation = false,
        showFrame = false,
        transientSurface = true,
        projectFrame = ownerId == null,
        placementViewer = seat,
        companionOwnerId = ownerId,
        foregroundBelowKeys = below,
        attachedAt = attachedAt,
        sheet = state,
    )
}
