package dev.floatdesk.client.pane

import android.graphics.Color
import android.graphics.PorterDuff
import android.os.SystemClock
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.ExperimentalSurfaceEntityPixelDimensionsApi
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.InteractableComponent
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon
import androidx.xr.scenecore.SurfaceEntity
import androidx.xr.scenecore.scene
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.anchoredCornerFactor
import dev.floatdesk.client.geometry.cornerResizeFactor
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.resizeHandleEdge
import dev.floatdesk.client.geometry.resizeHandlePosition
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeMonitorInput
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.VideoSurfaceTransactions
import dev.floatdesk.client.surface.journalShape
import dev.floatdesk.client.surface.toRuntimePose
import dev.floatdesk.client.surface.toWorkspacePose
import dev.floatdesk.client.workspace.Pose as WorkspacePose
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * The resize handles on the four corners of a pane or of the desktop. Each is a small video surface
 * with its own collider. The cyan mark covers only the outer quadrant of its square.
 *
 * Handles are created when the object is first aimed at, one per permitted allocation, and in
 * stages: create the surface hidden, let its texture settle, attach it with its collider, let that
 * settle, then show it. After that they are hidden and shown again, and never disposed here.
 *
 * A resize starts with the pointer on a handle. If one hand is pinching, the hand drives it from
 * then on. [update] and [close] run on the main thread. [aimedHandles] is atomic because input
 * events change it.
 */
@android.annotation.SuppressLint("RestrictedApi")
@OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
internal class PaneCornerResize : AutoCloseable {
    /**
     * An attached handle. [x] and [y] are -1 or 1. [submittedEdge] is the length of its shape in
     * video units.
     */
    private class Corner(
        val x: Int,
        val y: Int,
        val surface: SurfaceEntity,
        val input: InteractableComponent,
        var submittedEdge: Float,
    ) {
        @Volatile var hovered = false
        var readyAt = Long.MAX_VALUE
        var shown = false
        var position: FloatArray? = null
        var rotation: FloatArray? = null
        var scale = Float.NaN

        val target
            get() = "target=corner:$x,$y"
    }

    /** A handle whose surface exists and whose texture is settling until [readyAt]. */
    private data class PendingCorner(
        val x: Int,
        val y: Int,
        val surface: SurfaceEntity,
        val edge: Float,
        var readyAt: Long,
    )

    private val corners = mutableListOf<Corner>()
    private var pendingCorner: PendingCorner? = null
    /** The owner in native journal lines. */
    var journalKey = "corners"
    /** Counts the videos that these handles belonged to. */
    private var hostGeneration = 0

    private fun tag() = NativeTag(journalKey, generation = hostGeneration)

    private val aimedHandles = AtomicInteger()
    private var width = 0f
    private var height = 0f
    private var startWidth = 0f
    private var startHeight = 0f
    private var active: Corner? = null

    /**
     * The hand at the start of a resize. [local] is its position in [frame], the frozen pose of the
     * video. [gain] turns hand movement into movement at the distance of the handle, and [base] is
     * the factor to go on from.
     */
    private data class HandResize(
        val side: String,
        val frame: WorkspacePose,
        val local: FloatArray,
        val scale: Float,
        val gain: Float,
        val base: Float,
    )

    private var handResize: HandResize? = null
    private var drawnShow = false
    private var drawnThick = false
    private var drawnHeld = false
    private var shownUntil = 0L
    private var closed = false
    private var lastFactor = 1f
    private var grabProjection = Float.NaN
    private var grabPlane = 0f
    private var grabScale = 1f
    private var objectAimed = false
    private var host: SurfaceEntity? = null
    private var handleParent: Entity? = null
    private var callback: (Boolean, Float) -> Unit = { _, _ -> }

