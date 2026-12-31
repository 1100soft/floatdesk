package dev.floatdesk.client.surface

import android.os.Handler
import android.os.SystemClock
import android.util.Log

/**
 * The one gate through which the app creates, changes and retires native surfaces and meshes.
 *
 * SceneCore has a single command queue for all of them, and submitting several changes close
 * together is a known crash route (`docs/xr-crash-routes.md`). Every method runs on main. A `try…`
 * method returns false when it is not the caller's turn yet, and the caller asks again next frame.
 * While the headset is too hot ([paused]) nothing new is submitted, but retirements go on. The same
 * holds once the system's renderer has stopped ([rejected]), because the next shape would abort the
 * process.
 */
internal class NativeSubmissionGate(
    private val main: Handler,
    private val paused: () -> Boolean,
    /** Whether optional rendering is reduced, which doubles the pause between two meshes. */
    private val limited: () -> Boolean,
    /** Asks the renderer, so it is called only when a submission is otherwise due. */
    private val rejected: () -> Boolean,
) {
    val transactions = VideoSurfaceTransactions()
    private val meshes = NativeMeshBudget()
    private val auxiliary =
        NativeSurfaceSubmission(
            transactions,
            { submit -> tryMeshUpdate(0L, submit) },
            { SystemClock.uptimeMillis() },
        )
    private var nextOversizedLog = 0L

    private val retireSurfaces =
        object : Runnable {
            override fun run() {
                if (transactions.pumpRetirements(SystemClock.uptimeMillis()))
                    main.postDelayed(this, RetirementPollMs)
            }
        }

    /** Run [retire] as a surface transaction of its own, once it is its turn. */
    fun queueRetirement(tag: NativeTag, retire: () -> Unit) {
        NativeJournal.record(tag, "queued", "operation=retire")
        transactions.enqueueRetirement { ticket ->
            NativeJournal.record(
                tag,
                "started",
                "ticket=$ticket operation=retire",
            )
            try {
                retire()
            } catch (failure: Exception) {
                Log.w("Floatdesk", "Video surface retirement failed", failure)
            } finally {
                NativeJournal.record(
                    tag,
                    "settled",
                    "ticket=$ticket reason=retired settle_ms=${VideoSurfaceTransactions.SettleMs}",
                )
            }
        }
        if (!main.hasCallbacks(retireSurfaces)) main.post(retireSurfaces)
    }

    /** Let an arriving child become visible before replacing a desktop cutout mesh. */
    fun deferMeshUpdates() {
        meshes.deferUntil(SystemClock.uptimeMillis() + VideoSurfaceTransactions.SettleMs)
    }

    /**
     * Mesh replacements share one SceneCore command queue, even across different video decoders.
     * [uploadBytes] is the size of the new mesh, or 0 if it is known to be small.
     */
    fun tryMeshUpdate(uploadBytes: Long, submit: () -> Boolean): Boolean {
        val now = SystemClock.uptimeMillis()
        if (paused()) return false
        if (!NativeMeshBudget.accepts(uploadBytes) && now >= nextOversizedLog) {
            nextOversizedLog = now + 1000L
            Log.w(
                "Floatdesk",
                "Native mesh upload deferred bytes=$uploadBytes limit=${NativeMeshBudget.MaxUploadBytes}",
            )
        }
        return meshes.trySubmit(
            now,
            if (limited()) LimitedMeshIntervalMs else MeshIntervalMs,
            uploadBytes,
        ) {
            !rejected() && submit()
        }
    }

    /** A mesh update that also waits until no surface transaction is open. */
    fun tryIdleMeshUpdate(submit: () -> Boolean): Boolean {
        if (!transactions.isIdle(SystemClock.uptimeMillis())) return false
        return tryMeshUpdate(0L, submit)
    }

    /**
     * Serialize non-video surfaces with the shared native mesh gate and surface settle interval.
     */
    fun tryAuxiliarySurface(tag: NativeTag, target: String, submit: () -> Unit): Boolean =
        !paused() && auxiliary.trySubmit(tag, target, submit)

    /**
     * Pace guide-model allocations through the same gate as surfaces without extending their
     * current 80 ms cadence.
     */
    fun tryAuxiliaryModel(tag: NativeTag, target: String, submit: () -> Unit): Boolean =
        !paused() &&
            auxiliary.trySubmit(
                tag,
                target,
                submit,
                VideoSurfaceTransactions.ModelAllocationIntervalMs,
            )

    private companion object {
        const val RetirementPollMs = 32L
        const val MeshIntervalMs = 32L
        const val LimitedMeshIntervalMs = 64L
    }
}
