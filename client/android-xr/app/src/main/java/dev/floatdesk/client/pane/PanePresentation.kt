package dev.floatdesk.client.pane

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.SurfaceEntity
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.media.VideoMirror
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.SubmittedPane
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** The shortest time between two frames of a mirrored desktop: 30 fps, or 15 fps under load. */
private const val MirrorFrameNs = 33_333_333L
private const val LimitedMirrorFrameNs = 66_666_667L

/**
 * One producer on one pane surface, from the attachment until the pane's effect ends. The producer
 * is a window capture, or the renderer of the desktop for a mirror.
 *
 * Nothing is shown or published before the producer presents a frame. A callback of an earlier
 * producer is recognized by its [generation]. Runs on the main thread, except for the two atomic
 * references that the renderer thread uses.
 */
@android.annotation.SuppressLint("RestrictedApi")
internal class PanePresentation(
    private val request: PaneRequest,
    private val live: PaneLive,
    private val retry: PaneRetry,
    private val fit: PaneFit,
    private val canvas: PaneCanvas,
    private val initial: PaneInitialFrame,
    val entity: SurfaceEntity,
    private val generation: Int,
) {
    private val resources = request.resources
    private val connection = request.connection
    private val submittedSurfaces = request.submittedSurfaces
    private val target = canvas.target
    private val ink = PaneInk(request, live, canvas)
    private val sheet = request.sheet?.let { PopupSheetContent(request, it) }
    private var shown = false

    /** The arrangement of screens in the mirrored frame that was presented last. */
    private val mirrorMapping = AtomicReference<ScreenPresentation?>()

    /** Publish the geometry and source that are really on the surface. */
    fun publish() {
        val geometry = resources.rendered
        val frame = resources.stream?.presentedFrame()
        if (sheet != null) {
            sheet.publish(frame, shown && resources.visible)
            return
        }
        if (!resources.visible && request.pictureStays) {
            geometry?.let { submittedSurfaces.movePicture(resources, it, resources.attached) }
            return
        }
        val source =
            frame?.source?.let {
                FocusRect(
                    it.x.toFloat(),
                    it.y.toFloat(),
                    it.x.toFloat() + it.width,
                    it.y.toFloat() + it.height,
                )
            }
        val pane =
            if (request.topologyKey != null && geometry != null)
                SubmittedPane(
                    request.topologyKey,
                    request.companionOwnerId ?: request.captureId ?: target.id,
                    request.regionId ?: target.id.takeIf { request.companionOwnerId != null },
                    resources.surfaceGeneration,
                    geometry,
                    source,
                    frame?.pts,
                    mirrorMapping.get(),
                    resources.attached,
                )
            else null
        submittedSurfaces.update(resources, pane, shown && resources.visible)
        val revision = live.placementRevision
        if (
            request.topologyKey?.let(PaneKeys::isShell) == true &&
                pane != null &&
                shown &&
                resources.visible &&
                revision != retry.submittedLayoutRevision
        ) {
            val requested = live.window
            Log.i(
                "FloatdeskLayout",
                "op=submitted_panel key=${request.topologyKey} revision=$revision surface_generation=${resources.surfaceGeneration} producer_generation=$generation requested=${requested?.width}x${requested?.height} submitted=${pane.geometry.width}x${pane.geometry.height} source=${frame?.source?.width}x${frame?.source?.height} frame=${frame?.pts}",
            )
            retry.submittedLayoutRevision = revision
        }
    }

    /** Attach the capture of a window or region. Its first frame shows the pane. */
    fun attachCapture() {
        if (request.desktopMirror) return
        resources.attachCapture {
            val captureAperture =
                paneCaptureAperture(
                    initial.retained?.canvasAperture ?: target,
                    canvas.base,
                    canvas.sphericalFit,
                    canvas.childAperture,
                    canvas.resizable,
                )
            val output = entity.getSurface()
            NativeJournal.native(
                resources.tag(),
                "producer-attach",
                "source=${request.captureId ?: target.id} entity=${System.identityHashCode(entity)} output=${System.identityHashCode(output)} capture_epoch=${request.captureEpoch} stream_generation=$generation",
            ) {
                connection.windowCaptures.attach(
                    request.captureId ?: target.id,
                    output,
                    {
                        revealPaneFirstFrame(
                            request.regionId,
                            request.companionOwnerId != null,
                            {
                                resources.generation == generation &&
                                    !entity.isDisposed &&
                                    resources.lifecycle.present()
                            },
                            { connection.deferNativeMeshUpdates() },
                        ) {
                            val frame = resources.stream?.presentedFrame()
                            NativeJournal.record(
                                resources.tag(),
                                "presented",
                                "window=${target.id} entity=${System.identityHashCode(entity)} output=${System.identityHashCode(output)} pts=${frame?.pts} source_size=${frame?.source?.width}x${frame?.source?.height}",
                            )
                            shown = true
                            retry.policy.reset()
                            retry.failureToken = 0
                            resources.visible = true
                            resources.hasFrame = true
                            showSurface()
                            publish()
                            Log.i(
                                "Floatdesk",
                                "pane ready key=${request.topologyKey} id=${target.id}",
                            )
                            live.ready()
                        }
                    },
                    { message ->
                        if (resources.generation == generation) {
                            resources.visible = false
                            submittedSurfaces.producerEnded(resources, request.pictureStays)
                            if (!request.pictureStays) resources.show(entity, "video", false)
                            live.hover("LEFT", null, null)
                            live.hover("RIGHT", null, null)
                            clearPointerHover(resources, live)
                            live.error(message)
                            retry.failureToken++
                        }
                    },
                    regionId = request.regionId,
                    previewBounds = request.previewBounds,
                    transparentFit = captureAperture.transparentFit,
                    aperture = captureAperture.aperture,
                    expectedRegionSize =
                        if (request.regionId != null) target.sourceWidth to target.sourceHeight
                        else null,
                    sheet = request.sheet?.area,
                )
            }
        }
    }

    private fun showSurface() {
        sheet?.updateInput(resources.stream?.presentedFrame())
        resources.show(entity, "video", true)
        resources.curvedInput?.entity?.let { resources.show(it, "collider", true) }
    }

    /** Tell the capture how [pane] lies on the canvas: frame ring, aspect and opening. */
    fun updateStreamFrame(pane: MagnifiedWindow) {
        val canvasWidth = canvas.base?.width ?: (pane.width + .01f * pane.units)
        val canvasHeight = canvas.base?.height ?: (pane.height + .01f * pane.units)
        resources.stream?.update(
            if (request.showFrame) .005f * pane.units / canvasWidth else 0f,
            if (request.showFrame) .005f * pane.units / canvasHeight else 0f,
            request.showFrame && live.pinned,
            if (canvas.sphericalFit) 1f else pane.width / pane.height,
            paneCaptureAperture(
                    pane,
                    canvas.base,
                    canvas.sphericalFit,
                    canvas.childAperture,
                    canvas.resizable,
                )
                .aperture,
        )
    }

    /** Present frames until the surface is disposed or the effect is cancelled. */
    suspend fun run(lease: PanePresentationLease, submittedScale: Vector3) {
        updateStreamFrame(initial.retained?.canvasAperture ?: target)
        val grab = PaneGrab(request, live)
        val frame = PaneFrame(request, live, fit, canvas, this, submittedScale, initial.pane)
        val mirror =
            if (request.desktopMirror)
                VideoMirror(
                    entity.getSurface(),
                    minFrameIntervalNs = {
                        if (connection.limitOptionalRendering) LimitedMirrorFrameNs
                        else MirrorFrameNs
                    },
                    ink = ink.mirror::get,
                    desktopMappingPresented = mirrorMapping::set,
                )
            else null
        val lifecycle = request.session.lifecycleOwner.lifecycle
        while (currentCoroutineContext().isActive) {
            withFrameNanos {}
            if (entity.isDisposed) return
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                delay(100)
                continue
            }
            val now = SystemClock.uptimeMillis()
            if (mirror != null) updateMirror(mirror)
            request.sheet?.area?.let { resources.stream?.sheet(it) }
            lease.update(shown, now)
            if (!shown || !connection.isVideoActive()) {
                delay(80)
                continue
            }
            ink.update(now)
            val head = request.viewer.get() ?: continue
            val released = grab.followTwoHands(frame.prior)
            grab.endLostMove()
            grab.followOneHand(head)
            frame.present(head, released)
            sheet?.updateInput(resources.stream?.presentedFrame())
        }
    }

    /**
     * Follow the desktop's renderer, which is replaced when the stream restarts, and show its
     * frames.
     */
    private fun updateMirror(mirror: VideoMirror) {
        val renderer = connection.windowRenderer()
        if (renderer !== resources.mirrorRenderer) {
            resources.detachMirror()
            mirrorMapping.set(null)
            shown = false
            resources.visible = false
            submittedSurfaces.withdraw(resources)
            resources.show(entity, "video", false)
            resources.mirrorRenderer = renderer
            if (renderer != null && resources.lifecycle.attachProducer())
                NativeJournal.native(
                    resources.tag(),
                    "producer-attach",
                    "source=mirror",
                ) {
                    renderer.mirrors(listOf(mirror))
                }
        }
        if (!shown && mirrorMapping.get() != null && resources.lifecycle.present()) {
            NativeJournal.record(resources.tag(), "presented", "source=mirror")
            shown = true
            resources.visible = true
            showSurface()
            publish()
            live.ready()
        }
    }
}