    /**
     * Follow the video and advance the handles by one step. Call once per frame while the object is
     * shown.
     *
     * [width] and [height] are the shown size in the video's own units, [units] is scene units per
     * metre and [distanceM] stands in for the viewing distance when the head is not tracked. [mesh]
     * is the submitted mesh of a curved surface. [submitShape] and [submitSurface] run a native
     * change if the frame still allows one, and return whether they did. With [independentParent]
     * the handles are siblings of the video, so they do not inherit a hidden one. [onResize]
     * receives whether the resize goes on, and its factor.
     */
    fun update(
        session: Session,
        video: SurfaceEntity,
        width: Float,
        height: Float,
        units: Float,
        distanceM: Float,
        tracking: GrabTracking,
        objectAimed: Boolean,
        mesh: MonitorMesh?,
        submitShape: (() -> Boolean) -> Boolean,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
        independentParent: Boolean = false,
        onResize: (Boolean, Float) -> Unit,
    ) {
        if (video.isDisposed) {
            cancel()
            return
        }
        this.width = width
        this.height = height
        this.objectAimed = objectAimed
        callback = onResize
        val parent = if (independentParent) video.parent ?: return else video
        if (host !== video || handleParent !== parent) rebind(video, parent, submitSurface)
        val wantCorners = objectAimed || active != null
        if (corners.isEmpty() && !wantCorners) return
        val scale = video.getScale().takeIf { it.isFinite() && it > 0f } ?: 1f
        val eye = tracking.points["VIEWER"] ?: tracking.points["HEAD"]
        val videoPose = video.getPose().toWorkspacePose()
        val localEye =
            if (mesh != null) mesh.eye
            else
                eye?.let {
                    viewerInMonitor(it, videoPose.position, videoPose.rotation)
                        .map { v -> v / scale }
                        .toFloatArray()
                }
        val layout = HandleLayout(width, height, mesh, localEye, units / scale, distanceM)
        val now = SystemClock.uptimeMillis()
        if (wantCorners) {
            attachPending(session, video, parent, now, submitSurface)
            if (corners.size < 4 && pendingCorner == null && tracking.tryCornerAllocation(now))
                createPending(session, layout, submitSurface)
        }
        active?.let { followHand(it, video, tracking) }
        for (corner in corners) {
            if (!corner.shown && now >= corner.readyAt && !corner.surface.isDisposed) {
                NativeJournal.enabled(tag(), "corner:${corner.x},${corner.y}", true) {
                    corner.surface.setEnabled(true)
                }
                corner.shown = true
                paint(corner, drawnShow, drawnThick, drawnHeld)
            }
        }
        present()
        for (corner in corners) {
            if (corner.surface.isDisposed || !corner.shown) continue
            place(corner, layout, video, parent.takeIf { independentParent }, scale, submitShape)
        }
    }

    /** Where the handles go in one frame, in the video's own units. */
    private class HandleLayout(
        val width: Float,
        val height: Float,
        val mesh: MonitorMesh?,
        val eye: FloatArray?,
        val localPerMeter: Float,
        val distanceM: Float,
    ) {
        fun center(x: Int, y: Int) =
            resizeHandlePosition(x, y, width, height, mesh, eye, .01f * localPerMeter)

        fun edgeAt(point: FloatArray): Float {
            val range = eye?.let { distance(it, point) / localPerMeter } ?: distanceM
            return resizeHandleEdge(range, localPerMeter)
        }

        /** On a curved surface every handle faces the eye. */
        fun rotation(center: FloatArray): FloatArray =
            eye?.takeIf { mesh != null }
                ?.let {
                    facingMagnifierRotation(center, WorkspacePose(it), floatArrayOf(0f, 0f, 0f, 1f))
                } ?: floatArrayOf(0f, 0f, 0f, 1f)
    }

    /** Give up the handles of the previous video. New ones are created for [video]. */
    private fun rebind(
        video: SurfaceEntity,
        parent: Entity,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
    ) {
        corners.forEach { retire(it, submitSurface) }
        corners.clear()
        pendingCorner?.surface?.let { surface ->
            if (!surface.isDisposed)
                submitSurface(tag(), "corner-retire-pending") { detachPending(surface) }
        }
        pendingCorner = null
        active = null
        handResize = null
        host = video
        handleParent = parent
        hostGeneration++
        drawnShow = false
        drawnThick = false
        drawnHeld = false
    }

    private fun attachPending(
        session: Session,
        video: SurfaceEntity,
        parent: Entity,
        now: Long,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
    ) {
        val pending = pendingCorner ?: return
        if (now < pending.readyAt) return
        var attached: Corner? = null
        if (
            submitSurface(tag(), "corner-attach:${pending.x},${pending.y}") {
                attached = attachCorner(session, video, parent, pending)
            }
        ) {
            pendingCorner = null
            attached?.let(corners::add)
        }
    }

