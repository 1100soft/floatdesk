// Asks the system's renderer whether it still accepts this app's changes, before each new shape.
package dev.floatdesk.client.surface

import java.lang.reflect.InvocationTargetException

/**
 * The picture is drawn by a renderer in the system's process. When it rejects one change, it
 * processes nothing more from this app, but does not say so. The next new shape registers a buffer,
 * gets the stored error as its answer, and SceneCore's library aborts the process. See
 * `docs/xr-crash-routes.md`.
 *
 * [rejected] gets that answer first. It offers a piece of memory with a wrong size, which the
 * renderer always refuses: with a remark about the size while all is well, and with the stored
 * error after a rejection. Here both are ordinary exceptions. Nothing is registered.
 *
 * Only an answer that differs from an earlier healthy one counts as a rejection. If the renderer
 * cannot be reached or answers in another way, [report] says so once and nothing is held back.
 *
 * [watch] also asks in every frame for a while after a native object was created, so that the log
 * shows within one frame when the rejection came, and not only before which shape.
 *
 * One object belongs to one session, like the renderer's connection. All calls run on main and wait
 * for the other process, so the time they take is reported every [ReportMs].
 */
internal class RendererCheck(
    private val runtimes: () -> List<Any>,
    /** A file descriptor of shared memory with [MemoryBytes] bytes, as the bridge takes it. */
    private val memory: () -> Any,
    private val report: (String, Throwable?) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var register: (() -> Unit)? = null
    private var healthyAt: Long? = null
    private var stopped = false
    private var unusable = false
    private var failureReported = false

    private var asked = 0
    private var totalNanos = 0L
    private var longestNanos = 0L
    private var reportedAt = nanoTime()

    /** Whether the renderer has stopped. Once true it stays true, because that is final. */
    fun rejected(): Boolean {
        if (stopped || unusable) return stopped
        val call =
            try {
                register ?: findRegister().also { register = it }
            } catch (failure: Exception) {
                // The renderer may not be there yet, so the next shape tries again.
                reportOnce("The renderer cannot be checked before shapes.", failure)
                return false
            }
        val started = nanoTime()
        val answer =
            try {
                call()
                null
            } catch (failure: InvocationTargetException) {
                failure.targetException
            }
        val now = nanoTime()
        measure(started, now)
        judge(answer, now)
        return stopped
    }

    /** Ask at [now] if a native object was created in the last [WatchMs]. Both in uptime. */
    fun watch(now: Long, createdAt: Long? = NativeJournal.createdAt) {
        if (createdAt != null && now - createdAt in 0..WatchMs) rejected()
    }

    private fun judge(answer: Throwable?, now: Long) {
        val healthy = healthyAt
        if (answer == null) {
            // Asking again would register more memory each time.
            unusable = true
            report("The renderer accepted the wrong size. It is not checked any more.", null)
        } else if (SizeRemark in answer.message.orEmpty()) {
            if (healthy == null) report("Renderer check works: ${answer.message}", null)
            healthyAt = now
        } else if (healthy != null && answer.javaClass.simpleName == ServiceError) {
            stopped = true
            val detail =
                "reason=\"${answer.message}\" healthy_ms_ago=${(now - healthy) / 1_000_000} " +
                    "shapes=[${NativeJournal.latestShapes().joinToString("; ")}]"
            NativeJournal.record(NativeTag("renderer"), "rejected", detail)
            report("The renderer has stopped. No more shapes are sent. $detail", answer)
        } else reportOnce("The renderer check got an unknown answer.", answer)
    }

    private fun reportOnce(message: String, failure: Throwable) {
        if (failureReported) return
        failureReported = true
        report(message, failure)
    }

    private fun measure(started: Long, now: Long) {
        asked++
        totalNanos += now - started
        longestNanos = maxOf(longestNanos, now - started)
        if (now - reportedAt < ReportMs * 1_000_000) return
        report(
            "Renderer check: $asked times, ${totalNanos / asked / 1000} µs on average, " +
                "${longestNanos / 1000} µs at most",
            null,
        )
        reportedAt = now
        asked = 0
        totalNanos = 0L
        longestNanos = 0L
    }

    /** From SceneCore's renderer to the bridge of the system's extension library. */
    private fun findRegister(): () -> Unit {
        val connection = publicCall(sceneCoreRenderer(runtimes()), "getRendererConnection")
        val system =
            publicCall(publicCall(connection, "getConnectionHandle"), "getUnderlyingObject")
        val bridge = privateField(system, "mSplitEngineSharedMemoryBridge")
        val method =
            bridge.javaClass.methods.first {
                it.name == "registerBuffer" && it.parameterCount == 2
            }
        val descriptor = memory()
        return { method.invoke(bridge, descriptor, StatedBytes) }
    }

    internal companion object {
        const val MemoryBytes = 4096
        /** Less than there is, so that the memory would be safe to use if it were accepted. */
        const val StatedBytes = 1
        const val SizeRemark = "does not match expected size"
        /** Android's exception for an error that a service returns. Apps cannot name the type. */
        const val ServiceError = "ServiceSpecificException"
        const val ReportMs = 60_000L
        /** Rejections have followed the creation of an object by up to about this time. */
        const val WatchMs = 1_500L
    }
}
