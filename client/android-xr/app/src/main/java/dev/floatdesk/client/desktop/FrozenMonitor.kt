package dev.floatdesk.client.desktop

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.GltfModel
import androidx.xr.scenecore.GltfModelEntity
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.scene
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.frozenFrameGlb
import dev.floatdesk.client.surface.retireOwnedGltf
import dev.floatdesk.client.surface.snapshotGridGlb
import dev.floatdesk.client.surface.updateMeshPatches
import dev.floatdesk.client.workspace.MonitorPlacement
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * During a grab, display a native opaque mesh rather than a compositor-owned video layer.
 *
 * Every grab loads a model of its own. Its instance is created through the shared gate, and both
 * are destroyed through the queue for retired surfaces, see `docs/xr-crash-routes.md`.
 */
internal class FrozenMonitor
private constructor(
    private val live: SurfaceEntity,
    private val model: GltfModel,
    private val entity: GltfModelEntity,
    private val dynamic: Boolean,
    private val retire: (NativeTag, () -> Unit) -> Unit,
) : AutoCloseable {
    private val originallyEnabled = live.isEnabled(false)
    private var hidden = false
    private var closed = false

    private var displayedMesh: MonitorMesh? = null
    private var attachedTo: Entity? = null

    /**
     * Place the image where the desktop is, and hide the video behind it the first time. With a new
     * [mesh] the image takes its shape.
     */
    fun update(placement: MonitorPlacement, mesh: MonitorMesh? = null) {
        if (closed) return
        val p = placement.pose.position
        val q = placement.pose.rotation
        val parent = live.parent
        if (attachedTo !== parent) {
            NativeJournal.record(
                NativeTag("frozen"),
                "parent",
                "target=snapshot attached=${parent != null}",
            )
            attachedTo = parent
        }
        entity.parent = parent
        entity.setPose(Pose(Vector3(p[0], p[1], p[2]), Quaternion(q[0], q[1], q[2], q[3])))
        if (dynamic && mesh != null) {
            entity.setScale(1f)
            if (displayedMesh !== mesh) {
                updateMeshPatches(entity, mesh, 16, 10)
                displayedMesh = mesh
            }
        } else if (!dynamic)
            entity.nodes.first().localScale =
                Vector3(
                    placement.physicalWidthM,
                    placement.physicalHeightM,
                    placement.physicalWidthM,
                )
        // Keep submitting decoded frames to this hidden surface so release reveals current video.
        // Only this compositor layer hides; the frozen native mesh remains visible.
        if (!hidden) {
            NativeJournal.noteEnabled(NativeTag("frozen"), "desktop", false)
            live.setEnabled(false)
            hidden = true
        }
    }

    /** Hide the image while Settings is open. The next [update] hides the video again. */
    fun suspendVisibility() {
        NativeJournal.noteEnabled(NativeTag("frozen"), "snapshot", false)
        entity.setEnabled(false)
        hidden = false
    }

    /** Show the video again. The image disappears at once and is destroyed a little later. */
    @SuppressLint("RestrictedApi")
    override fun close() {
        if (closed) return
        closed = true
        try {
            if (hidden && !live.isDisposed) {
                NativeJournal.noteEnabled(NativeTag("frozen"), "desktop", originallyEnabled)
                live.setEnabled(originallyEnabled)
            }
        } finally {
            if (!entity.isDisposed) {
                NativeJournal.noteEnabled(NativeTag("frozen"), "snapshot", false)
                entity.setEnabled(false)
            }
            retireOwnedGltf(model, entity, NativeTag("frozen"), retire)
        }
    }

    companion object {
        /** Pause between two requests for a turn at the gate, in milliseconds. */
        private const val GatePollMs = 16L

        /**
         * Make an image of [surface] and its native object. [submitModel] is the gate for new
         * models, and [retire] the queue for old ones.
         */
        @SuppressLint("RestrictedApi") // Byte-array loading exists in the pinned SceneCore 1.0 SDK.
        suspend fun create(
            session: Session,
            surface: Surface,
            width: Int,
            height: Int,
            mesh: MonitorMesh?,
            dynamic: Boolean,
            submitModel: (NativeTag, String, () -> Unit) -> Boolean,
            retire: (NativeTag, () -> Unit) -> Unit,
        ): FrozenMonitor {
            val live =
                session.scene.getEntitiesOfType(SurfaceEntity::class.java).firstOrNull {
                    it.getSurface() === surface
                } ?: error("Could not find the monitor's video entity")
            val bitmap = snapshot(surface, width, height)
            val bytes =
                try {
                    withContext(Dispatchers.Default) {
                        val png =
                            ByteArrayOutputStream().use {
                                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                                it.toByteArray()
                            }
                        if (dynamic && mesh != null) snapshotGridGlb(png)
                        else frozenFrameGlb(png, mesh, transparent = true)
                    }
                } finally {
                    bitmap.recycle()
                }
            val tag = NativeTag("frozen")
            currentCoroutineContext().ensureActive()
            // A load that is cancelled half way leaves its materials behind in the renderer.
            val model =
                withContext(NonCancellable) {
                    NativeJournal.native(tag, "gltf-load", "bytes=${bytes.size}") {
                        GltfModel.create(session, bytes, "floatdesk-frozen-${System.nanoTime()}")
                    }
                }
            var entity: GltfModelEntity? = null
            try {
                currentCoroutineContext().ensureActive()
                while (
                    !submitModel(tag, "snapshot") {
                        entity =
                            NativeJournal.native(tag, "create", "target=snapshot") {
                                GltfModelEntity.create(session, model)
                            }
                    }
                ) delay(GatePollMs)
                return FrozenMonitor(
                    live,
                    model,
                    checkNotNull(entity),
                    dynamic && mesh != null,
                    retire,
                )
            } catch (failure: Throwable) {
                retireOwnedGltf(model, entity, tag, retire)
                throw failure
            }
        }

        private suspend fun snapshot(surface: Surface, width: Int, height: Int): Bitmap {
            val ratio = minOf(1f, 1920f / maxOf(width, height).coerceAtLeast(1))
            val bitmap =
                Bitmap.createBitmap(
                    (width * ratio).toInt().coerceAtLeast(1),
                    (height * ratio).toInt().coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
            return suspendCancellableCoroutine { continuation ->
                try {
                    PixelCopy.request(
                        surface,
                        bitmap,
                        { result ->
                            if (!continuation.isActive) bitmap.recycle()
                            else if (result == PixelCopy.SUCCESS) continuation.resume(bitmap)
                            else {
                                bitmap.recycle()
                                continuation.resumeWithException(
                                    IllegalStateException("Monitor snapshot failed: $result")
                                )
                            }
                        },
                        Handler(Looper.getMainLooper()),
                    )
                } catch (failure: Exception) {
                    bitmap.recycle()
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        }
    }
}

/** Flat or spherical image mesh with an embedded PNG, normalized for monitor entity scaling. */