    /** Create the next handle hidden and with a transparent texture. */
    private fun createPending(
        session: Session,
        layout: HandleLayout,
        submitSurface: (NativeTag, String, () -> Unit) -> Boolean,
    ) {
        val x = if (corners.size % 2 == 0) -1 else 1
        val y = if (corners.size < 2) -1 else 1
        val edge = layout.edgeAt(layout.center(x, y))
        val shape = SurfaceEntity.Shape.Quad(FloatSize2d(edge, edge))
        submitSurface(tag(), "corner-create:$x,$y") {
            journalShape(tag(), shape)
            val surface =
                NativeJournal.native(tag(), "create", "target=corner:$x,$y") {
                    SurfaceEntity.create(
                        session,
                        shape = shape,
                        parent = null,
                        superSampling = SurfaceEntity.SuperSampling.NONE,
                    )
                }
            NativeJournal.enabled(tag(), "corner:$x,$y", false) { surface.setEnabled(false) }
            NativeJournal.native(
                tag(),
                "texture-size",
                "target=corner:$x,$y size=${HandlePixels}x$HandlePixels",
            ) {
                surface.setSurfacePixelDimensions(IntSize2d(HandlePixels, HandlePixels))
            }
            NativeJournal.record(tag(), "blending-mode", "target=corner:$x,$y transparent=true")
            surface.mediaBlendingMode = SurfaceEntity.MediaBlendingMode.TRANSPARENT
            val canvas = surface.getSurface().lockCanvas(null)
            try {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            } finally {
                surface.getSurface().unlockCanvasAndPost(canvas)
            }
            val readyAt = SystemClock.uptimeMillis() + VideoSurfaceTransactions.SettleMs
            pendingCorner = PendingCorner(x, y, surface, edge, readyAt)
            NativeJournal.record(
                tag(),
                "texture-settle",
                "target=corner:$x,$y ready_at=$readyAt",
            )
        }
    }

    /** Resize by the movement of the pinching hand, if exactly one hand pinches. */
    private fun followHand(corner: Corner, video: SurfaceEntity, tracking: GrabTracking) {
        if (handResize == null) handResize = startHandResize(corner, video, tracking)
        val start = handResize?.takeIf { it.side in tracking.pinched } ?: return
        val point = tracking.points[start.side] ?: return
        val local = viewerInMonitor(point, start.frame.position, start.frame.rotation)
        val factor =
            cornerResizeFactor(
                startWidth,
                startHeight,
                corner.x,
                corner.y,
                (local[0] - start.local[0]) / start.scale * start.gain,
                (local[1] - start.local[1]) / start.scale * start.gain,
                start.base,
            )
        if (factor.isFinite() && factor > .01f) {
            lastFactor = factor
            callback(true, factor)
        }
    }

    private fun startHandResize(
        corner: Corner,
        video: SurfaceEntity,
        tracking: GrabTracking,
    ): HandResize? {
        val side = tracking.pinched.filter { it in tracking.points }.singleOrNull() ?: return null
        val hand = tracking.points[side] ?: return null
        val frame = video.getPose().toWorkspacePose()
        val scale = video.getScale()
        val point =
            corner.position
                ?: floatArrayOf(corner.x * startWidth * .5f, corner.y * startHeight * .5f, 0f)
        val target = transformPoint(frame, FloatArray(3) { point[it] * scale })
        val viewer =
            tracking.points["VIEWER"] ?: tracking.points["HEAD"] ?: floatArrayOf(0f, 0f, 0f)
        return HandResize(
            side,
            frame,
            viewerInMonitor(hand, frame.position, frame.rotation),
            scale,
            distance(target, viewer) / distance(hand, viewer).coerceAtLeast(.001f),
            lastFactor,
        )
    }

    /** Fit one shown handle to the current size. [parent] is null if the video is its parent. */
    private fun place(
        corner: Corner,
        layout: HandleLayout,
        video: SurfaceEntity,
        parent: Entity?,
        scale: Float,
        submitShape: (() -> Boolean) -> Boolean,
    ) {
        val center = layout.center(corner.x, corner.y)
        val edge = layout.edgeAt(center)
        if (abs(edge - corner.submittedEdge) > maxOf(.00001f, edge * .02f))
            submitShape {
                val shape = SurfaceEntity.Shape.Quad(FloatSize2d(edge, edge))
                journalShape(tag(), shape)
                corner.surface.shape = shape
                corner.submittedEdge = edge
                true
            }
        val rotation = layout.rotation(center)
        val unmoved =
            corner.position?.let { distance(it, center) < .0001f } == true &&
                corner.rotation?.let { q ->
                    q.indices.all { abs(q[it] - rotation[it]) < .0001f }
                } == true
        // A sibling does not move with the video, so it is placed in every frame.
        if (parent == null && unmoved) return
        val pose = WorkspacePose(center, rotation).toRuntimePose()
        if (parent == null) corner.surface.setPose(pose)
        else {
            corner.surface.setPose(video.transformPoseTo(pose, parent))
            if (corner.scale != scale) {
                NativeJournal.native(tag(), "scale", "${corner.target} scale=$scale") {
                    corner.surface.setScale(scale)
                }
                corner.scale = scale
            }
        }
        corner.position = center
        corner.rotation = rotation
    }

