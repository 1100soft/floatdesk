package dev.floatdesk.client.pane

import androidx.compose.runtime.*
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.*
import androidx.xr.scenecore.*
import dev.floatdesk.client.cursor.cursorSourceUv
import dev.floatdesk.client.cursor.videoCursorGlow
import dev.floatdesk.client.geometry.FocusRect
import dev.floatdesk.client.geometry.MonitorMesh
import dev.floatdesk.client.geometry.VideoGeometry
import dev.floatdesk.client.geometry.clippedVideoGeometry
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.eventMatrixHit
import dev.floatdesk.client.geometry.surfaceInputHit
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.manipulation.TwoHandContact
import dev.floatdesk.client.manipulation.TwoHandTargetFrame
import dev.floatdesk.client.manipulation.applyTwoHandPlacement
import dev.floatdesk.client.manipulation.previewGrabGuide
import dev.floatdesk.client.media.*
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.media.VideoKeyLabel
import dev.floatdesk.client.media.VideoMirror
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WindowCaptureFormat
import dev.floatdesk.client.net.WindowCaptureRetry
import dev.floatdesk.client.surface.CurvedMonitorInput
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeMeshBudget
import dev.floatdesk.client.surface.NativeMonitorInput
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SubmittedPane
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.surface.SurfaceInput
import dev.floatdesk.client.surface.VideoSurfaceTransactions
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.surface.journalShape
import dev.floatdesk.client.surface.nativeShapeUploadBytes
import dev.floatdesk.client.surface.nativeVideoMesh
import dev.floatdesk.client.surface.pointerEventContinues
import dev.floatdesk.client.surface.surfaceInputRay
import dev.floatdesk.client.surface.traceNativeDrag
import dev.floatdesk.client.surface.updateSurfaceAimingIcon
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** One session-owned surface. Switching windows never recreates a native stereo surface. */
@android.annotation.SuppressLint("RestrictedApi")
@OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)
@Composable
internal fun WindowMagnifierPanel(
    session: Session,
    root: Entity,
    window: MagnifiedWindow?,
    connection: DeskConnection,
    pinned: Boolean,
    viewer: java.util.concurrent.atomic.AtomicReference<Pose?>,
    units: () -> Float,
    tracking: GrabTracking,
    submittedSurfaces: SubmittedSurfaces,
    onReady: () -> Unit,
    onError: (String) -> Unit,
    onHover: (String, Pair<Float, Float>?, FloatArray?) -> Unit,
    onPlacement: (MagnifiedWindow, Boolean) -> Unit,
    onMoving: (Boolean) -> Unit,
    onPointerHover: (hands: Boolean, gaze: Boolean) -> Unit = { _, _ -> },
    captureId: Long? = null,
    regionId: Long? = null,
    allowManipulation: Boolean = true,
    showFrame: Boolean = true,
    topologyKey: String? = null,
    receiveInput: Boolean = true,
    projectFrame: Boolean = true,
    freeManipulation: Boolean = false,
    desktopMirror: Boolean = false,
    mirrorOverlay: (() -> VideoAim)? = null,
    projectionMode: Boolean = window?.spherical == true,
    transientSurface: Boolean = false,
    retainLastFrame: Boolean = false,
    savedPaneSize: Pair<Float, Float>? = null,
    previewBounds: DesktopWindow? = null,
    placementViewer: Pose? = null,
    placementOrigin: Pose? = null,
    placementRevision: Int = 0,
    companionOwnerId: Long? = null,
    foregroundOwnerKey: String? = null,
    foregroundBelowKeys: Set<String> = emptySet(),
) {
    val readyNow = rememberUpdatedState(onReady)
    val errorNow = rememberUpdatedState(onError)
    val hoverNow = rememberUpdatedState(onHover)
    val foregroundBelowNow = rememberUpdatedState(foregroundBelowKeys)
    val topologyNow = rememberUpdatedState(topologyKey)
    val placementViewerNow = rememberUpdatedState(placementViewer)
    val placementOriginNow = rememberUpdatedState(placementOrigin)
    val placementRevisionNow = rememberUpdatedState(placementRevision)
    val windowNow = rememberUpdatedState(window)
    val placementNow = rememberUpdatedState(onPlacement)
    val movingNow = rememberUpdatedState(onMoving)
    val moveMode = rememberUpdatedState(allowManipulation)
    val freeMode = rememberUpdatedState(freeManipulation)
    val mirrorOverlayNow = rememberUpdatedState(mirrorOverlay)
    val pinNow = rememberUpdatedState(pinned)
    val pointerHoverNow = rememberUpdatedState(onPointerHover)
    // Native mesh materials belong to their surface. Keep one surface per mode,
    // so switching projection never converts or disposes a live material.
    val owners =
        remember(session, root, connection) {
            mapOf(
                false to MagnifierResources(false, connection::queueVideoRetirement),
                true to MagnifierResources(true, connection::queueVideoRetirement),
            )
        }
    val resources = owners.getValue(projectionMode)
    DisposableEffect(owners) { onDispose { owners.values.forEach { it.close() } } }
    fun clearPointerHover() {
        resources.hovering.clear()
        pointerHoverNow.value(false, false)
    }
    val captureEpoch by connection.windowCaptureEpoch
    var failureToken by remember(resources) { mutableIntStateOf(0) }
    var retryToken by remember(resources) { mutableIntStateOf(0) }
    var submittedLayoutRevision by remember(resources) { mutableIntStateOf(-1) }
    val retryPolicy = remember(resources) { WindowCaptureRetry() }
    LaunchedEffect(failureToken, window?.id) {
        if (failureToken > 0 && window != null) {
            delay(retryPolicy.nextDelayMs())
            retryToken++
        }
    }
    DisposableEffect(resources) {
        onDispose {
            resources.entity
                ?.takeUnless { it.isDisposed }
                ?.let { resources.show(it, "video", false) }
            resources.hasFrame = false
            hoverNow.value("LEFT", null, null)
            hoverNow.value("RIGHT", null, null)
            clearPointerHover()
            movingNow.value(false)
        }
    }
    fun finishPlacement() {
        if (resources.dragged || resources.resizing)
            (resources.pending ?: resources.rendered)?.let { placementNow.value(it, true) }
        resources.dragged = false
    }
    val authoredSize =
        savedPaneSize?.let { (w, h) ->
            kotlin.math.round(w * 1000).toInt() to kotlin.math.round(h * 1000).toInt()
        }
            ?: window?.layoutFootprint?.let { footprint ->
                (kotlin.math.round(footprint.width * 1000).toInt()) to
                    (kotlin.math.round(footprint.height * 1000).toInt())
            }
    LaunchedEffect(
        resources,
        window?.id,
        window?.sourceWidth,
        window?.sourceHeight,
        previewBounds,
        authoredSize,
        captureId,
        regionId,
        captureEpoch,
        retryToken,
        desktopMirror,
    ) {
        resources.journalKey = topologyKey ?: "window:${window?.id}"
        resources.journalOwner = captureId ?: window?.id ?: 0L
        resources.journalChild = regionId ?: 0L
        resources.corners.journalKey = "${resources.journalKey}/corners"
        resources.applyPlacementRevision(placementRevisionNow.value)
        resources.visible = false
        resources.closeStream()
        if (!retainLastFrame || window == null) {
            resources.entity?.let { resources.show(it, "video", false) }
            resources.curvedInput?.entity?.let { resources.show(it, "collider", false) }
            resources.hasFrame = false
        }
        hoverNow.value("LEFT", null, null)
        hoverNow.value("RIGHT", null, null)
        clearPointerHover()
        fun surfaceMode(value: MagnifiedWindow) =
            if (value.spherical == projectionMode) value
            else value.copy(spherical = projectionMode, mesh = null)
        val initial =
            window
                ?.takeIf {
                    (desktopMirror || it.id > 0L) && it.sourceWidth > 0 && it.sourceHeight > 0
                }
                ?.let(::surfaceMode) ?: return@LaunchedEffect
        val captureSettle =
            transientPaneDelayMs(transientSurface, regionId, resources.rendered, initial)
        if (captureSettle > 0) delay(captureSettle)
        while (connection.thermalPaused.value) delay(100)
        var initialViewer = viewer.get()
        while (initialViewer == null) {
            withFrameNanos {}
            initialViewer = viewer.get()
        }
        val projectionEye = placementViewerNow.value ?: initialViewer
        fun fitForeground(
            frame: MagnifiedWindow,
            eye: Pose,
            previous: MagnifiedWindow? = null,
        ): MagnifiedWindow {
            val owner = foregroundOwnerKey?.let(submittedSurfaces::pane)?.geometry
            val below = foregroundBelowNow.value
            return when {
                frame.fixed -> frame
                below.isNotEmpty() ->
                    foregroundMagnifierPopup(
                        below.mapNotNull { submittedSurfaces.pane(it)?.geometry },
                        frame,
                        eye,
                        tracking.desktopSphereRadius,
                    )
                owner != null ->
                    foregroundMagnifierPopup(owner, frame, eye, tracking.desktopSphereRadius)
                companionOwnerId != null || resources.freePlaced -> frame
                else -> placePaneInsideDesktop(frame, eye, tracking.desktopSphereRadius, previous)
            }
        }
        fun requestPlacement(window: MagnifiedWindow): MagnifiedWindow {
            val frame =
                if (projectFrame) magnifierFrame(window, window, projectionEye, units(), true)
                else projectPaneAtPlacement(window, window, projectionEye, true)
            return if (foregroundOwnerKey != null || foregroundBelowNow.value.isNotEmpty())
                fitForeground(frame, projectionEye)
            else if (companionOwnerId != null || frame.fixed) frame
            else placePaneInsideDesktop(frame, projectionEye, tracking.desktopSphereRadius)
        }
        fun usesChildAperture(requested: MagnifiedWindow) =
            usesRetainedPaneAperture(
                companionOwnerId != null,
                requested.spherical,
                requested.mesh != null,
                RenderPolicy.CustomMeshes,
            )
        val old = resources.rendered
        fun canKeepGeometry(requested: MagnifiedWindow): Boolean {
            val childApertureFits: (() -> Boolean)? =
                if (usesChildAperture(requested))
                    ({
                        resources.baseGeometry?.let { canvas ->
                            val scale =
                                retainedPaneDepthScale(
                                    requested.pose,
                                    projectionEye,
                                    requireNotNull(canvas.mesh),
                                )
                            val (width, height) =
                                companionApertureSize(requested.width, requested.height, scale)
                            width <= canvas.width && height <= canvas.height
                        } == true
                    })
                else null
            return canReuseNativePane(
                resources.entity != null,
                old,
                requested,
                savedPaneSize != null,
                resources.authoredSize,
                authoredSize,
                childApertureFits,
            )
        }
        val queuedPlacement = requestPlacement(initial)
        var ticket: Long? = null
        var presentationDeadline = Long.MAX_VALUE
        fun settle(reason: String) {
            val lease = ticket ?: return
            ticket = null
            NativeJournal.record(
                resources.tag(),
                "settled",
                "ticket=$lease reason=$reason settle_ms=${VideoSurfaceTransactions.SettleMs}",
            )
            connection.videoSurfaceTransactions.release(
                lease,
                android.os.SystemClock.uptimeMillis(),
            )
        }
        try {
            val queuedReplacement = !canKeepGeometry(queuedPlacement) || resources.listener == null
            if (
                VideoSurfaceTransactions.needsPresentationTicket(
                    queuedReplacement,
                    resources.hasFrame,
                )
            ) {
                NativeJournal.record(
                    resources.tag(),
                    "queued",
                    "timeout_ms=${VideoSurfaceTransactions.PresentationTimeoutMs}",
                )
                while (ticket == null) {
                    if (!connection.thermalPaused.value)
                        ticket =
                            connection.videoSurfaceTransactions.acquire(
                                android.os.SystemClock.uptimeMillis()
                            )
                    if (ticket == null) delay(32)
                }
                NativeJournal.record(resources.tag(), "started", "ticket=$ticket")
            }
            // A child can wait behind its other magnifier copy. Build its aperture
            // from the owner's latest submitted placement once the ticket is ours.
            val requested =
                if (companionOwnerId != null && ticket != null)
                    requestPlacement(windowNow.value?.let(::surfaceMode) ?: return@LaunchedEffect)
                else queuedPlacement
            val childAperture = usesChildAperture(requested)
            val keepGeometry = canKeepGeometry(requested)
            val replaceCanvas = !keepGeometry || resources.listener == null
            if (replaceCanvas) {
                if (regionId != null && resources.entity != null)
                    android.util.Log.i(
                        "Floatdesk",
                        "child canvas replace owner=$captureId child=$regionId previous=${old?.id} generation=${resources.generation} requested=${requested.width}x${requested.height}",
                    )
                resources.detachSurface()
            }
            val sphericalFit =
                usesRetainedPaneAperture(
                    savedPaneSize != null || childAperture,
                    requested.spherical,
                    requested.mesh != null,
                    RenderPolicy.CustomMeshes,
                )
            val resizablePane = sphericalFit && savedPaneSize != null && companionOwnerId == null
            val baseCanvas =
                if (sphericalFit) {
                    resources.baseGeometry
                        ?: run {
                            val eye =
                                viewerInMonitor(
                                    projectionEye.position,
                                    requested.pose.position,
                                    requested.pose.rotation,
                                )
                            val radius =
                                kotlin.math.sqrt(eye.sumOf { (it * it).toDouble() }).toFloat()
                            val extent =
                                if (resizablePane)
                                    retainedResizablePaneCanvasExtent(
                                        requested.width,
                                        requested.height,
                                        requested.units,
                                        radius,
                                    )
                                else
                                    retainedPaneCanvasExtent(
                                        requested.width,
                                        requested.height,
                                        requested.units,
                                        childAperture,
                                    )
                            requested.copy(
                                width = extent,
                                height = extent,
                                mesh = MonitorMesh(extent, extent, eye, columns = 32, rows = 20),
                            )
                        }
                } else null
            val childSphere = baseCanvas?.mesh?.takeIf { childAperture }
            val initialScale =
                childSphere?.let { retainedPaneDepthScale(requested.pose, projectionEye, it) } ?: 1f
            val target =
                if (baseCanvas != null) {
                    retainedPaneAperture(
                        requested,
                        baseCanvas,
                        projectionEye,
                        childAperture,
                        initialScale,
                        resizablePane,
                    )
                } else if (keepGeometry && savedPaneSize != null)
                    requested.copy(
                        mesh =
                            resources.baseGeometry
                                ?.mesh
                                ?.forPaneExtent(requested.width, requested.height)
                    )
                else if (keepGeometry && old != null)
                    requested.copy(width = old.width, height = old.height, mesh = old.mesh)
                else requested
            fun shape(surface: MagnifiedWindow): SurfaceEntity.Shape {
                if (!RenderPolicy.CustomMeshes || !surface.spherical || surface.mesh == null) {
                    val border = if (showFrame) .01f * surface.units else 0f
                    return SurfaceEntity.Shape.Quad(
                        FloatSize2d(surface.width + border, surface.height + border)
                    )
                }
                return nativeVideoMesh(
                    if (showFrame) framedMagnifierGeometry(surface)
                    else
                        surface.mesh?.let {
                            VideoGeometry(it.positions, it.videoTexCoords, it.indices)
                        }
                            ?: clippedVideoGeometry(
                                surface.width,
                                surface.height,
                                null,
                                floatArrayOf(0f, 0f, 1f, 1f),
                                0f,
                            )
                )
            }
            val reusedSurface = resources.entity != null
            if (resources.entity == null) {
                delay(
                    32
                ) // Let the existing desktop's pending mesh commands flush before allocating a
                // surface.
                val pixelSize =
                    if (sphericalFit)
                        WindowCaptureFormat.size(
                            RenderPolicy.WindowDimension,
                            RenderPolicy.WindowDimension,
                        )
                    else
                        WindowCaptureFormat.canvasSize(
                            target.sourceWidth,
                            target.sourceHeight,
                        )
                val initialShape =
                    if (baseCanvas != null) {
                        val mesh = requireNotNull(baseCanvas.mesh)
                        nativeVideoMesh(
                            VideoGeometry(mesh.positions, mesh.videoTexCoords, mesh.indices)
                        )
                    } else shape(target)
                val uploadBytes = nativeShapeUploadBytes(initialShape)
                check(NativeMeshBudget.accepts(uploadBytes)) {
                    "Pane mesh exceeds the native upload budget"
                }
                fun createSurface(): Boolean {
                    resources.retain(initialShape)
                    resources.surfaceGeneration++
                    val entity =
                        resources.lifecycle.allocate {
                            journalShape(resources.tag(), initialShape)
                            NativeJournal.native(
                                resources.tag(),
                                "create",
                                "target=video canvas=${(baseCanvas ?: target).width}x${(baseCanvas ?: target).height} blend=${if(sphericalFit)"transparent" else "opaque"}",
                            ) {
                                SurfaceEntity.create(
                                    session,
                                    shape = initialShape,
                                    parent = null,
                                    superSampling = SurfaceEntity.SuperSampling.NONE,
                                    mediaBlendingMode =
                                        if (sphericalFit)
                                            SurfaceEntity.MediaBlendingMode.TRANSPARENT
                                        else SurfaceEntity.MediaBlendingMode.OPAQUE,
                                )
                            }
                        }
                    resources.entity = entity
                    NativeJournal.record(
                        resources.tag(),
                        "created",
                        "target=video entity=${System.identityHashCode(entity)} shape=${System.identityHashCode(initialShape)}",
                    )
                    resources.countRetired = NativeJournal.videoAllocated(resources.tag())
                    resources.baseGeometry = baseCanvas ?: target
                    resources.show(entity, "video", false)
                    return true
                }
                while (!connection.tryNativeMeshUpdate(uploadBytes, ::createSurface)) delay(32)
                val entity = checkNotNull(resources.entity)
                // Initialize the backing before a producer can encounter a 1×1 placeholder.
                resources.initializeTexture(target.mesh?.planar == false, pixelSize, ::delay) {
                    update ->
                    connection.tryNativeMeshUpdate(submit = update)
                }
                if (!receiveInput || target.mesh?.planar == false)
                    NativeJournal.native(resources.tag(), "collider-disable", "target=video") {
                        SurfaceInput.disableCollider(entity)
                    }
                if (receiveInput && target.mesh?.planar != false) {
                    val pointer = SpatialPointerComponent.create(session)
                    NativeJournal.native(resources.tag(), "pointer-attach", "target=video") {
                        entity.addComponent(pointer)
                    }
                    pointer.spatialPointerIcon = SpatialPointerIcon.NONE
                }
                val listener: (InputEvent) -> Unit = listener@{ event ->
                    val active = resources.rendered?.takeIf { resources.visible } ?: return@listener
                    val expected = resources.inputEntity
                    val hit = event.hitInfoList.firstOrNull { it.inputEntity === expected }
                    val mesh = resources.mesh
                    val capturedMove =
                        event.action == InputEvent.Action.MOVE ||
                            event.action == InputEvent.Action.UP
                    val ray = lazy { surfaceInputRay(session, root, event) }
                    val retained = resources.retainedFrame
                    val sphere =
                        retained?.canvasSphere
                            ?: resources.baseGeometry?.mesh?.takeIf { sphericalFit }
                    val inputMesh = sphere ?: mesh
                    val factor = retained?.presentationScale ?: resources.presentationScale
                    val activeSphere = sphere?.let {
                        retained?.presentedSphere ?: resources.presentedSphere ?: it
                    }
                    // Native hit data is timestamped with the collider. Do not resolve it
                    // against the newer viewer-relative pose while the pane is moving.
                    val eventLocal =
                        hit?.hitPosition
                            ?.let { point ->
                                eventMatrixHit(
                                    floatArrayOf(point.x, point.y, point.z),
                                    hit.transform.data,
                                    inputMesh?.width ?: active.width / factor,
                                    inputMesh?.height ?: active.height / factor,
                                    inputMesh,
                                    (expected ?: entity).getScale(Space.ACTIVITY),
                                    rayDirection =
                                        if (inputMesh != null)
                                            floatArrayOf(
                                                event.direction.x,
                                                event.direction.y,
                                                event.direction.z,
                                            )
                                        else null,
                                    rayOrigin =
                                        if (inputMesh != null)
                                            floatArrayOf(
                                                event.origin.x,
                                                event.origin.y,
                                                event.origin.z,
                                            )
                                        else null,
                                )
                            }
                            ?.let { point -> FloatArray(3) { point[it] * factor } }
                    val aperture =
                        if (activeSphere == null) null
                        else if (eventLocal != null)
                            sphericalPanePoint(active, activeSphere, eventLocal)
                        else if (hit == null && capturedMove)
                            sphericalPaneContact(active, activeSphere, ray.value)
                        else null
                    val local =
                        if (sphere != null) aperture?.first
                        else
                            eventLocal
                                ?: (if (hit != null || capturedMove)
                                    surfaceInputHit(
                                        ray.value,
                                        active.pose,
                                        active.width,
                                        active.height,
                                        active.mesh,
                                    )
                                else null)
                    val uv =
                        if (sphere != null) aperture?.second
                        else
                            local?.let { point ->
                                val flat = active.mesh?.unproject(point) ?: point
                                val u = flat[0] / active.width + .5f
                                val v = .5f - flat[1] / active.height
                                if (u in -.001f..1.001f && v in -.001f..1.001f)
                                    u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f)
                                else null
                            }
                    val pointerSide = event.pointerType.toString()
                    val handInput = event.source == InputEvent.Source.HANDS
                    val side =
                        if (
                            handInput &&
                                pointerSide == "DEFAULT" &&
                                pointerEventContinues(event.action)
                        )
                            resources.capturedHands.singleOrNull() ?: pointerSide
                        else pointerSide
                    if (handInput) {
                        if (
                            event.action == InputEvent.Action.DOWN ||
                                side in resources.capturedHands &&
                                    pointerEventContinues(event.action)
                        ) {
                            traceNativeDrag(
                                topologyNow.value ?: "pane:${active.id}",
                                side,
                                event.action.toString(),
                                event.timestamp.toString(),
                                hit != null,
                                hit?.hitPosition != null,
                                uv?.first,
                                uv?.second,
                            )
                        }
                        if (
                            event.action == InputEvent.Action.DOWN &&
                                local != null &&
                                side in setOf("LEFT", "RIGHT")
                        )
                            resources.capturedHands.add(side)
                        if (
                            event.action == InputEvent.Action.UP ||
                                event.action == InputEvent.Action.CANCEL
                        )
                            resources.capturedHands.remove(side)
                    }
                    if (hit != null)
                        updateSurfaceAimingIcon(
                            expected,
                            event.source == InputEvent.Source.GAZE_AND_GESTURE ||
                                connection.cursorLocation?.key == topologyNow.value && handInput,
                        )
                    val keepHover = handInput && event.action == InputEvent.Action.UP && uv == null
                    if (handInput && !keepHover) {
                        if (
                            event.action == InputEvent.Action.HOVER_EXIT ||
                                event.action == InputEvent.Action.CANCEL
                        )
                            hoverNow.value(side, null, null)
                        else {
                            val contact =
                                local
                                    ?.takeIf { uv != null }
                                    ?.let { transformPoint(active.pose, it) }
                            hoverNow.value(
                                side,
                                uv?.let { magnifierContentPoint(active, it) },
                                contact,
                            )
                            if (event.action == InputEvent.Action.HOVER_ENTER)
                                android.util.Log.i(
                                    "Floatdesk",
                                    "pane beam enter key=${topologyNow.value} curved=${active.mesh!=null} side=$side uv=$uv contact=${contact?.contentToString()}",
                                )
                            if (
                                topologyNow.value != "reference" &&
                                    event.action == InputEvent.Action.HOVER_MOVE
                            ) {
                                val previous = resources.hoverTraceUv.put(side, uv)
                                val jump =
                                    previous != null &&
                                        uv != null &&
                                        (kotlin.math.abs(uv.first - previous.first) > .15f ||
                                            kotlin.math.abs(uv.second - previous.second) > .15f)
                                val now = android.os.SystemClock.uptimeMillis()
                                val interval = if (jump) 100L else 500L
                                if (now - resources.hoverTraceAt >= interval) {
                                    resources.hoverTraceAt = now
                                    val frame = resources.stream?.presentedFrame()
                                    android.util.Log.i(
                                        "Floatdesk",
                                        "pane beam sample ${resources.tag()} side=$side event=${event.timestamp} jump=$jump previous=$previous uv=$uv hit=${hit?.hitPosition} local=${local?.contentToString()} contact=${contact?.contentToString()} ray=${event.origin}/${event.direction} extent=${active.width}x${active.height} input=${mesh?.width}x${mesh?.height} canvas=${sphere?.width}x${sphere?.height} scale=$factor source=${frame?.source?.width}x${frame?.source?.height} pts=${frame?.pts}",
                                    )
                                }
                            }
                        }
                    }
                    if (freeMode.value && event.source == InputEvent.Source.HANDS) {
                        val usableSide = side in setOf("LEFT", "RIGHT")
                        val hadContact = usableSide && side in resources.freeContacts
                        if (
                            usableSide &&
                                local != null &&
                                uv != null &&
                                uv.first in 0f..1f &&
                                uv.second in 0f..1f
                        )
                            resources.freeContacts[side] = uv
                        if (
                            usableSide &&
                                (event.action == InputEvent.Action.HOVER_EXIT ||
                                    event.action == InputEvent.Action.CANCEL)
                        )
                            resources.freeContacts.remove(side)
                        val hasContact = usableSide && side in resources.freeContacts
                        if (
                            hadContact != hasContact ||
                                event.action == InputEvent.Action.DOWN ||
                                event.action == InputEvent.Action.UP ||
                                event.action == InputEvent.Action.CANCEL ||
                                event.action == InputEvent.Action.HOVER_EXIT
                        ) {
                            android.util.Log.i(
                                "FloatdeskGrab",
                                "pane contact key=${topologyKey ?: "window:${active.id}"} " +
                                    "side=$side pointerType=$pointerSide captured=${resources.capturedHands.sorted()} " +
                                    "action=${event.action} eventTime=${event.timestamp} hit=${hit!=null} " +
                                    "uv=$uv local=${local?.contentToString()} stored=${resources.freeContacts[side]} tracked=${side in tracking.points} " +
                                    "pinched=${side in tracking.pinched} contacts=${resources.freeContacts.keys.sorted()}",
                            )
                        }
                    }
                    val pointerKey =
                        (if (event.source == InputEvent.Source.GAZE_AND_GESTURE) "gaze:"
                        else "hand:") + side
                    val pointing =
                        uv != null &&
                            event.action != InputEvent.Action.HOVER_EXIT &&
                            event.action != InputEvent.Action.CANCEL
                    if (
                        !keepHover &&
                            (if (pointing) resources.hovering.add(pointerKey)
                            else resources.hovering.remove(pointerKey))
                    )
                        pointerHoverNow.value(
                            resources.hovering.any { it.startsWith("hand:") },
                            resources.hovering.any { it.startsWith("gaze:") },
                        )
                    if (
                        moveMode.value &&
                            event.action == InputEvent.Action.DOWN &&
                            local != null &&
                            !resources.resizing &&
                            !resources.moving &&
                            !resources.free.engaged
                    ) {
                        val head = viewer.get()
                        if (head != null) {
                            resources.dragged = false
                            val ray = ray.value
                            val handSide =
                                side.takeIf { it == "LEFT" || it == "RIGHT" }
                                    ?: tracking.pinched
                                        .filter { it in tracking.points }
                                        .singleOrNull()
                            val hand = handSide?.let { tracking.points[it] }
                            resources.drag.begin(
                                active,
                                head,
                                ray.first,
                                ray.second,
                                transformPoint(active.pose, local),
                                hand,
                            )
                            resources.dragHandSide = handSide.takeIf { hand != null }
                            resources.dragSide = side
                            resources.moveContact = uv
                            resources.moveStarted = tracking.nowMs
                            resources.moving = true
                            movingNow.value(true)
                        }
                    }
                    if (
                        event.action == InputEvent.Action.MOVE &&
                            resources.moving &&
                            side == resources.dragSide &&
                            resources.dragHandSide == null &&
                            !resources.resizing
                    ) {
                        val head = viewer.get()
                        if (head != null) {
                            val ray = ray.value
                            val proposed = resources.drag.move(head, ray.first, ray.second)
                            if (proposed != null) {
                                if (!resources.dragged) movingNow.value(true)
                                resources.dragged = true
                                resources.freePlaced = true
                                resources.pending =
                                    angularMagnifierPlacement(
                                        active,
                                        head,
                                        units(),
                                        proposed,
                                        origin = placementOriginNow.value ?: head,
                                    )
                            }
                        }
                    }
                    if (
                        (event.action == InputEvent.Action.UP ||
                            event.action == InputEvent.Action.CANCEL) && side == resources.dragSide
                    ) {
                        finishPlacement()
                        resources.drag.clear()
                        resources.dragSide = null
                        resources.dragHandSide = null
                        resources.moving = false
                        movingNow.value(false)
                    }
                    if (event.action == InputEvent.Action.DOWN && !resources.moving) {
                        resources.dragged = false
                    }
                }
                resources.listener = listener
            }
            val entity = resources.entity!!
            val fixedCanvas =
                baseCanvas?.mesh?.takeIf { savedPaneSize != null && companionOwnerId == null }
            val initialPresentationScale =
                if (requested.fixed) 1f
                else
                    fixedCanvas?.let {
                        retainedDesktopClearanceScale(requested, it, tracking.desktopSphereRadius)
                    } ?: initialScale
            val initialSphere =
                (childSphere ?: fixedCanvas?.takeIf { initialPresentationScale < 1f })
                    ?.uniformlyScaled(initialPresentationScale)
            val initialPresentation =
                if (initialSphere != null)
                    target.copy(
                        pose = aimRetainedPaneSphere(requested.pose, initialSphere, projectionEye),
                        width = target.width * initialPresentationScale,
                        height = target.height * initialPresentationScale,
                        mesh = target.mesh?.uniformlyScaled(initialPresentationScale),
                    )
                else target
            val initialRetainedFrame =
                if (sphericalFit && baseCanvas != null)
                    retainedPaneFrame(initialPresentation, baseCanvas, initialPresentationScale)
                else null
            val initialSubmitted = initialRetainedFrame?.pane ?: initialPresentation
            val p = initialPresentation.pose
            val q = p.rotation
            val targetPose =
                Pose(
                    Vector3(p.position[0], p.position[1], p.position[2]),
                    Quaternion(q[0], q[1], q[2], q[3]),
                )
            resources.mesh =
                (initialRetainedFrame?.canvasAperture?.mesh ?: target.mesh)?.takeIf {
                    RenderPolicy.CustomMeshes && !it.planar
                }
            resources.retainedFrame = initialRetainedFrame
            resources.rendered = initialSubmitted
            resources.authoredSize = authoredSize
            placementNow.value(initialSubmitted, false)
            val base = resources.baseGeometry ?: target
            NativeJournal.native(
                resources.tag(),
                "parent",
                "target=video entity=${System.identityHashCode(entity)} parent=${System.identityHashCode(root)}",
            ) {
                entity.parent = root
            }
            entity.setPose(targetPose)
            val submittedScale =
                if (savedPaneSize != null && !sphericalFit)
                    Vector3(target.width / base.width, target.height / base.height, 1f)
                else Vector3(1f, 1f, 1f)
            val initialEntityScale =
                initialRetainedFrame?.presentationScale ?: initialPresentationScale
            entity.setScale(submittedScale * initialEntityScale)
            resources.presentationScale = initialEntityScale
            resources.presentationSizeScale = initialRetainedFrame?.sizeScale ?: 1f
            resources.presentedSphere = initialRetainedFrame?.presentedSphere ?: initialSphere
            logMagnifierSubmission(if (reusedSurface) "reuse" else "start", target, entity)
            if (receiveInput) {
                val mesh = resources.mesh
                if (mesh != null) {
                    if (resources.curvedInput == null) {
                        val inputPane = initialRetainedFrame?.canvasAperture ?: target
                        val collider = resources.attachCurvedInput {
                            CurvedMonitorInput.create(
                                session,
                                entity,
                                if (sphericalFit) inputPane.mesh ?: mesh else base.mesh ?: mesh,
                                6,
                                4,
                                if (sphericalFit) inputPane.width else base.width,
                                if (sphericalFit) inputPane.height else base.height,
                                resources.tag(),
                                resources.listener!!,
                            )
                        }
                        resources.show(collider.entity, "collider", false)
                    } else {
                        val inputPane = initialRetainedFrame?.canvasAperture ?: target
                        resources.updateRetainedCollider(
                            sphericalFit,
                            inputPane.mesh ?: mesh,
                            inputPane.width,
                            inputPane.height,
                        )
                    }
                } else if (resources.flatInput == null) {
                    resources.attachFlatInput {
                        val component = NativeMonitorInput.create(session, resources.listener!!)
                        NativeJournal.native(resources.tag(), "collider-attach", "target=video") {
                            check(entity.addComponent(component))
                        }
                        component
                    }
                }
            }
            val generation = ++resources.generation
            if (ticket != null)
                presentationDeadline =
                    android.os.SystemClock.uptimeMillis() +
                        VideoSurfaceTransactions.PresentationTimeoutMs
            var shown = false
            val mirrorMapping = java.util.concurrent.atomic.AtomicReference<ScreenPresentation?>()
            fun publishForeground() {
                val geometry = resources.rendered
                val frame = resources.stream?.presentedFrame()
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
                    if (topologyKey != null && geometry != null)
                        SubmittedPane(
                            topologyKey,
                            companionOwnerId ?: captureId ?: target.id,
                            regionId ?: target.id.takeIf { companionOwnerId != null },
                            resources.surfaceGeneration,
                            generation,
                            geometry,
                            source,
                            frame?.pts,
                            mirrorMapping.get(),
                        )
                    else null
                submittedSurfaces.update(resources, pane, shown && resources.visible)
                val revision = placementRevisionNow.value
                if (
                    topologyKey?.startsWith("shell:") == true &&
                        pane != null &&
                        shown &&
                        resources.visible &&
                        revision != submittedLayoutRevision
                ) {
                    val requested = windowNow.value
                    android.util.Log.i(
                        "FloatdeskLayout",
                        "op=submitted_panel key=$topologyKey revision=$revision surface_generation=${resources.surfaceGeneration} producer_generation=$generation requested=${requested?.width}x${requested?.height} submitted=${pane.geometry.width}x${pane.geometry.height} source=${frame?.source?.width}x${frame?.source?.height} frame=${frame?.pts}",
                    )
                    submittedLayoutRevision = revision
                }
            }
            if (!desktopMirror)
                resources.attachCapture {
                    val captureAperture =
                        paneCaptureAperture(
                            initialRetainedFrame?.canvasAperture ?: target,
                            baseCanvas,
                            sphericalFit,
                            childAperture,
                            resizablePane,
                        )
                    val output = entity.getSurface()
                    NativeJournal.native(
                        resources.tag(),
                        "producer-attach",
                        "source=${captureId ?: target.id} entity=${System.identityHashCode(entity)} output=${System.identityHashCode(output)} capture_epoch=$captureEpoch stream_generation=$generation",
                    ) {
                        connection.windowCaptures.attach(
                            captureId ?: target.id,
                            output,
                            {
                                revealPaneFirstFrame(
                                    regionId,
                                    companionOwnerId != null,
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
                                    retryPolicy.reset()
                                    failureToken = 0
                                    resources.visible = true
                                    resources.hasFrame = true
                                    resources.show(entity, "video", true)
                                    resources.curvedInput?.entity?.let {
                                        resources.show(it, "collider", true)
                                    }
                                    publishForeground()
                                    android.util.Log.i(
                                        "Floatdesk",
                                        "pane ready key=$topologyKey id=${target.id}",
                                    )
                                    readyNow.value()
                                }
                            },
                            { message ->
                                if (resources.generation == generation) {
                                    resources.visible = false
                                    submittedSurfaces.withdraw(resources)
                                    if (!retainLastFrame || !resources.hasFrame)
                                        resources.show(entity, "video", false)
                                    hoverNow.value("LEFT", null, null)
                                    hoverNow.value("RIGHT", null, null)
                                    clearPointerHover()
                                    errorNow.value(message)
                                    failureToken++
                                }
                            },
                            regionId = regionId,
                            previewBounds = previewBounds,
                            transparentFit = captureAperture.transparentFit,
                            aperture = captureAperture.aperture,
                            expectedRegionSize =
                                if (regionId != null) target.sourceWidth to target.sourceHeight
                                else null,
                        )
                    }
                }
            fun updateStreamFrame(pane: MagnifiedWindow) {
                val canvasWidth = baseCanvas?.width ?: (pane.width + .01f * pane.units)
                val canvasHeight = baseCanvas?.height ?: (pane.height + .01f * pane.units)
                resources.stream?.update(
                    if (showFrame) .005f * pane.units / canvasWidth else 0f,
                    if (showFrame) .005f * pane.units / canvasHeight else 0f,
                    showFrame && pinNow.value,
                    if (sphericalFit) 1f else pane.width / pane.height,
                    paneCaptureAperture(
                            pane,
                            baseCanvas,
                            sphericalFit,
                            childAperture,
                            resizablePane,
                        )
                        .aperture,
                )
            }
            updateStreamFrame(initialRetainedFrame?.canvasAperture ?: target)
            var prior = initialPresentation
            var inkAt = Long.MIN_VALUE
            val mirrorInk = java.util.concurrent.atomic.AtomicReference(VideoAim())
            val mirror =
                if (desktopMirror)
                    VideoMirror(
                        entity.getSurface(),
                        minFrameIntervalNs = {
                            if (connection.limitOptionalRendering) 66_666_667L else 33_333_333L
                        },
                        ink = mirrorInk::get,
                        desktopMappingPresented = mirrorMapping::set,
                    )
                else null
            while (isActive) {
                withFrameNanos {}
                if (entity.isDisposed) return@LaunchedEffect
                if (
                    !session.lifecycleOwner.lifecycle.currentState.isAtLeast(
                        androidx.lifecycle.Lifecycle.State.RESUMED
                    )
                ) {
                    delay(100)
                    continue
                }
                val now = android.os.SystemClock.uptimeMillis()
                if (mirror != null) {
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
                        resources.show(entity, "video", true)
                        resources.curvedInput?.entity?.let { resources.show(it, "collider", true) }
                        publishForeground()
                        readyNow.value()
                    }
                }
                if (shown) settle("presented")
                else if (now >= presentationDeadline) settle("timeout")
                if (!shown || !connection.isVideoActive()) {
                    delay(80)
                    continue
                }
                if (inkAt == Long.MIN_VALUE || now - inkAt >= 32) {
                    inkAt = now
                    val wire = connection.cursorWires[topologyKey]
                    val renderedPane = resources.rendered
                    fun surfaceCoordinates(values: FloatArray): FloatArray {
                        val rect = paneVideoContentRect(target, baseCanvas, showFrame)
                        return FloatArray(values.size) { i ->
                            if (i % 2 == 0) rect.left + values[i] * (rect.right - rect.left)
                            else rect.top + values[i] * (rect.bottom - rect.top)
                        }
                    }
                    val ink = surfaceCoordinates(wire ?: floatArrayOf())
                    val keyLabel =
                        connection.typingLabel(now)?.takeIf {
                            connection.typingWindow == renderedPane?.id
                        }
                    val cue =
                        if (keyLabel != null && renderedPane != null)
                            VideoKeyLabel(
                                keyLabel,
                                paneVideoContentRect(target, baseCanvas, showFrame),
                            )
                        else null
                    val colors = FloatArray(ink.size / 4 * 3) { listOf(.6f, .85f, 1f)[it % 3] }
                    val location = connection.cursorLocation?.takeIf { it.key == topologyKey }
                    val rect = paneVideoContentRect(target, baseCanvas, showFrame)
                    val submission = submittedSurfaces.pane(topologyKey ?: "")
                    val source = submission?.source
                    val uv =
                        if (location != null && source != null)
                            cursorSourceUv(
                                location,
                                source.left,
                                source.top,
                                source.right - source.left,
                                source.bottom - source.top,
                            )
                        else if (location != null && desktopMirror)
                            connection.workspaceInfo.value?.bounds()?.let { bounds ->
                                cursorSourceUv(
                                        location,
                                        bounds[0].toFloat(),
                                        bounds[1].toFloat(),
                                        bounds[2].toFloat(),
                                        bounds[3].toFloat(),
                                    )
                                    ?.let {
                                        connection
                                            .presentation()
                                            .extendedDisplayPoint(it.first, it.second)
                                    }
                            }
                        else null
                    val glow =
                        if (renderedPane != null && uv != null)
                            viewer.get()?.let { head ->
                                val range =
                                    distance(
                                        magnifierCursorPoint(renderedPane, uv.first, uv.second),
                                        head.position,
                                    )
                                videoCursorGlow(
                                    uv,
                                    rect,
                                    renderedPane.width,
                                    renderedPane.height,
                                    range,
                                )
                            }
                        else null
                    val overlay =
                        VideoAim(
                            ink,
                            opacity = .85f,
                            colors = colors,
                            keyLabel = cue,
                            cursorGlow = glow,
                        )
                    resources.stream?.overlay(overlay)
                    if (mirror != null) {
                        val focus = mirrorOverlayNow.value?.invoke()
                        mirrorInk.set(
                            if (focus == null) overlay
                            else
                                overlay.copy(
                                    segments = overlay.segments + focus.segments,
                                    colors = overlay.colors + focus.colors,
                                )
                        )
                    }
                }
                val head = viewer.get() ?: continue
                var freeJustReleased = false
                if (freeMode.value && !resources.resizing) {
                    val active = resources.rendered ?: prior
                    val current =
                        MonitorPlacement(
                            "pane",
                            "pane",
                            active.pose,
                            active.width,
                            active.height,
                            0f,
                            active.sourceWidth,
                            active.sourceHeight,
                            0,
                        )
                    val freeState =
                        "key=${topologyKey ?: "window:${active.id}"} contacts=${resources.freeContacts.keys.sorted()} " +
                            "tracked=${tracking.points.keys.filter{it=="LEFT" || it=="RIGHT"}.sorted()} " +
                            "pinched=${tracking.pinched.filter{it=="LEFT" || it=="RIGHT"}.sorted()} " +
                            "busy=${resources.free.busy} engaged=${resources.free.engaged} moving=${resources.moving} resizing=${resources.resizing}"
                    if (resources.freeTraceReadiness != freeState) {
                        resources.freeTraceReadiness = freeState
                        android.util.Log.i(
                            "FloatdeskGrab",
                            "pane readiness $freeState sampleAt=${tracking.nowMs}",
                        )
                    }
                    val wasEngaged = resources.free.engaged
                    val targetKey = topologyKey ?: "window:${active.id}"
                    val targetFrame =
                        TwoHandTargetFrame(
                            targetKey,
                            current,
                            active.mesh,
                            placementOriginNow.value,
                        )
                    val frameContacts =
                        resources.freeContacts.mapNotNull { (side, uv) ->
                            retainedPaneContactLocal(active, uv)?.let {
                                TwoHandContact(targetKey, side, it)
                            }
                        }
                    if (
                        !wasEngaged &&
                            frameContacts.size == 2 &&
                            resources.freeContacts.keys.containsAll(listOf("LEFT", "RIGHT"))
                    )
                        resources.free.acquire(targetFrame, frameContacts, tracking)
                    // A second hand takes over a one-hand drag; the two-hand release commits the
                    // placement.
                    if (resources.free.engaged && resources.moving) {
                        resources.drag.clear()
                        resources.dragHandSide = null
                        resources.dragSide = null
                        resources.moving = false
                    }
                    val update = resources.free.advance(targetFrame, tracking)
                    if (update.wasEngaged && !update.engaged) {
                        // Preserve the controller's final pose and physical extent, then
                        // pass it through the same retained-sphere submission path below.
                        resources.freePlaced = true
                        resources.pending =
                            update.placement?.let { applyTwoHandPlacement(active, it) }
                                ?: resources.rendered
                                ?: active
                        resources.dragged = true
                        android.util.Log.i(
                            "FloatdeskGrab",
                            "pane pair commit key=$targetKey " +
                                "controller=${update.placement?.physicalWidthM}x${update.placement?.physicalHeightM} " +
                                "rendered=${resources.rendered?.width}x${resources.rendered?.height} " +
                                "pending=${resources.pending?.width}x${resources.pending?.height} pose=${resources.pending?.pose?.position?.contentToString()}",
                        )
                    } else
                        update.placement?.let { next ->
                            resources.freePlaced = true
                            resources.pending = applyTwoHandPlacement(active, next)
                            resources.dragged = true
                        }
                    if (wasEngaged != resources.free.engaged) {
                        if (wasEngaged) freeJustReleased = true else movingNow.value(true)
                    }
                    if (topologyKey != null) {
                        val guide =
                            resources.free.guide
                                ?: resources.freeContacts
                                    .takeIf { it.size == 2 }
                                    ?.let {
                                        val left =
                                            retainedPaneContactLocal(active, it.getValue("LEFT"))
                                        val right =
                                            retainedPaneContactLocal(active, it.getValue("RIGHT"))
                                        if (left != null && right != null)
                                            previewGrabGuide(
                                                current,
                                                left,
                                                right,
                                                tracking,
                                                active.mesh,
                                            )
                                        else null
                                    }
                        if (guide == null) tracking.paneGuides.remove(topologyKey)
                        else tracking.paneGuides[topologyKey] = guide
                    }
                } else {
                    if (resources.freeTraceReadiness != null) {
                        resources.freeTraceReadiness = null
                        android.util.Log.i(
                            "FloatdeskGrab",
                            "pane readiness disabled key=${topologyKey ?: "window:${windowNow.value?.id}"} " +
                                "enabled=${freeMode.value} resizing=${resources.resizing} sampleAt=${tracking.nowMs}",
                        )
                    }
                    topologyKey?.let { tracking.paneGuides.remove(it) }
                    if (resources.free.busy) {
                        resources.free.cancel()
                        movingNow.value(false)
                    }
                }
                if (
                    resources.moving &&
                        (!moveMode.value ||
                            resources.dragHandSide?.let {
                                tracking.nowMs - resources.moveStarted >= 120 &&
                                    it !in tracking.pinched
                            } == true)
                ) {
                    finishPlacement()
                    resources.drag.clear()
                    resources.dragHandSide = null
                    resources.dragSide = null
                    resources.moving = false
                    movingNow.value(false)
                }
                if (resources.moving && !resources.resizing) {
                    // Mixed gaze input can arrive before the joint sampler confirms which hand
                    // pinched.
                    // Bind once it becomes unambiguous, without switching hands or jumping
                    // position.
                    if (resources.dragHandSide == null) {
                        val side =
                            resources.dragSide?.takeIf { it == "LEFT" || it == "RIGHT" }
                                ?: tracking.pinched.filter { it in tracking.points }.singleOrNull()
                        val hand = side?.let { tracking.points[it] }
                        val pane = windowNow.value
                        val uv = resources.moveContact
                        if (hand != null && pane != null && uv != null) {
                            val flat =
                                floatArrayOf(
                                    (uv.first - .5f) * pane.width,
                                    (.5f - uv.second) * pane.height,
                                    0f,
                                )
                            val contact =
                                transformPoint(pane.pose, pane.mesh?.project(flat) ?: flat)
                            resources.drag.begin(
                                pane,
                                head,
                                head.position,
                                FloatArray(3) { contact[it] - head.position[it] },
                                contact,
                                hand,
                            )
                            resources.dragHandSide = side
                        }
                    }
                    val hand = resources.dragHandSide?.let { tracking.points[it] }
                    val active = windowNow.value
                    if (hand != null && active != null) {
                        resources.drag.moveHand(head, hand)?.let { proposed ->
                            resources.dragged = true
                            resources.freePlaced = true
                            resources.pending =
                                angularMagnifierPlacement(
                                    active,
                                    head,
                                    units(),
                                    proposed,
                                    updateMesh = false,
                                    origin = placementOriginNow.value ?: head,
                                )
                        }
                    }
                }
                // Transient panes follow their parent by pose only. Their submitted
                // canvas and aperture stay intact until capture dimensions change.
                resources.applyPlacementRevision(placementRevisionNow.value)
                // While a pair is held, a brief missing pinch sample must not redraw
                // the authored window underneath the still-visible manipulation.
                val authoredNow = windowNow.value
                val retainedNow =
                    resources.rendered?.takeIf {
                        it.id == authoredNow?.id && resources.free.busy
                    }
                val current =
                    (resources.pending ?: retainedNow ?: authoredNow)?.let(::surfaceMode)
                        ?: continue
                resources.pending = null
                val projectionEye =
                    if (
                        resources.moving ||
                            resources.resizing ||
                            resources.free.engaged ||
                            freeJustReleased
                    )
                        head
                    else placementViewerNow.value ?: head
                val frame =
                    if (projectFrame) magnifierFrame(current, prior, projectionEye, units(), false)
                    else projectPaneAtPlacement(current, prior, projectionEye, false)
                val presented = fitForeground(frame, projectionEye, prior)
                val previousPresentationScale = resources.presentationScale.coerceAtLeast(.0001f)
                val nativeSphere = baseCanvas?.mesh ?: target.mesh?.takeUnless { it.planar }
                val layerScale =
                    when {
                        target.fixed -> 1f
                        nativeSphere != null &&
                            (resources.freePlaced ||
                                childAperture ||
                                foregroundOwnerKey != null ||
                                foregroundBelowNow.value.isNotEmpty()) ->
                            retainedPaneDepthScale(presented.pose, projectionEye, nativeSphere)
                        fixedCanvas != null ->
                            retainedDesktopClearanceScale(
                                presented,
                                fixedCanvas,
                                tracking.desktopSphereRadius,
                            )
                        foregroundOwnerKey != null || foregroundBelowNow.value.isNotEmpty() ->
                            presented.width / target.width
                        else -> 1f
                    }
                val retainedFrame =
                    if (sphericalFit && baseCanvas != null && !resources.resizing)
                        retainedPaneFrame(presented, baseCanvas, layerScale)
                    else null
                val projectedScale = retainedFrame?.presentationScale ?: layerScale
                val appliedScale =
                    if (resources.resizing) resources.presentationScale else projectedScale
                val localPresented =
                    retainedFrame?.canvasAperture
                        ?: if (nativeSphere != null)
                            retainedPaneCanvasFrame(presented, appliedScale)
                        else retainedPaneCanvasFrame(presented, previousPresentationScale)
                val sizeScale =
                    retainedFrame?.sizeScale
                        ?: (localPresented.width / target.width).takeIf { it.isFinite() && it > 0f }
                        ?: 1f
                val sizeScaleChanged =
                    kotlin.math.abs(sizeScale - resources.presentationSizeScale) > .001f
                val desiredEntityScale =
                    retainedFrame?.presentationScale
                        ?: layerScale * (if (nativeSphere == null) sizeScale else 1f)
                val scaleChanged =
                    kotlin.math.abs(desiredEntityScale - resources.presentationScale) > .001f
                if (!resources.resizing) {
                    resources.presentationScale = desiredEntityScale
                    resources.presentationSizeScale = sizeScale
                    resources.presentedSphere =
                        retainedFrame?.presentedSphere ?: nativeSphere?.uniformlyScaled(layerScale)
                    if (scaleChanged || sizeScaleChanged)
                        entity.setScale(submittedScale * desiredEntityScale)
                }
                val placedSphere = resources.presentedSphere ?: nativeSphere
                val actualPose =
                    when {
                        target.fixed -> presented.pose
                        placedSphere == null -> presented.pose
                        foregroundOwnerKey != null ||
                            foregroundBelowNow.value.isNotEmpty() ||
                            baseCanvas != null && (presented.anchoredPlacement || childAperture) ->
                            aimRetainedPaneSphere(presented.pose, placedSphere, projectionEye)
                        baseCanvas != null || resources.freePlaced ->
                            centerPaneSphere(presented.pose, placedSphere, projectionEye)
                        else -> presented.pose
                    }
                val next =
                    retainedFrame?.pane?.copy(pose = actualPose)
                        ?: localPresented.copy(
                            pose = actualPose,
                            width = localPresented.width * appliedScale,
                            height = localPresented.height * appliedScale,
                            mesh = localPresented.mesh?.uniformlyScaled(appliedScale),
                        )
                if (moveMode.value) {
                    resources.corners.update(
                        session,
                        entity,
                        target.width,
                        target.height,
                        units(),
                        next.layerDistanceM,
                        tracking,
                        resources.hovering.isNotEmpty() && !resources.free.engaged,
                        target.mesh?.takeUnless { it.planar },
                        connection::tryCornerMeshUpdate,
                        connection::tryAuxiliarySurfaceUpdate,
                    ) { active, factor ->
                        val start =
                            resources.resizeStart ?: prior.also { resources.resizeStart = it }
                        resources.resizing = active
                        resources.resizeFactor = factor
                        if (active) {
                            movingNow.value(true)
                        } else {
                            android.util.Log.i(
                                "FloatdeskLayout",
                                "op=resize_release pane=${resources.journalKey} owner=${resources.journalOwner} factor=$factor start=${start.width}x${start.height} scale=${resources.presentationScale}",
                            )
                            if (kotlin.math.abs(factor - 1f) > .0001f) {
                                val authored = windowNow.value ?: start
                                placementNow.value(resizedMagnifier(authored, factor), true)
                            } else
                                entity.setScale(
                                    submittedScale *
                                        (resources.presentationScale *
                                            (if (nativeSphere == null)
                                                resources.presentationSizeScale
                                            else 1f))
                                )
                            resources.resizeStart = null
                            movingNow.value(false)
                        }
                    }
                } else {
                    resources.corners.cancel()
                    if (resources.resizing) {
                        entity.setScale(
                            submittedScale *
                                (resources.presentationScale *
                                    (if (nativeSphere == null) resources.presentationSizeScale
                                    else 1f))
                        )
                        resources.resizing = false
                        resources.resizeStart = null
                        movingNow.value(false)
                    }
                }

                if (resources.resizing) {
                    val factor =
                        resources.resizeFactor *
                            resources.presentationScale *
                            (if (nativeSphere == null) resources.presentationSizeScale else 1f)
                    if (
                        submittedScale.x == submittedScale.y && submittedScale.y == submittedScale.z
                    )
                        entity.setScale(submittedScale.x * factor)
                    else entity.setScale(submittedScale * factor)
                    continue
                }
                val poseChanged =
                    (0..2).any {
                        kotlin.math.abs(next.pose.position[it] - prior.pose.position[it]) > .0005f
                    } ||
                        (0..3).any {
                            kotlin.math.abs(next.pose.rotation[it] - prior.pose.rotation[it]) >
                                .0005f
                        }
                val sizeChanged =
                    kotlin.math.abs(next.width - prior.width) > .0005f ||
                        kotlin.math.abs(next.height - prior.height) > .0005f
                if (
                    resources.free.engaged &&
                        tracking.nowMs - resources.freeTracePresentationAt >= 250L
                ) {
                    resources.freeTracePresentationAt = tracking.nowMs
                    android.util.Log.i(
                        "FloatdeskGrab",
                        "pair render key=${topologyNow.value ?: "window:${next.id}"} " +
                            "sampleAt=${tracking.nowMs} inputPose=${current.pose.position.contentToString()} " +
                            "finalPose=${next.pose.position.contentToString()} priorPose=${prior.pose.position.contentToString()} " +
                            "inputSize=${current.width}x${current.height} finalSize=${next.width}x${next.height} " +
                            "targetSize=${target.width}x${target.height} previousScale=$previousPresentationScale " +
                            "depthScale=$layerScale entityScale=$desiredEntityScale contentScale=$sizeScale " +
                            "aperture=${baseCanvas?.let{"${localPresented.width/it.width},${localPresented.height/it.height}"} ?: "none"} " +
                            "poseChanged=$poseChanged scaleChanged=$scaleChanged sizeChanged=$sizeChanged apply=${poseChanged || scaleChanged || sizeChanged}",
                    )
                }
                updateStreamFrame(localPresented)
                if (sphericalFit && (sizeChanged || scaleChanged || sizeScaleChanged)) {
                    val inputMesh =
                        retainedFrame?.canvasAperture?.mesh ?: localPresented.mesh ?: target.mesh
                    if (inputMesh != null)
                        resources.updateRetainedCollider(
                            true,
                            inputMesh,
                            localPresented.width,
                            localPresented.height,
                        )
                }
                resources.retainedFrame = retainedFrame
                if (!poseChanged && !scaleChanged && !sizeChanged) {
                    if (freeJustReleased) {
                        resources.rendered = next
                        prior = next
                        publishForeground()
                        placementNow.value(next, resources.dragged)
                        resources.dragged = false
                        movingNow.value(false)
                    }
                    publishForeground()
                    continue
                }
                if (poseChanged) {
                    val pose = next.pose
                    val q = pose.rotation
                    entity.setPose(
                        Pose(
                            Vector3(pose.position[0], pose.position[1], pose.position[2]),
                            Quaternion(q[0], q[1], q[2], q[3]),
                        )
                    )
                }
                resources.rendered = next
                prior = next
                publishForeground()
                placementNow.value(next, freeJustReleased && resources.dragged)
                if (freeJustReleased) {
                    resources.dragged = false
                    movingNow.value(false)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            resources.close()
            errorNow.value(e.message ?: "Window magnifier unavailable")
            failureToken++
        } finally {
            try {
                submittedSurfaces.withdraw(resources)
                topologyKey?.let { tracking.paneGuides.remove(it) }
                resources.detachMirror()
                resources.clearInteraction()
                movingNow.value(false)
                resources.visible = false
                resources.generation++
                resources.closeStream()
                if (!retainLastFrame || !resources.hasFrame)
                    resources.entity?.let { resources.show(it, "video", false) }
                hoverNow.value("LEFT", null, null)
                hoverNow.value("RIGHT", null, null)
                clearPointerHover()
            } finally {
                settle("cancelled")
            }
        }
    }
}

/** Bounded startup/transition evidence; never log or allocate diagnostics each frame. */
private fun logMagnifierSubmission(reason: String, window: MagnifiedWindow, entity: SurfaceEntity) {
    val geometry = framedMagnifierGeometry(window)
    val bounds = FloatArray(6) { if (it < 3) Float.POSITIVE_INFINITY else Float.NEGATIVE_INFINITY }
    for (i in geometry.positions.indices) {
        val axis = i % 3
        bounds[axis] = minOf(bounds[axis], geometry.positions[i])
        bounds[axis + 3] = maxOf(bounds[axis + 3], geometry.positions[i])
    }
    android.util.Log.i(
        "Floatdesk",
        "magnifier geometry reason=$reason id=${window.id} curved=${window.spherical} fixed=${window.fixed} shape=${entity.shape.javaClass.simpleName} extent=${window.width}x${window.height} units=${window.units} scale=${entity.getScale(Space.ACTIVITY)} pose=${window.pose.position.contentToString()} eye=${window.mesh?.eye?.contentToString()} radius=${window.mesh?.radius} bounds=${bounds.contentToString()} vertices=${geometry.positions.size/3}",
    )
}
