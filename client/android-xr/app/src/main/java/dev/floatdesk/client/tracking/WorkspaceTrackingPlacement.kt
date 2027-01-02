package dev.floatdesk.client.tracking

import android.util.Log
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore
import dev.floatdesk.client.workspace.recoverOrigin
import dev.floatdesk.client.workspace.repairDesktopPlacement
import dev.floatdesk.client.workspace.seatOrigin
import dev.floatdesk.client.workspace.withViewingDistances

/** Own the tracking-quality history and placement recovery for a running XR session. */
internal class WorkspaceTrackingPlacement(private val store: WorkspaceStore) {
    private var guard = TrackingGuard()
    private var recovery = TrackingRecovery()

    fun reacquire() {
        guard = TrackingGuard()
        recovery = TrackingRecovery()
    }

    fun update(
        now: Long,
        candidate: Pose?,
        trackingAvailable: Boolean,
        units: Float,
        angles: () -> FloatArray,
        workspace: () -> WorkspaceFile,
        pendingSeat: () -> String?,
        onWorkspace: (WorkspaceFile) -> Unit,
        onRecovered: () -> Unit,
        onSeated: () -> Unit,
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
        // A system that moves its origin has not moved the wearer. Whatever the distance, the
        // layout
        // keeps its place in the view.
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
        if (trigger != null && !workspace().layouts[workspace().activeLayout].isNullOrEmpty()) {
            val oldUnits = workspace().referenceUnitsPerMeter ?: units
            val before = workspace().layoutOrigin
            val kept = priorViewer != null && trigger != "wake" && trigger != "launch"
            val seated =
                if (priorViewer != null && kept)
                    workspace()
                        .recoverOrigin(
                            Pose(priorViewer.first, priorViewer.second),
                            reference,
                            units,
                            oldUnits,
                        )
                else workspace().seatOrigin(reference, units, oldUnits)
            onWorkspace(seated)
            if (workspace().cursorMapReference == null)
                onWorkspace(workspace().copy(cursorMapReference = reference))
            store.viewerReference = reference
            store.viewerUnitsPerMeter = units
            if (!store.hasLayoutHistory()) store.recordLayout(workspace(), "restore layout")
            onSeated()
            val after = workspace().layoutOrigin
            Log.i(
                "FloatdeskLayout",
                "op=seat_origin trigger=$trigger kept=$kept " +
                    "before=${before?.position?.contentToString()}/${before?.rotation?.contentToString()} " +
                    "after=${after?.position?.contentToString()}/${after?.rotation?.contentToString()}",
            )
        }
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
}
