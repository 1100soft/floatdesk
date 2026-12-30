// Empties the command queue of the renderer copy that SceneCore runs inside this app.
package dev.floatdesk.client.surface

import java.lang.reflect.InvocationTargetException

/**
 * SceneCore 1.0.0 turns every native change into commands for a Filament engine in this process,
 * but the picture is drawn by another process, so nothing here regularly hands those commands on.
 * They stay in a buffer of 3 MB with another 3 MB behind it. A new desktop shape adds about 600
 * bytes. After some 10,000 shapes the next command is written past the end and the process dies
 * with a SIGSEGV in the shape setter. If something else flushes the queue between 3 and 6 MB, it
 * aborts with `Backend CommandStream overflow` instead. See `docs/xr-crash-routes.md`.
 *
 * The renderer has a public flush, but SceneCore keeps the renderer to itself, so it is looked up
 * in [runtimes], the runtimes of the session. A newer SceneCore may name things differently. Then
 * [report] says so once, nothing is flushed and the app otherwise works as before.
 *
 * All calls run on main, like every other native change.
 */
internal class RendererQueue(
    private val runtimes: () -> List<Any>,
    private val idle: (Long) -> Boolean,
    private val report: (String, Throwable?) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var flush: (() -> Unit)? = null
    private var failureReported = false
    private var flushedAt: Long? = null

    /**
     * Flush if it is time for it at [now], in uptime milliseconds. Call it often while the app is
     * resumed, and never while it is paused. It waits for open surface transactions, but not for
     * longer than [LatestMs].
     */
    fun pump(now: Long) {
        val last = flushedAt ?: now.also { flushedAt = it }
        val waited = now - last
        if (waited < IntervalMs || waited < LatestMs && !idle(now)) return
        flushedAt = now
        try {
            val call = flush ?: findFlush().also { flush = it }
            val started = nanoTime()
            NativeJournal.native(NativeTag("renderer"), "queue-flush", block = call)
            val took = (nanoTime() - started) / 1_000_000
            if (took >= SlowMs) report("Renderer queue flush took $took ms after $waited ms", null)
        } catch (failure: Exception) {
            // The renderer may not be there yet, so the next interval tries again.
            flush = null
            if (failureReported) return
            failureReported = true
            val cause = (failure as? InvocationTargetException)?.targetException ?: failure
            report("The renderer queue cannot be flushed. Long sessions will crash.", cause)
        }
    }

    private fun findFlush(): () -> Unit {
        val runtime = runtimes().first { it.javaClass.simpleName == "SpatialRenderingRuntime" }
        val renderer =
            runtime.javaClass
                .getDeclaredField("renderer")
                .apply { isAccessible = true }
                .get(runtime)!!
        val view = renderer.javaClass.getMethod("getView").invoke(renderer)!!
        val method = view.javaClass.getMethod("flushAndWait")
        return { method.invoke(view) }
    }

    internal companion object {
        /** Short, so that each flush has little to do and main waits only briefly. */
        const val IntervalMs = 2_000L
        const val LatestMs = 30_000L
        const val SlowMs = 8L
    }
}
