package dev.floatdesk.client.pane

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import dev.floatdesk.client.media.VideoCompositor
import dev.floatdesk.client.net.DeskConnection

/** Reuse the desktop's compositor, geometry and input. No additional scene surface. */
@Composable
internal fun InPlaceWindowDetail(
    connection: DeskConnection,
    id: Long?,
    onReady: () -> Unit,
    onError: (String) -> Unit,
) {
    val ready = rememberUpdatedState(onReady)
    val failed = rememberUpdatedState(onError)
    LaunchedEffect(connection, id) {
        if (id == null) return@LaunchedEffect
        keepPatchRunning(connection::windowRenderer) { video, attempt ->
            startPatch(connection, video, id, attempt, { ready.value() }) { failed.value(it) }
        }
    }
}

/**
 * Show window [id] on the desktop that [video] draws. The log tells whether the patch appeared,
 * because a patch that is missing looks like one that was never asked for.
 */
private fun startPatch(
    connection: DeskConnection,
    video: VideoCompositor,
    id: Long,
    attempt: PatchAttempt,
    onReady: () -> Unit,
    onError: (String) -> Unit,
): AutoCloseable? {
    val main = Handler(Looper.getMainLooper())
    val started = SystemClock.elapsedRealtime()
    var live = true
    fun fail(message: String) {
        if (!live) return
        attempt.failed = true
        onError(message)
    }
    val output =
        try {
            video.windowDestination {
                main.post {
                    if (live) {
                        attempt.shown = true
                        val took = SystemClock.elapsedRealtime() - started
                        Log.i("Floatdesk", "desktop patch shown id=$id after=${took}ms")
                        onReady()
                    }
                }
            }
        } catch (e: Exception) {
            fail(e.message ?: "Window detail unavailable")
            return null
        }
    val late = Runnable {
        if (live && !attempt.shown && !attempt.failed)
            Log.w("Floatdesk", "desktop patch missing id=$id after=${LateMs}ms")
    }
    main.postDelayed(late, LateMs)
    val stream =
        connection.windowCaptures.attach(
            id,
            output.surface,
            { if (live) onReady() },
            ::fail,
            output,
        )
    return AutoCloseable {
        live = false
        main.removeCallbacks(late)
        stream.close()
        output.clear()
    }
}

/** A patch normally appears within half a second. */
private const val LateMs = 2_000L
