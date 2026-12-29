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
import dev.floatdesk.client.surface.releaseOwnedGltf
import dev.floatdesk.client.surface.snapshotGridGlb
import dev.floatdesk.client.surface.updateMeshPatches
import dev.floatdesk.client.workspace.MonitorPlacement
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** During a grab, display a native opaque mesh rather than a compositor-owned video layer. */
internal class FrozenMonitor
private constructor(
    private val live: SurfaceEntity,
    private val model: GltfModel,
    private val entity: GltfModelEntity,
    private val dynamic: Boolean = false,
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

    @android.annotation.SuppressLint("RestrictedApi")
    override fun close() {
        if (closed) return
        closed = true
        try {
            if (hidden && !live.isDisposed) {
                NativeJournal.noteEnabled(NativeTag("frozen"), "desktop", originallyEnabled)
                live.setEnabled(originallyEnabled)
            }
        } finally {
            releaseOwnedGltf(model, entity, NativeTag("frozen"))
        }
    }

    companion object {
        @SuppressLint("RestrictedApi") // Byte-array loading exists in the pinned SceneCore 1.0 SDK.
        suspend fun create(
            session: Session,
            surface: Surface,
            width: Int,
            height: Int,
            mesh: MonitorMesh? = null,
            dynamic: Boolean = false,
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
            val model =
                NativeJournal.native(NativeTag("frozen"), "gltf-load", "bytes=${bytes.size}") {
                    GltfModel.create(session, bytes, "floatdesk-frozen-${System.nanoTime()}")
                }
            try {
                val entity =
                    NativeJournal.native(NativeTag("frozen"), "create", "target=snapshot") {
                        GltfModelEntity.create(session, model)
                    }
                return FrozenMonitor(live, model, entity, dynamic && mesh != null)
            } catch (failure: Throwable) {
                NativeJournal.native(NativeTag("frozen"), "gltf-release", "failed=true") {
                    model.close()
                }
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
