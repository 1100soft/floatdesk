package dev.floatdesk.client.manipulation

import android.annotation.SuppressLint
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.rotateVector
import dev.floatdesk.client.pane.facingMagnifierRotation
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeMonitorInput
import dev.floatdesk.client.surface.NativeNodeState
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.SurfaceInput
import dev.floatdesk.client.surface.nativeVideoMesh

private const val SPHERE = "origin-sphere"
private const val COLLIDER = "origin-collider"

/**
 * The ball that shows the layout's origin, its grip, and the axes through it.
 *
 * The grip is an invisible quad in front of the ball, larger than it so that it is easy to pinch.
 * Each surface is created once, when the gate allows it, and then kept: hiding and moving never
 * replaces one. Positions are desk space, in scene units.
 */
@SuppressLint("RestrictedApi")
internal class LayoutOriginMarker(private val session: Session) : AutoCloseable {
    private var collider: SurfaceEntity? = null
    private var sphere: SurfaceEntity? = null
    private val axes = WorldLayoutAxes(session)
    private val states = java.util.IdentityHashMap<Entity, NativeNodeState>()

    private fun state(entity: Entity, target: String) =
        states.getOrPut(entity) { NativeNodeState(entity, NativeTag("guides"), target) }

    /**
     * Show the marker for [guide], or hide it without one. Everything stays closer to the viewer
     * than [desktopRange], so the desktop cannot cover it. [onInput] receives pinches on the grip.
     */
    fun update(
        parent: Entity,
        guide: LayoutOriginGuide?,
        units: Float,
        desktopRange: Float?,
        submitSurface: SurfaceGate,
        onInput: (InputEvent) -> Unit,
    ) {
        if (guide == null) {
            axes.update(parent, null, submitSurface)
            collider?.let { state(it, COLLIDER).enabled(false) }
            sphere?.let { state(it, SPHERE).enabled(false) }
            return
        }
        val shown = guide.foreground(desktopRange, units)
        val ball = sphere ?: allocateSphere(submitSurface) ?: return
        val grip = collider ?: allocateCollider(submitSurface, onInput) ?: return
        val near = sceneVector(shown.near)
        val eye = sceneVector(guide.viewer.position)
        val q = facingMagnifierRotation(shown.near, guide.viewer, guide.rotation)
        val rotation =
            Quaternion.fromLookTowards(eye - near, sceneVector(rotateVector(q, 0f, 1f, 0f)))
        state(ball, SPHERE).apply {
            this.parent(parent)
            pose(Pose(near, rotation))
            scale(shown.gripRadius)
            enabled(true)
        }
        // Slightly toward the eye, so the grip lies in front of the ball.
        val gripCenter = (near + eye * .04f) * (1f / 1.04f)
        state(grip, COLLIDER).apply {
            this.parent(parent)
            pose(Pose(gripCenter, rotation))
            scale(Vector3(shown.gripRadius * 2.65f, shown.gripRadius * 2.65f, 1f))
            enabled(true)
        }
        axes.update(parent, shown, submitSurface)
    }

    private fun allocateSphere(submitSurface: SurfaceGate): SurfaceEntity? {
        submitSurface(NativeTag("guides"), SPHERE) { sphere = createSphere() }
        return sphere
    }

    private fun allocateCollider(
        submitSurface: SurfaceGate,
        onInput: (InputEvent) -> Unit,
    ): SurfaceEntity? {
        submitSurface(NativeTag("guides"), COLLIDER) {
            val entity =
                NativeJournal.native(NativeTag("guides"), "create", "target=$COLLIDER") {
                    SurfaceEntity.create(
                        session,
                        shape = SurfaceEntity.Shape.Quad(FloatSize2d(1f, 1f)),
                        parent = null,
                        superSampling = SurfaceEntity.SuperSampling.NONE,
                        mediaBlendingMode = SurfaceEntity.MediaBlendingMode.TRANSPARENT,
                    )
                }
            NativeJournal.native(NativeTag("guides"), "collider-attach", "target=$COLLIDER") {
                check(entity.addComponent(NativeMonitorInput.create(session, onInput)))
            }
            collider = entity
        }
        return collider
    }

    /** A lit ball without a collider. Its shading is a gradient drawn once into its texture. */
    @OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
    private fun createSphere(): SurfaceEntity {
        val entity =
            NativeJournal.native(NativeTag("guides"), "create", "target=origin-sphere") {
                SurfaceEntity.create(
                    session,
                    shape = nativeVideoMesh(layoutOriginSphereGeometry()),
                    parent = null,
                    superSampling = SurfaceEntity.SuperSampling.NONE,
                    mediaBlendingMode = SurfaceEntity.MediaBlendingMode.OPAQUE,
                )
            }
        state(entity, SPHERE).enabled(false)
        NativeJournal.native(
            NativeTag("guides"),
            "texture-size",
            "target=origin-sphere size=128x8",
        ) {
            entity.setSurfacePixelDimensions(IntSize2d(128, 8))
        }
        NativeJournal.native(NativeTag("guides"), "collider-disable", "target=origin-sphere") {
            SurfaceInput.disableCollider(entity)
        }
        val surface = entity.getSurface()
        val canvas = surface.lockCanvas(null)
        try {
            val paint = Paint()
            paint.shader =
                LinearGradient(
                    0f,
                    0f,
                    canvas.width.toFloat(),
                    0f,
                    intArrayOf(0xFF145674.toInt(), 0xFF55E6FF.toInt(), 0xFFE3FBFF.toInt()),
                    floatArrayOf(0f, .64f, 1f),
                    Shader.TileMode.CLAMP,
                )
            canvas.drawPaint(paint)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
        return entity
    }

    /** Hide and unparent a surface. It is not disposed: SceneCore may still hold its material. */
    private fun detach(entity: SurfaceEntity, target: String) {
        if (entity.isDisposed) return
        NativeJournal.enabled(NativeTag("guides"), target, false) { entity.setEnabled(false) }
        NativeJournal.native(NativeTag("guides"), "parent", "target=$target attached=false") {
            entity.parent = null
        }
    }

    override fun close() {
        axes.close()
        collider?.let { detach(it, COLLIDER) }
        collider = null
        sphere?.let { detach(it, SPHERE) }
        sphere = null
        states.clear()
    }
}
