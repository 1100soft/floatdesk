package dev.floatdesk.client.tracking

import android.util.Log
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.RoomClock
import dev.floatdesk.client.workspace.RoomPlacement
import dev.floatdesk.client.workspace.RoomView
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore
import dev.floatdesk.client.workspace.nearlyAt
import dev.floatdesk.client.workspace.recoverOrigin
import dev.floatdesk.client.workspace.repairDesktopPlacement
import dev.floatdesk.client.workspace.resetDesktopAroundSeat
import dev.floatdesk.client.workspace.returnedTo
import dev.floatdesk.client.workspace.withViewingDistances

/** How often the place in the room is taken, and how old the saved one may get, in milliseconds. */
private const val RememberMs = 1_000L
private const val SaveMs = 60_000L

/** Own the tracking-quality history and placement recovery for a running XR session. */
internal class WorkspaceTrackingPlacement(
    private val store: WorkspaceStore,
    private val clock: () -> RoomClock,
) {
    private var guard = TrackingGuard()
    private var recovery = TrackingRecovery()
    private var remembered: RoomPlacement? = null
    private var rememberedAt = 0L
    private var saved: RoomPlacement? = null

    fun reacquire() {
        guard = TrackingGuard()
        recovery = TrackingRecovery()
    }

    /**
     * Take the head of this frame, [candidate] in desk space and [room] in the room. Returns
     * whether it is reliable. `onSeated` tells whether the layout was put in front of the wearer.
     */
    fun update(
        now: Long,
        candidate: Pose?,
        room: Pose?,
        trackingAvailable: Boolean,
        units: Float,
        angles: () -> FloatArray,
        workspace: () -> WorkspaceFile,
        pendingSeat: () -> String?,
        onWorkspace: (WorkspaceFile) -> Unit,
        onRecovered: () -> Unit,
        onSeated: (Boolean) -> Unit,
    ): Boolean {
        val reliable =
            guard.update(
                now,
                candidate?.takeIf { trackingAvailable }?.position,
                candidate?.rotation,
                units,
            )
        if (!reliable) {
            recovery.update(now, false, null, null, units)
            return false
        }
        val reference =
            candidate?.let { Pose(it.position.copyOf(), it.rotation.copyOf()) } ?: return reliable
        val usableWorkspace = workspace().repairDesktopPlacement(reference, angles(), units)
        if (usableWorkspace !== workspace()) {
            onWorkspace(usableWorkspace)
            store.viewerReference = reference
            store.viewerUnitsPerMeter = units
            store.save(workspace())
            store.recordLayout(workspace(), "recover invalid desktop placement")
            onRecovered()
            Log.w("Floatdesk", "Recovered invalid desktop placement")
        }
        // A system that moves its origin has not moved the wearer. So the layout keeps its place in
        // the view, whatever the distance.
        val lastViewer = recovery.last
        val jumpedFrom =
            recovery.update(
                now,
                true,
                reference.position,
                reference.rotation,
                units,
                guard.onlyPaused,
            )
        val priorViewer = if (pendingSeat() == "xr_origin_change") lastViewer else jumpedFrom
        val trigger = pendingSeat() ?: if (priorViewer != null) "tracking_loss" else null
        val view = room?.let { RoomView(reference, it, units) }
        if (trigger != null && !workspace().layouts[workspace().activeLayout].isNullOrEmpty()) {
            val before = workspace().layoutOrigin
            val fresh = trigger == "wake" || trigger == "launch"
            val seat = workspace().seated(reference, units, priorViewer.takeIf { !fresh }, view)
            onWorkspace(seat.workspace)
            if (workspace().cursorMapReference == null)
                onWorkspace(workspace().copy(cursorMapReference = reference))
            store.viewerReference = reference
            store.viewerUnitsPerMeter = units
            if (!store.hasLayoutHistory()) store.recordLayout(workspace(), "restore layout")
            onSeated(seat.place == SeatPlace.FRONT)
            val after = workspace().layoutOrigin
            Log.i(
                "FloatdeskLayout",
                "op=seat_origin trigger=$trigger place=${seat.place} before=${before.text()} " +
                    "after=${after.text()} room=${after?.let { view?.toRoom(it) }.text()} " +
                    "was=${remembered?.origin.text()}",
            )
        }
        if (pendingSeat() == null && view != null) remember(now, view, workspace().layoutOrigin)
        store.viewerReference = reference
        store.viewerUnitsPerMeter = units
        if (workspace().legacyDistances && pendingSeat() == null) {
            onWorkspace(
                workspace()
                    .withViewingDistances(ViewLayers.DefaultNearestM, ViewLayers.DefaultFarthestM)
                    .copy(legacyDistances = false)
            )
            ViewLayers.configure(workspace().nearestDistanceM, workspace().farthestDistanceM)
            store.save(workspace())
        }
        return reliable
    }

    private class Seat(val workspace: WorkspaceFile, val place: SeatPlace)

    /**
     * This layout where it belongs for a wearer at [head]. With a [priorViewer] it keeps its place
     * in the view, otherwise its place in the room if that will do, and else it goes in front.
     */
    private fun WorkspaceFile.seated(
        head: Pose,
        units: Float,
        priorViewer: Pair<FloatArray, FloatArray>?,
        view: RoomView?,
    ): Seat {
        val oldUnits = referenceUnitsPerMeter ?: units
        if (priorViewer != null) {
            val prior = Pose(priorViewer.first, priorViewer.second)
            return Seat(recoverOrigin(prior, head, units, oldUnits), SeatPlace.VIEW)
        }
        val front = resetDesktopAroundSeat(head, units, oldUnits)
        val place = remembered ?: store.loadRoomPlacement()?.also { remembered = it }
        val returned =
            if (place == null || view == null) null
            else returnedTo(place, clock(), view, front, oldUnits)
        return if (returned != null) Seat(returned, SeatPlace.ROOM)
        else Seat(front, SeatPlace.FRONT)
    }

    /** Keep the place of the [origin] in the room, and save it when it changes or gets old. */
    private fun remember(now: Long, view: RoomView, origin: Pose?) {
        if (origin == null || now - rememberedAt < RememberMs) return
        rememberedAt = now
        val place = RoomPlacement(view.toRoom(origin), clock())
        remembered = place
        val last = saved
        if (
            last != null &&
                place.origin.nearlyAt(last.origin) &&
                place.clock.elapsed - last.clock.elapsed < SaveMs
        )
            return
        saved = place
        store.saveRoomPlacement(place)
    }

    private fun Pose?.text() =
        this?.run { "${position.contentToString()}/${rotation.contentToString()}" }
}

/** What the place of a seated layout was taken from. */
internal enum class SeatPlace {
    VIEW,
    ROOM,
    FRONT,
}
