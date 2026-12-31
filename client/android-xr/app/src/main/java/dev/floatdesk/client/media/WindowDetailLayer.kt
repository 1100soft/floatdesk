package dev.floatdesk.client.media

import android.graphics.SurfaceTexture
import android.opengl.GLES20
import android.os.Handler
import android.view.Surface
import dev.floatdesk.client.net.WindowDestination
import dev.floatdesk.client.net.WindowPatch
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The capture of one window, shown in place of the same area of the desktop video because it is
 * sharper. At most one window at a time: each [destination] replaces the one before, whose late
 * calls are then ignored by their epoch.
 *
 * A picture and its position arrive on different paths and are matched by presentation time. A
 * picture without a position is not shown. The drawing state is used on the GL thread.
 *
 * Every destination has an input of its own. An input accepts one producer at a time, so with a
 * shared one a stream that is slow to end would keep the next from attaching, and pictures it left
 * in the queue would be taken for those of the next.
 */
internal class WindowDetailLayer(
    private val handler: Handler,
    private val egl: EglSession,
    /** Catches and logs what a callback of the texture throws. */
    private val guard: (() -> Unit) -> Unit,
    private val closed: () -> Boolean,
    private val requestDraw: () -> Unit,
    /** Runs its argument once after the next draw. */
    private val afterDraw: (() -> Unit) -> Unit,
    /** Makes the compositor's own output current again. */
    private val restoreOutput: () -> Unit,
) {
    /** The input of the latest destination. Used on the GL thread. */
    private var current: PatchInput? = null
    val textureId
        get() = current?.textureId ?: 0

    /** Texture matrix of the current picture. */
    val transform = FloatArray(16)
    /** Areas hidden by other windows, as left, top, right and bottom in desktop coordinates. */
    var mask = floatArrayOf()
        private set

    /** Where the picture lies on the desktop, or null to show nothing. */
    @Volatile
    var patch: WindowPatch? = null
        private set

    /** Size of the pictures in pixels, padding included. */
    @Volatile
    var size = 2048 to 1536
        private set

    /** Whether there is a destination, even if it has no picture yet. */
    @Volatile
    var requested = false
        private set

    private val epochs = AtomicLong()
    private val frames = ConcurrentSkipListMap<Long, Pair<Long, WindowPatch>>()
    private val masks = ConcurrentSkipListMap<Long, FloatArray>()

    /**
     * Start showing another window. [onReady] is called on the GL thread when its first picture has
     * been drawn. Waits for the GL thread to create the input.
     */
    @Synchronized
    fun destination(onReady: () -> Unit): WindowDestination {
        check(!closed())
        requested = true
        val epoch = epochs.incrementAndGet()
        val latch = CountDownLatch(1)
        var error: Throwable? = null
        var created: PatchInput? = null
        handler.post {
            try {
                patch = null
                frames.clear()
                masks.clear()
                check(egl.makeCurrent())
                current?.release()
                current = null
                val input = PatchInput(newVideoTexture(), size)
                current = input
                listen(input, epoch, onReady)
                created = input
            } catch (e: Throwable) {
                error = e
            } finally {
                restoreOutput()
                latch.countDown()
            }
        }
        if (!latch.await(5, TimeUnit.SECONDS)) {
            requested = false
            throw IllegalStateException("Window compositor initialization timed out")
        }
        error?.let {
            requested = false
            throw IllegalStateException("Window compositor unavailable", it)
        }
        val input = checkNotNull(created)
        return WindowDestination(
            input.surface,
            frame = { pts, patch ->
                if (epochs.get() == epoch) {
                    frames[pts] = epoch to patch
                    while (frames.size > MaxWaiting) frames.pollFirstEntry()
                }
            },
            clear = { clear(epoch) },
            size = { w, h ->
                if (epochs.get() == epoch) {
                    size = w to h
                    input.texture.setDefaultBufferSize(w, h)
                }
            },
            mask = { pts, mask ->
                if (epochs.get() == epoch) {
                    masks[pts] = mask
                    while (masks.size > MaxWaiting) masks.pollFirstEntry()
                }
            },
        )
    }

    private fun listen(input: PatchInput, epoch: Long, onReady: () -> Unit) {
        val texture = input.texture
        var first = true
        texture.setOnFrameAvailableListener(
            {
                // A call for a released input can still be waiting in the queue.
                if (!closed() && current === input)
                    guard {
                        texture.updateTexImage()
                        val pts = texture.timestamp / 1000
                        val frame = frames[pts]
                        frames.headMap(pts, false).clear()
                        if (frame?.first == epochs.get()) {
                            texture.getTransformMatrix(transform)
                            patch = frame.second
                            mask = masks[pts] ?: floatArrayOf()
                            masks.headMap(pts, false).clear()
                            requestDraw()
                            if (first) {
                                first = false
                                afterDraw { if (epochs.get() == epoch) onReady() }
                            }
                        } else {
                            patch = null
                            requestDraw()
                        }
                    }
            },
            handler,
        )
    }

    private fun clear(epoch: Long) {
        if (epochs.compareAndSet(epoch, epoch + 1)) {
            requested = false
            handler.post {
                patch = null
                frames.clear()
                requestDraw()
            }
        }
    }

    fun release() {
        current?.release()
        current = null
    }

    /** What one stream draws into. Created and released on the GL thread. */
    private class PatchInput(val textureId: Int, size: Pair<Int, Int>) {
        val texture =
            SurfaceTexture(textureId).also { it.setDefaultBufferSize(size.first, size.second) }
        val surface = Surface(texture)

        /** The surface goes first, because a stream that still draws looks at its validity. */
        fun release() {
            surface.release()
            texture.release()
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
        }
    }

    private companion object {
        /** Positions and masks kept for pictures that are still being decoded. */
        const val MaxWaiting = 64
    }
}
