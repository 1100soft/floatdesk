// Recovery boundaries for SDK coordinate conversions in the gesture loop.
package dev.floatdesk.client.tracking

import android.util.Log
import java.util.concurrent.CancellationException

/** A SceneCore coordinate conversion failed while sampling the current gesture frame. */
internal class GestureFrameConversionFailure(cause: Exception) : RuntimeException(cause)

/** Wrap only SDK coordinate operations, keeping unrelated errors and cancellation visible. */
internal inline fun <T> frameConversion(convert: () -> T): T =
    try {
        convert()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        throw GestureFrameConversionFailure(error)
    }

/** Discard a frame whose conversion failed, after releasing input owned by that frame loop. */
internal inline fun <T> recoverGestureFrame(
    onSkipped: () -> Unit,
    sample: () -> T,
): T? =
    try {
        sample()
    } catch (error: GestureFrameConversionFailure) {
        Log.w("Floatdesk", "Gesture frame skipped: coordinate conversion failed", error.cause)
        onSkipped()
        null
    }

/** Optional tracking resource acquisition may fail during resume; cancellation still propagates. */
internal inline fun <T> trackingResult(acquire: () -> T): Result<T> =
    runCatching(acquire).onFailure { if (it is CancellationException || it is Error) throw it }