    /**
     * Give a settled handle its parent, collider and pointer. It is shown once that has settled
     * too.
     */
    private fun attachCorner(
        session: Session,
        video: SurfaceEntity,
        parent: Entity,
        pending: PendingCorner,
    ): Corner {
        val x = pending.x
        val y = pending.y
        val surface = pending.surface
        lateinit var corner: Corner
        val input =
            NativeJournal.native(tag(), "collider-create", "target=corner:$x,$y") {
                NativeMonitorInput.create(session) listener@{ event ->
                    if (closed || video.isDisposed || surface.isDisposed) return@listener
                    val hovering =
                        event.action == InputEvent.Action.HOVER_ENTER ||
                            event.action == InputEvent.Action.HOVER_MOVE
                    val leaving =
                        event.action == InputEvent.Action.HOVER_EXIT ||
                            event.action == InputEvent.Action.CANCEL
                    val wasHeld = active != null
                    if (hovering && !corner.hovered) {
                        corner.hovered = true
                        aimedHandles.incrementAndGet()
                    }
                    if (leaving) leave(corner)
                    if (event.action == InputEvent.Action.DOWN && active == null) {
                        active = corner
                        handResize = null
                        startWidth = width
                        startHeight = height
                        lastFactor = 1f
                        grabScale = video.getScale()
                        grabPlane = corner.position?.get(2) ?: 0f
                        grabProjection =
                            cornerProjection(session, video, event, grabPlane, x, y) ?: Float.NaN
                        callback(true, 1f)
                    }
                    if (active === corner) {
                        val end =
                            event.action == InputEvent.Action.UP ||
                                event.action == InputEvent.Action.CANCEL
                        if (event.action == InputEvent.Action.MOVE || end) {
                            val radius =
                                (startWidth * startWidth + startHeight * startHeight) * .25f
                            val hit = cornerProjection(session, video, event, grabPlane, x, y)
                            if (hit != null && radius > 0f && handResize == null) {
                                if (grabProjection.isNaN()) grabProjection = hit
                                else {
                                    val factor = anchoredCornerFactor(hit, grabProjection, radius)
                                    if (factor.isFinite() && factor > .01f) lastFactor = factor
                                }
                            }
                            callback(
                                !end,
                                if (event.action == InputEvent.Action.CANCEL) 1f else lastFactor,
                            )
                            if (end) {
                                active = null
                                handResize = null
                                grabProjection = Float.NaN
                            }
                        }
                    }
                    if (corner.hovered || active != null || wasHeld) present()
                }
            }
        NativeJournal.native(tag(), "parent", "target=corner:$x,$y attached=true") {
            surface.parent = parent
        }
        NativeJournal.native(tag(), "collider-attach", "target=corner:$x,$y") {
            check(surface.addComponent(input))
        }
        val cornerReadyAt = SystemClock.uptimeMillis() + VideoSurfaceTransactions.SettleMs
        corner = Corner(x, y, surface, input, pending.edge).apply { readyAt = cornerReadyAt }
        val pointer =
            NativeJournal.native(tag(), "pointer-create", "target=corner:$x,$y") {
                SpatialPointerComponent.create(session)
            }
        NativeJournal.native(tag(), "pointer-attach", "target=corner:$x,$y") {
            surface.addComponent(pointer)
        }
        pointer.spatialPointerIcon = SpatialPointerIcon.NONE
        NativeJournal.record(
            tag(),
            "texture-settle",
            "target=corner:$x,$y ready_at=$cornerReadyAt reason=input_attached",
        )
        return corner
    }

