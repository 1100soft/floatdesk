package dev.floatdesk.client.pane

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.xr.runtime.Session
import androidx.xr.scenecore.Entity
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.workspace.Pose
import java.util.concurrent.atomic.AtomicReference

/**
 * A pane whose child windows are to be shown. [rootKey] is the magnifier or shell pane that it goes
 * back to, and [assigned] the windows that already have a pane below that root.
 */
private data class PopupOwner(
    val key: String,
    val pane: MagnifiedWindow,
    val rootKey: String,
    val assigned: MutableSet<Long>,
)

/**
 * The menus, popups and dialogs that belong to a shown pane, each in its own pane next to its
 * parent.
 *
 * A detached child becomes an owner itself, so the list grows while it is worked through. Children
 * are placed from the submitted geometry of the parent, and wait until it has been shown.
 *
 * With [popupSheets] the attached children of a magnifier are on its sheet instead, see
 * [WorkspaceMagnifierMenus]. Windows that are or were in [shellIds] get their panes from
 * [WorkspaceShellPanels].
 */
@Composable
internal fun WorkspaceCompanionPanes(
    session: Session,
    magnifierRoot: Entity,
    connection: DeskConnection,
    submittedSurfaces: SubmittedSurfaces,
    submittedPaneRevision: Int,
    renderedFixed: List<Pair<String, MagnifiedWindow>>,
    renderedSystem: List<MagnifiedWindow>,
    systemInfo: WorkspaceInfo?,
    fixedViewer: Pose,
    magnifierViewer: AtomicReference<Pose?>,
    viewHalfAngles: AtomicReference<FloatArray>,
    handTracking: GrabTracking,
    magnifierHands: MagnifierContacts,
    sphericalWarp: Boolean,
    popupSheets: Boolean,
) {
    // A closing menu can leave the list of shell windows before it leaves the panel's capture.
    val shellIds = remember { mutableSetOf<Long>() }
    systemInfo?.systemWindows?.forEach { shellIds.add(it.id) }
    val submissions =
        remember(submittedPaneRevision) {
            submittedSurfaces.visiblePanes().associateBy { it.key }
        }
    val owners =
        (renderedFixed + renderedSystem.map { PaneKeys.system(it.id) to it })
            .sortedBy { (_, pane) -> pane.layerDistanceM }
            .map { (key, pane) -> PopupOwner(key, pane, key, mutableSetOf(pane.id)) }
            .toMutableList()
    var ownerIndex = 0
    while (ownerIndex < owners.size) {
        val (ownerKey, requestedOwner, rootKey, assignedPopups) = owners[ownerIndex++]
        key("popup-owner", ownerKey) {
            val submittedOwner =
                submissions[PaneKeys.submitted(ownerKey, requestedOwner.id)]?.takeIf {
                    it.geometry.id == requestedOwner.id
                }
            val ownerId = requestedOwner.id
            val onSheet = popupSheets && ownerKey == rootKey && !PaneKeys.isSystem(ownerKey)
            val popups =
                childPaneOrder(
                        ownerId,
                        if (submittedOwner == null) emptyList()
                        else connection.windowCaptures.popups(ownerId),
                    )
                    .filter { p ->
                        p.id !in shellIds && (!onSheet || p.detached) && assignedPopups.add(p.id)
                    }
            var priorStack by remember(ownerId) { mutableStateOf(emptyList<Long>()) }
            val currentStack = popups.map { it.id }
            if (currentStack != priorStack) {
                Log.i("Floatdesk", "companion stack owner=$ownerId bottomToTop=$currentStack")
                SideEffect { priorStack = currentStack }
            }
            var retainedSlots by remember { mutableStateOf(emptyList<Long?>()) }
            val slots = retainedChildSlots(retainedSlots, popups.map { it.id })
            SideEffect { retainedSlots = slots }
            val visibleParents = mutableMapOf(ownerId to submittedOwner)
            val byId = popups.associateBy { it.id }
            val slotById = slots.withIndex().associate { (slot, id) -> id to slot }
            val order =
                popups.map { slotById.getValue(it.id) } + slots.indices.filter { slots[it] == null }
            val siblingIndices =
                popups
                    .groupBy { it.transientFor ?: ownerId }
                    .values
                    .flatMap { siblings ->
                        siblings.mapIndexed { index, popup -> popup.id to index }
                    }
                    .toMap()
            val siblingRanges = mutableMapOf<Long, Float>()
            for (slot in order) key(slot) {
                val popup = byId[slots[slot]]
                val parentId = popup?.transientFor ?: ownerId
                val parentSubmission =
                    visibleParents[parentId]
                        ?: submissions[PaneKeys.menu(parentId, rootKey)].takeIf { onSheet }
                val placement = popup?.let {
                    companionPanePlacement(
                        ownerKey,
                        submittedOwner,
                        parentSubmission,
                        it,
                        siblingIndices.getValue(it.id),
                        fixedViewer,
                        viewHalfAngles.get(),
                        handTracking.desktopSphereRadius,
                    )
                }
                val far = placement?.far == true
                val pane =
                    placement?.pane?.let { placed ->
                        val (stacked, range) =
                            companionStackPane(placed, fixedViewer, siblingRanges[parentId])
                        siblingRanges[parentId] = range
                        stacked
                    }
                LaunchedEffect(popup?.id, far) {
                    if (popup != null)
                        Log.i(
                            "Floatdesk",
                            "child pane owner=$ownerId child=${popup.id} parent=$parentId far=$far detached=${popup.detached} slot=$slot",
                        )
                }
                val name = PaneKeys.emptySlot(ownerKey, slot)
                val topologyKey = popup?.let { PaneKeys.menu(it.id, rootKey) }
                DisposableEffect(name, topologyKey) {
                    onDispose { topologyKey?.let(magnifierHands::release) }
                }
                val actual =
                    topologyKey?.let(submissions::get)?.takeIf { it.geometry.id == pane?.id }
                if (actual != null) {
                    visibleParents[actual.geometry.id] = actual
                    if (popup?.detached == true)
                        owners.add(
                            PopupOwner(
                                PaneKeys.detached(topologyKey),
                                actual.geometry,
                                rootKey,
                                assignedPopups,
                            )
                        )
                }
                WindowMagnifierPanel(
                    session,
                    magnifierRoot,
                    pane,
                    connection,
                    false,
                    magnifierViewer,
                    { handTracking.unitsPerMeter },
                    handTracking,
                    submittedSurfaces,
                    onReady = {},
                    onError = { message -> Log.w("Floatdesk", message) },
                    onHover = { side, uv, contact ->
                        magnifierHands.update(
                            topologyKey ?: name,
                            side,
                            uv,
                            pane?.id,
                            now = SystemClock.uptimeMillis(),
                            beamContact = contact,
                        )
                    },
                    onPlacement = { _, _ -> },
                    onMoving = {},
                    topologyKey = topologyKey,
                    projectionMode = sphericalWarp,
                    captureId = if (popup?.detached == true) popup.id else ownerId,
                    regionId = popup?.id?.takeUnless { popup.detached },
                    allowManipulation = false,
                    showFrame = false,
                    transientSurface = true,
                    projectFrame = false,
                    placementViewer = fixedViewer,
                    companionOwnerId = ownerId,
                    attachedAt = submittedOwner?.let { (it.attached ?: it.geometry).pose.position },
                )
            }
        }
    }
}