    /**
     * Repaint the handles when their look changes. They stay for 160 ms after the pointer leaves.
     */
    private fun present() {
        val now = SystemClock.uptimeMillis()
        val want = objectAimed || aimedHandles.get() > 0 || active != null
        if (want) shownUntil = now + 160
        val show = want || now < shownUntil
        val thick = aimedHandles.get() > 0 || active != null
        val held = active != null
        if (show != drawnShow || thick != drawnThick || held != drawnHeld) {
            corners.forEach { paint(it, show, thick, held) }
            drawnShow = show
            drawnThick = thick
            drawnHeld = held
        }
    }

    private fun paint(corner: Corner, show: Boolean, thick: Boolean, held: Boolean) {
        if (corner.surface.isDisposed || !corner.shown) return
        runCatching {
            val canvas = corner.surface.getSurface().lockCanvas(null)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            if (show) drawRoundedCorner(canvas, corner.x, corner.y, thick, held)
            corner.surface.getSurface().unlockCanvasAndPost(canvas)
        }
    }

    /** End a resize without reporting it, and hide the handles. */
    fun cancel() {
        active = null
        handResize = null
        lastFactor = 1f
        grabProjection = Float.NaN
        shownUntil = 0L
        corners.forEach(::leave)
        if (drawnShow || drawnThick || drawnHeld) {
            corners.forEach { paint(it, false, false, false) }
            drawnShow = false
            drawnThick = false
            drawnHeld = false
        }
        corners.forEach { corner ->
            if (corner.shown && !corner.surface.isDisposed) {
                NativeJournal.enabled(tag(), "corner:${corner.x},${corner.y}", false) {
                    corner.surface.setEnabled(false)
                }
                corner.shown = false
            }
        }
    }

    private fun leave(corner: Corner) {
        if (!corner.hovered) return
        corner.hovered = false
        aimedHandles.decrementAndGet()
    }

    private fun retire(corner: Corner, submitSurface: (NativeTag, String, () -> Unit) -> Boolean) {
        leave(corner)
        if (!corner.surface.isDisposed)
            submitSurface(tag(), "corner-retire:${corner.x},${corner.y}") { detach(corner) }
    }

    /** Hide the handle before its collider goes, and unparent it last. */
    private fun detach(corner: Corner) {
        NativeJournal.enabled(tag(), "corner:${corner.x},${corner.y}", false) {
            corner.surface.setEnabled(false)
        }
        NativeJournal.native(tag(), "collider-detach", corner.target) {
            corner.surface.removeComponent(corner.input)
        }
        NativeJournal.native(tag(), "parent", "${corner.target} attached=false") {
            corner.surface.parent = null
        }
    }

    private fun detachPending(surface: SurfaceEntity) {
        NativeJournal.enabled(tag(), "corner-pending", false) { surface.setEnabled(false) }
        NativeJournal.native(tag(), "parent", "target=corner-pending attached=false") {
            surface.parent = null
        }
    }

    /** Detach everything at once, without the transaction gate, because the owner is going away. */
    override fun close() {
        closed = true
        active = null
        host = null
        corners.forEach { corner ->
            leave(corner)
            if (!corner.surface.isDisposed) detach(corner)
        }
        corners.clear()
        pendingCorner?.surface?.let { if (!it.isDisposed) detachPending(it) }
        pendingCorner = null
    }

    /**
     * Where the ray meets the [plane] through the grabbed handle, projected onto the diagonal to
     * corner [x], [y]. Scaled to the size at the grab. Null if the ray runs along the plane.
     */
    private fun cornerProjection(
        session: Session,
        video: SurfaceEntity,
        event: InputEvent,
        plane: Float,
        x: Int,
        y: Int,
    ): Float? {
        fun point(v: Vector3) =
            session.scene.activitySpace.transformPoseTo(Pose(v), video).translation
        val o = point(event.origin)
        val p =
            point(
                Vector3(
                    event.origin.x + event.direction.x,
                    event.origin.y + event.direction.y,
                    event.origin.z + event.direction.z,
                )
            )
        val dz = p.z - o.z
        if (abs(dz) <= .00001f) return null
        val t = (plane - o.z) / dz
        val px = o.x + (p.x - o.x) * t
        val py = o.y + (p.y - o.y) * t
        val projection =
            (px * x * startWidth * .5f + py * y * startHeight * .5f) * video.getScale() / grabScale
        return projection.takeIf { it.isFinite() }
    }

    companion object {
        private const val HandlePixels = 128
    }
}
