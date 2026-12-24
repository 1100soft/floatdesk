package dev.floatdesk.client

import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.subspace.SpatialExternalSurface
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.StereoMode
import androidx.xr.compose.subspace.draw.scale
import androidx.xr.compose.subspace.layout.InteractionPolicy
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.offset as offset3d
import androidx.xr.compose.subspace.layout.pointerHoverIcon
import androidx.xr.compose.subspace.layout.requiredHeight
import androidx.xr.compose.subspace.layout.requiredWidth
import androidx.xr.compose.subspace.layout.rotate
import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.PixelDensity
import androidx.xr.scenecore.SpatialPointerIcon
import androidx.xr.scenecore.scene
import dev.floatdesk.client.net.CursorView
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.MonitorHello
import dev.floatdesk.client.workspace.MonitorPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore
import dev.floatdesk.client.workspace.hasUsableGeometry
import dev.floatdesk.client.workspace.monitorPlaced
import dev.floatdesk.client.workspace.reconcileMonitors
import dev.floatdesk.client.workspace.withViewingDistances
import dev.floatdesk.client.workspace.workspaceSeat
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun DeskContent(
    connection: DeskConnection,
    onDeskRoot: (androidx.xr.scenecore.Entity) -> Unit,
    viewer: AtomicReference<Pose?>,
    sceneActive: Boolean,
    viewerAngles: AtomicReference<FloatArray>,
    workspace: WorkspaceFile,
    onWorkspace: (WorkspaceFile) -> Unit,
    monitors: List<MonitorHello>,
    store: WorkspaceStore,
    density: Density,
    pixelDensity: PixelDensity,
    palmPanel: PalmPanelState?,
    latchedFollow: Boolean,
    onPalmAction: (PalmAction) -> Unit,
    handInputAllowed: Boolean,
    displayControlsOpen: Boolean,
    displayControlsPose: Pose,
    onCloseDisplays: () -> Unit,
    onAddFixed: () -> Unit,
    grabs: MutableMap<Int, TwoHandManipulation>,
    handTracking: GrabTracking,
    submittedSurfaces: SubmittedSurfaces,
    pointerControl: PointerControl,
    dimPointer: Boolean,
    panelFocused: PalmAction?,
    panelPressed: PalmAction?,
    onManipulate: (Boolean) -> Unit,
    savedLayoutPreviews: List<FloatArray?>,
    palmEditing: Boolean,
    onPalmDraft: (PalmCustomLayout) -> Unit,
    onPalmEdited: (PalmPage, PalmCustomLayout?) -> Unit,
) {
    val session = LocalSession.current
    val latest = rememberUpdatedState(workspace)
    val handInputNow = rememberUpdatedState(handInputAllowed)
    val layout =
        workspace
            .reconcileMonitors(monitors.map { Triple(it.name, it.width, it.height) })
            .layouts[workspace.activeLayout]
            .orEmpty()
    DiagnosticsPanel(
        connection,
        viewer,
        { handTracking.unitsPerMeter },
        { viewerAngles.get() },
        workspace.showResources,
        workspace.viewDetailDebug,
        workspace.sphericalWarp,
        workspace.layoutModeActive,
    )
    var managerPage by remember { mutableStateOf("Settings") }
    val managerHeight =
        when (managerPage) {
            "Settings" -> .40f
            "Focus & magnification" -> .40f
            "Pinches" -> .48f
            "Viewing distance" -> .42f
            "Virtual screen setup" -> .38f
            else -> .65f
        }
    val managerScale =
        remember(displayControlsPose) { settingsPanelScale(handTracking.unitsPerMeter) }
    if (displayControlsOpen)
        SpatialPanel(
            modifier =
                placedPanel(
                    displayControlsPose,
                    if (managerPage == "Workspace") .60f else .52f,
                    managerHeight,
                    density,
                    pixelDensity,
                    scale = managerScale,
                )
        ) {
            MonitorManagerPanel(
                connection,
                workspace.screenSpacing,
                { onWorkspace(workspace.copy(screenSpacing = it)) },
                { store.save(latest.value) },
                onCloseDisplays,
                workspace.pinchThresholds,
                { profile ->
                    val next = latest.value.copy(pinchThresholds = profile)
                    onWorkspace(next)
                    store.save(next)
                },
                workspace.viewDetailDebug,
                { enabled ->
                    val next = latest.value.copy(viewDetailDebug = enabled)
                    onWorkspace(next)
                    store.save(next)
                },
                workspace,
                { next ->
                    store.save(next)
                    onWorkspace(next)
                },
                onPage = { managerPage = it },
                onAddFixed = onAddFixed,
                onViewingDistances = { nearest, farthest, persist ->
                    val next = latest.value.withViewingDistances(nearest, farthest)
                    ViewLayers.configure(next.nearestDistanceM, next.farthestDistanceM)
                    onWorkspace(next)
                    if (persist) store.save(next)
                },
            )
        }
    if (sceneActive) {
        val thermalPaused by connection.thermalPaused
        val reloading by connection.reloading
        val connectionProblem by connection.problem
        val message =
            when {
                thermalPaused -> "Video paused while headset cools"
                connectionProblem != null -> connectionProblem
                reloading -> "Updating screens…"
                else -> null
            }
        if (message != null)
            ViewStatusPanel(
                message,
                !thermalPaused,
                viewer,
                { handTracking.unitsPerMeter },
                density,
                pixelDensity,
            )
    }
    palmPanel
        ?.takeIf { handInputAllowed || palmEditing }
        ?.let { panel ->
            val unit = panel.unitsPerMeter
            var hovered by remember(panel.page) { mutableStateOf<PalmAction?>(null) }
            val circle = panel.page.isLayout
            val circlePose =
                if (circle) panel.pose
                else
                    panel.pose.copy(
                        position =
                            transformPoint(
                                panel.pose,
                                floatArrayOf(0f, PalmMenuLayout.modesHeight * unit / 2, 0f),
                            )
                    )
            val palmShape =
                androidx.xr.compose.subspace.layout.SpatialRoundedCornerShape(
                    androidx.compose.foundation.shape.CornerSize(0.dp)
                )
            if (palmEditing || panel.customLayout != null) {
                val editHeight = if (palmEditing) PalmEditorControlsHeightM else 0f
                val pose =
                    panel.pose.copy(
                        position =
                            transformPoint(panel.pose, floatArrayOf(0f, -editHeight * unit / 2, 0f))
                    )
                SpatialPanel(
                    modifier =
                        placedPanel(
                            pose,
                            panel.widthM * unit,
                            (panel.heightM + editHeight) * unit,
                            density,
                            pixelDensity,
                        ),
                    shape = palmShape,
                ) {
                    EditablePalmControls(
                        panel.page,
                        panel.customLayout,
                        workspace,
                        connection.workspaceInfo.value,
                        latchedFollow,
                        palmEditing,
                        panelFocused,
                        panelPressed,
                        savedLayoutPreviews,
                        panel.heightM / (panel.heightM + editHeight),
                        { hovered = it },
                        onPalmAction,
                        onPalmDraft,
                    ) { layout ->
                        onPalmEdited(panel.page, layout)
                    }
                }
            } else {
                SpatialPanel(
                    modifier =
                        placedPanel(
                            circlePose,
                            panel.widthM * unit,
                            PalmMenuLayout.circleM * unit,
                            density,
                            pixelDensity,
                        ),
                    shape = palmShape,
                ) {
                    PalmControls(
                        panel.page,
                        workspace,
                        connection.workspaceInfo.value,
                        latchedFollow,
                        panelFocused,
                        panelPressed,
                        { hovered = it },
                        onPalmAction,
                        savedLayoutPreviews,
                    )
                }
                if (!circle) {
                    val modePose =
                        panel.pose.copy(
                            position =
                                transformPoint(
                                    panel.pose,
                                    floatArrayOf(0f, -PalmMenuLayout.circleM * unit / 2, 0f),
                                )
                        )
                    SpatialPanel(
                        modifier =
                            placedPanel(
                                modePose,
                                panel.widthM * unit,
                                PalmMenuLayout.modesHeight * unit,
                                density,
                                pixelDensity,
                            ),
                        shape = palmShape,
                    ) {
                        PalmControls(
                            panel.page,
                            workspace,
                            connection.workspaceInfo.value,
                            latchedFollow,
                            panelFocused,
                            panelPressed,
                            { hovered = it },
                            onPalmAction,
                            modePanel = true,
                        )
                    }
                }
            }
            if (!palmEditing)
                panel.buttons
                    .firstOrNull { it.action == (hovered ?: panelFocused) }
                    ?.let { button ->
                        val label = palmTooltip(button.action, workspace, latchedFollow)
                        val tip = palmTooltipPlacement(panel, button, label)
                        SpatialPanel(
                            modifier =
                                placedPanel(tip.pose, tip.width, tip.height, density, pixelDensity)
                        ) {
                            androidx.compose.foundation.layout.Box(
                                Modifier.fillMaxSize().background(Color(0xFF18232E)),
                                contentAlignment = Alignment.Center,
                            ) {
                                androidx.compose.foundation.text.BasicText(
                                    label,
                                    Modifier.padding(horizontal = 6.dp),
                                    style = androidx.compose.ui.text.TextStyle(color = Color.White),
                                    maxLines = 1,
                                    softWrap = false,
                                    autoSize =
                                        androidx.compose.foundation.text.TextAutoSize.StepBased(
                                            minFontSize =
                                                androidx.compose.ui.unit.TextUnit(
                                                    6f,
                                                    androidx.compose.ui.unit.TextUnitType.Sp,
                                                ),
                                            maxFontSize =
                                                androidx.compose.ui.unit.TextUnit(
                                                    14f,
                                                    androidx.compose.ui.unit.TextUnitType.Sp,
                                                ),
                                            stepSize =
                                                androidx.compose.ui.unit.TextUnit(
                                                    .5f,
                                                    androidx.compose.ui.unit.TextUnitType.Sp,
                                                ),
                                        ),
                                )
                            }
                        }
                    }
        }
    // Retain native assets across Workspace visits; hide them instead of destroying/re-instancing
    // glTF.
    // Keep palm and tracking coordinates independent of host video acquisition.
    if (session != null) {
        var probe by remember(session) { mutableStateOf<Surface?>(null) }
        val rootCallback = rememberUpdatedState(onDeskRoot)
        LaunchedEffect(session, probe, sceneActive) {
            val surface = probe ?: return@LaunchedEffect
            if (!sceneActive) return@LaunchedEffect
            // On a remount the surface callback can precede SceneCore parenting.
            // Re-resolve the actual parent after wake even if the probe Surface was retained.
            while (surface.isValid) {
                val parent = runCatching {
                    session.scene
                        .getEntitiesOfType(androidx.xr.scenecore.SurfaceEntity::class.java)
                        .firstOrNull { it.getSurface() === surface }
                        ?.parent
                        .liveOrNull()
                }
                    .getOrNull()
                if (
                    parent != null &&
                        runCatching { parent.getScale(androidx.xr.scenecore.Space.ACTIVITY) }
                            .isSuccess
                ) {
                    rootCallback.value(parent)
                    WakeTrace.record("workspace probe parent=${System.identityHashCode(parent)}")
                    break
                }
                delay(50)
            }
        }
        SpatialExternalSurface(
            stereoMode = StereoMode.Mono,
            modifier =
                placedPanel(Pose(floatArrayOf(0f, 0f, 1f)), .002f, .002f, density, pixelDensity),
        ) {
            onSurfaceCreated { probe = it }
            onSurfaceDestroyed { probe = null }
        }
    }
    val controlsOpenNow = rememberUpdatedState(displayControlsOpen)
    layout.forEachIndexed { index, placement ->
        if (
            !placement.hasUsableGeometry(
                workspace.workspaceSeat(
                    workspace.referenceUnitsPerMeter ?: handTracking.unitsPerMeter
                ) ?: Pose(),
                workspace.referenceUnitsPerMeter ?: handTracking.unitsPerMeter,
            )
        )
            return@forEachIndexed
        androidx.compose.runtime.key(
            placement.hostSourceId,
            placement.pixelWidth,
            placement.pixelHeight,
        ) {
            val hands = remember(index) { grabs.getOrPut(index) { TwoHandManipulation() } }
            var nativeResize by remember(index) { mutableStateOf(false) }
            var nativeMove by remember(index) { mutableStateOf(false) }
            var nativeGestureAt by remember(index) { mutableStateOf(0L) }
            val angularDrag = remember(index) { MagnifierRayDrag() }
            var angularHand by remember(index) { mutableStateOf<String?>(null) }
            var angularPending by remember(index) { mutableStateOf<FloatArray?>(null) }
            var nativeGeometryPending by remember(index) { mutableStateOf(false) }
            var nativeResizeStartWidth by remember(index) { mutableStateOf(1f) }
            var nativeResizeStartHeight by remember(index) { mutableStateOf(1f) }
            val videoSurface = remember(index) { AtomicReference<Surface?>(null) }
            val warp =
                remember(index, session) {
                    MonitorWarp(
                        "desktop:$index",
                        detachOutput = { output -> connection.detachSurface(index, output) },
                        retireSurface = connection::queueVideoRetirement,
                    )
                }
            val cornerHandles = remember(index, session) { PaneCornerResize() }
            DisposableEffect(cornerHandles) {
                onDispose {
                    cornerHandles.close()
                    pointerControl.nativeManipulation(index, false)
                }
            }
            var frozenMonitor by remember(index) { mutableStateOf<FrozenMonitor?>(null) }
            LaunchedEffect(index, session) {
                val current = session ?: return@LaunchedEffect
                var grabProjectionAt = 0L
                var outputResizePending = false
                var cutoutsAt = Long.MIN_VALUE
                var maskPose: Pose? = null
                var maskPanes = emptyList<MagnifiedWindow>()
                var masks = emptyList<VideoCutout>()
                var surfaceTicket: Long? = null
                var surfaceDeadline = Long.MAX_VALUE
                var surfaceOutput: Surface? = null
                var journaledOutput: Surface? = null
                var surfaceQueued = false
                val surfaceTag = NativeTag("desktop:$index", curved = true)
                fun settleSurface(reason: String) {
                    val ticket = surfaceTicket ?: return
                    surfaceTicket = null
                    surfaceOutput = null
                    NativeJournal.record(
                        surfaceTag,
                        "settled",
                        "ticket=$ticket reason=$reason settle_ms=${VideoSurfaceTransactions.SettleMs}",
                    )
                    connection.videoSurfaceTransactions.release(ticket, SystemClock.uptimeMillis())
                }
                try {
                    while (isActive) {
                        delay(if (connection.thermalPaused.value) 100 else 20)
                        val output = surfaceOutput
                        if (output != null && connection.desktopPresented(index, output))
                            settleSurface("presented")
                        else if (SystemClock.uptimeMillis() >= surfaceDeadline)
                            settleSurface("timeout")
                        if (controlsOpenNow.value) {
                            journaledOutput = null
                            submittedSurfaces.withdrawDesktop(index, warp)
                            warp.setVisible(false)
                            cornerHandles.cancel()
                            hands.cancel()
                            pointerControl.clearMonitor(index)
                            if (nativeMove || nativeResize) onManipulate(false)
                            nativeMove = false
                            nativeResize = false
                            angularHand = null
                            angularPending = null
                            angularDrag.clear()
                            frozenMonitor?.suspendVisibility()
                            delay(100)
                            continue
                        }
                        if (
                            !connection.isRenderingActive() ||
                                connection.thermalPaused.value ||
                                !current.lifecycleOwner.lifecycle.currentState.isAtLeast(
                                    Lifecycle.State.RESUMED
                                )
                        ) {
                            delay(100)
                            continue
                        }
                        warp.setVisible(true)
                        if (videoSurface.get() == null) continue
                        val root = warp.coordinateParent.liveOrNull() ?: continue
                        val file = latest.value
                        val screen = file.monitorAt(index) ?: continue
                        try {
                            if (
                                (!handInputNow.value ||
                                    handTracking.pinched.isEmpty() &&
                                        SystemClock.uptimeMillis() - nativeGestureAt >= 120) &&
                                    nativeResize
                            ) {
                                cornerHandles.cancel()
                                nativeResize = false
                                nativeGeometryPending = true
                                onManipulate(false)
                            }
                            // Freeze before the platform DOWN arrives: replacing a native canvas
                            // while
                            // the user starts pinching can cancel its input acquisition.
                            connection.presentation().let {
                                warp.presentation(it.rects, it.spacing)
                            }
                            val projectionNow = SystemClock.uptimeMillis()
                            if (connection.videoSurfaceTransactions.isIdle(projectionNow)) {
                                val sourceSize = connection.workspaceInfo.value?.bounds()
                                val wantsQuality = connection.hasWindowDetail()
                                val quality =
                                    if (wantsQuality && sourceSize != null)
                                        qualityOutputSize(
                                            sourceSize[2],
                                            sourceSize[3],
                                            connection.qualityOutputLimit(),
                                        )
                                    else null
                                if (warp.qualityResolution(quality)) outputResizePending = true
                            }
                            val eye = handTracking.points["VIEWER"] ?: handTracking.points["HEAD"]
                            val panes = submittedSurfaces.cutoutGeometry()
                            val renderedDesktop = submittedSurfaces.desktop(index)
                            val renderedMesh = renderedDesktop?.mesh
                            if (
                                index != 0 ||
                                    !file.sphericalWarp ||
                                    eye == null ||
                                    panes.isEmpty() ||
                                    renderedMesh == null
                            ) {
                                masks = emptyList()
                                maskPose = null
                                maskPanes = emptyList()
                            } else {
                                val pose = renderedDesktop.pose
                                val samePose =
                                    maskPose?.let {
                                        it.position.contentEquals(pose.position) &&
                                            it.rotation.contentEquals(pose.rotation)
                                    } == true
                                if (
                                    !samePose ||
                                        maskPanes != panes ||
                                        cutoutsAt == Long.MIN_VALUE ||
                                        projectionNow - cutoutsAt >= 120
                                ) {
                                    masks = desktopForegroundCutouts(pose, eye, panes, renderedMesh)
                                    maskPose = pose
                                    maskPanes = panes
                                    cutoutsAt = projectionNow
                                }
                            }
                            if (
                                outputResizePending ||
                                    !hands.engaged ||
                                    projectionNow - grabProjectionAt >= 100
                            ) {
                                warp.update(
                                    current,
                                    root,
                                    handTracking.points["VIEWER"] ?: handTracking.points["HEAD"],
                                    screen,
                                    file.sphericalWarp,
                                    (hands.busy && !hands.engaged) ||
                                        nativeMove ||
                                        nativeResize ||
                                        handTracking.pointerHeld,
                                    forceUpdate =
                                        (hands.engaged || !hands.busy) &&
                                            (nativeGeometryPending || !warp.matchesSize(screen)),
                                    viewDirection = handTracking.points["VIEW_DIRECTION"],
                                    freezeProjection =
                                        (hands.busy && !hands.engaged) ||
                                            nativeMove ||
                                            nativeResize ||
                                            handTracking.pointerHeld,
                                    submitShape = { bytes, update ->
                                        if (surfaceTicket != null) false
                                        else if (!file.sphericalWarp || !warp.needsCurvedSurface) {
                                            connection.videoSurfaceTransactions.isIdle(
                                                SystemClock.uptimeMillis()
                                            ) &&
                                                connection.tryDesktopShapeUpdate(
                                                    index,
                                                    bytes,
                                                    update,
                                                )
                                        } else {
                                            if (!surfaceQueued) {
                                                NativeJournal.record(
                                                    surfaceTag,
                                                    "queued",
                                                    "timeout_ms=${VideoSurfaceTransactions.PresentationTimeoutMs}",
                                                )
                                                surfaceQueued = true
                                            }
                                            val ticket =
                                                connection.videoSurfaceTransactions.acquire(
                                                    SystemClock.uptimeMillis()
                                                )
                                            if (ticket == null) false
                                            else {
                                                var started = false
                                                try {
                                                    connection.tryDesktopShapeUpdate(index, bytes) {
                                                        started = true
                                                        surfaceTicket = ticket
                                                        surfaceDeadline =
                                                            SystemClock.uptimeMillis() +
                                                                VideoSurfaceTransactions
                                                                    .PresentationTimeoutMs
                                                        surfaceQueued = false
                                                        NativeJournal.record(
                                                            surfaceTag,
                                                            "started",
                                                            "ticket=$ticket",
                                                        )
                                                        update()
                                                    }
                                                } finally {
                                                    if (!started)
                                                        connection.videoSurfaceTransactions
                                                            .cancelBeforeSubmission(ticket)
                                                }
                                            }
                                        }
                                    },
                                    minGeometryIntervalMs =
                                        if (connection.limitOptionalRendering) 180 else 80,
                                    minimumGeometryRadius =
                                        dev.floatdesk.client.workspace.ViewLayers.DesktopDistanceM *
                                            handTracking.unitsPerMeter,
                                    cutouts = masks,
                                )
                                grabProjectionAt = projectionNow
                            }
                            frozenMonitor?.update(screen, warp.mesh)
                            // Collider creation suspends: a newer resize event may arrive while
                            // awaiting it.
                            // Clear the pending update only after matching the latest canonical
                            // size.
                            latest.value.monitorAt(index)?.let {
                                if (warp.matchesSize(it)) nativeGeometryPending = false
                            }
                            val pending = angularPending
                            if (pending != null && angularHand == null) {
                                val now = SystemClock.uptimeMillis()
                                val selected = handTracking.pinched.singleOrNull()
                                val hand = selected?.let { handTracking.points[it] }
                                val head = viewer.get()
                                if (
                                    !file.layoutModeActive ||
                                        hands.engaged ||
                                        now - nativeGestureAt > 180L
                                ) {
                                    angularPending = null
                                    nativeMove = false
                                    if (!hands.busy) onManipulate(false)
                                } else if (hand != null && head != null) {
                                    val contact = transformPoint(screen.pose, pending)
                                    val pane =
                                        MagnifiedWindow(
                                            0,
                                            screen.pose,
                                            screen.physicalWidthM,
                                            screen.physicalHeightM,
                                            screen.pixelWidth,
                                            screen.pixelHeight,
                                            units = handTracking.unitsPerMeter,
                                        )
                                    angularDrag.begin(
                                        pane,
                                        head,
                                        head.position,
                                        subtract(contact, head.position),
                                        contact,
                                        hand,
                                    )
                                    angularHand = selected
                                    angularPending = null
                                }
                            }
                            val side = angularHand
                            if (side != null) {
                                val head = viewer.get()
                                val hand = handTracking.points[side]
                                if (hands.engaged) {
                                    angularHand = null
                                    angularPending = null
                                    angularDrag.clear()
                                    nativeMove = false
                                } else if (
                                    !file.layoutModeActive ||
                                        !handInputNow.value ||
                                        (side !in handTracking.pinched &&
                                            SystemClock.uptimeMillis() - nativeGestureAt >= 120L) ||
                                        hand == null
                                ) {
                                    angularHand = null
                                    angularPending = null
                                    angularDrag.clear()
                                    nativeMove = false
                                    store.save(latest.value)
                                    onManipulate(false)
                                } else if (head != null) {
                                    angularDrag.moveHand(head, hand)?.let { position ->
                                        val existing = latest.value.monitorAt(index) ?: return@let
                                        val origin =
                                            file.workspaceSeat(handTracking.unitsPerMeter) ?: head
                                        val depth =
                                            distance(existing.pose.position, origin.position) /
                                                handTracking.unitsPerMeter.coerceAtLeast(.0001f)
                                        val atLayer =
                                            oneHandLayerPosition(
                                                position,
                                                origin,
                                                depth,
                                                handTracking.unitsPerMeter,
                                            )
                                        val next =
                                            existing.copy(
                                                pose =
                                                    Pose(
                                                        atLayer,
                                                        facingMagnifierRotation(
                                                            atLayer,
                                                            origin,
                                                            file.layoutOrigin?.rotation
                                                                ?: origin.rotation,
                                                        ),
                                                    ),
                                                viewCenterU = .5f,
                                                viewCenterV = .5f,
                                            )
                                        onWorkspace(
                                            latest.value.monitorPlaced(index, next, store, false)
                                        )
                                    }
                                }
                            }
                            val handleEntity = warp.displayEntity
                            if (
                                handleEntity != null &&
                                    file.layoutModeActive &&
                                    !hands.engaged &&
                                    handInputNow.value
                            ) {
                                cornerHandles.update(
                                    current,
                                    handleEntity,
                                    screen.physicalWidthM,
                                    screen.physicalHeightM,
                                    handTracking.unitsPerMeter,
                                    ViewLayers.DesktopDistanceM,
                                    handTracking,
                                    pointerControl.aimedAt(index),
                                    warp.mesh,
                                    connection::tryCornerMeshUpdate,
                                    connection::tryAuxiliarySurfaceUpdate,
                                    independentParent = true,
                                ) { active, factor ->
                                    if (!handInputNow.value || hands.engaged) {
                                        nativeResize = false
                                        return@update
                                    }
                                    val existing = latest.value.monitorAt(index) ?: return@update
                                    if (active && !nativeResize) {
                                        if (hands.busy) hands.cancel()
                                        nativeResizeStartWidth = existing.physicalWidthM
                                        nativeResizeStartHeight = existing.physicalHeightM
                                        nativeGestureAt = SystemClock.uptimeMillis()
                                        nativeResize = true
                                        onManipulate(true)
                                    }
                                    if (!nativeResize) return@update
                                    nativeGeometryPending = true
                                    val size =
                                        resizeDimensions(
                                            nativeResizeStartWidth,
                                            nativeResizeStartHeight,
                                            factor,
                                        )
                                    if (!active) {
                                        nativeResize = false
                                        onManipulate(false)
                                    }
                                    if (size != null || !active) {
                                        val next =
                                            size?.let {
                                                existing.copy(
                                                    physicalWidthM = it.first,
                                                    physicalHeightM = it.second,
                                                )
                                            } ?: existing
                                        onWorkspace(
                                            latest.value.monitorPlaced(index, next, store, !active)
                                        )
                                    }
                                }
                            } else {
                                cornerHandles.cancel()
                                if (nativeResize) {
                                    nativeResize = false
                                    onManipulate(false)
                                }
                            }
                            pointerControl.nativeManipulation(index, nativeMove || nativeResize)
                            pointerControl.meshes[index] = warp.mesh
                            pointerControl.qualityReferences[index] = warp.gazeReference
                            connection.projection(index, null)
                            warp.outputSurface?.let { display ->
                                if (videoSurface.get() !== display) {
                                    warp.coordinateParent?.let(onDeskRoot)
                                    videoSurface.set(display)
                                    if (surfaceTicket != null) surfaceOutput = display
                                    connection.attachSurface(index, display)
                                    warp.noteOutputBound(display)
                                }
                            }
                            val outputForPublication = videoSurface.get()
                            val mapping = outputForPublication?.let {
                                connection.desktopPresentation(index, it)
                            }
                            if (
                                mapping != null &&
                                    outputForPublication != null &&
                                    journaledOutput !== outputForPublication
                            ) {
                                warp.notePresented(outputForPublication)
                                journaledOutput = outputForPublication
                            }
                            val submitted = mapping?.let {
                                warp.submittedGeometry()?.copy(sourceMapping = it)
                            }
                            if (submitted == null) submittedSurfaces.withdrawDesktop(index, warp)
                            else submittedSurfaces.publishDesktop(index, warp, submitted)
                            if (outputResizePending) {
                                connection.refreshOutput(index)
                                outputResizePending = false
                            }
                            warp.syncCurvedInput(current)
                        } catch (failure: kotlinx.coroutines.CancellationException) {
                            throw failure
                        } catch (failure: Exception) {
                            settleSurface("failed")
                            Log.e("Floatdesk", "Could not update spherical monitor", failure)
                            nativeMove = false
                            nativeResize = false
                            pointerControl.nativeManipulation(index, false)
                            onManipulate(false)
                            delay(1000)
                        }
                    }
                } finally {
                    submittedSurfaces.withdrawDesktop(index, warp)
                    settleSurface("cancelled")
                }
            }
            LaunchedEffect(hands.engaged, session) {
                val current = session ?: return@LaunchedEffect
                if (!hands.engaged) return@LaunchedEffect
                val surface = videoSurface.get() ?: return@LaunchedEffect
                var frozen: FrozenMonitor? = null
                try {
                    if (!RenderPolicy.CustomMeshes) return@LaunchedEffect
                    frozen =
                        FrozenMonitor.create(
                            current,
                            surface,
                            placement.pixelWidth,
                            placement.pixelHeight,
                            hands.frozenMesh,
                            dynamic = latest.value.sphericalWarp,
                        )
                    val latestPlacement = latest.value.monitorAt(index) ?: return@LaunchedEffect
                    frozen.update(latestPlacement, warp.mesh)
                    frozenMonitor = frozen
                    Log.i("Floatdesk", "frozen native monitor active index=$index")
                    awaitCancellation()
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    Log.e("Floatdesk", "Could not freeze monitor for manipulation", failure)
                } finally {
                    frozenMonitor = null
                    frozen?.close()
                }
            }
            if (!displayControlsOpen)
                frozenMonitor?.let { frozen -> SideEffect { frozen.update(placement, warp.mesh) } }

            val inputPolicy =
                remember(index) {
                    object : InteractionPolicy {
                        override val isEnabled: Boolean = true

                        override fun onInputEvent(event: SpatialInputEvent) {
                            if (
                                !handInputNow.value ||
                                    connection.thermalPaused.value ||
                                    nativeResize
                            )
                                return // The explicit handle owns this sequence.
                            if (
                                event.action == InputEvent.Action.CANCEL &&
                                    frozenMonitor != null &&
                                    hands.engaged
                            )
                                return
                            val file = latest.value
                            val existing = file.monitorAt(index) ?: return
                            if (!file.layoutModeActive) return
                            val wasActive = hands.busy || nativeMove
                            if (
                                event.action == InputEvent.Action.DOWN ||
                                    event.action == InputEvent.Action.UP ||
                                    event.action == InputEvent.Action.CANCEL
                            ) {
                                Log.i(
                                    "Floatdesk",
                                    "monitor input index=$index side=${event.pointerType} action=${event.action} hit=${event.hitPosition} busy=${hands.busy} oneHand=$nativeMove",
                                )
                            }
                            // Every event reaches the two-hand state so a second hand can take over
                            // a one-hand drag.
                            // The native listener supplies a surface-validated local contact from
                            // the
                            // raw perception-space hit; do not localize it again through
                            // ActivitySpace.
                            val next =
                                hands
                                    .onEvent(
                                        TwoHandTargetFrame(
                                            "desktop:$index",
                                            existing,
                                            warp.mesh,
                                            file.workspaceSeat(handTracking.unitsPerMeter),
                                        ),
                                        event,
                                        pixelDensity,
                                        handTracking,
                                    )
                                    .placement
                            if (hands.blocksNative) nativeResize = false
                            if (hands.engaged) {
                                angularHand = null
                                angularPending = null
                                angularDrag.clear()
                                nativeMove = false
                                if (next != null)
                                    onWorkspace(
                                        file.monitorPlaced(
                                            index,
                                            next,
                                            store,
                                            event.action == InputEvent.Action.UP ||
                                                event.action == InputEvent.Action.CANCEL,
                                        )
                                    )
                            } else if (event.action == InputEvent.Action.DOWN && !nativeMove) {
                                val local = event.hitPosition?.let { eventMeters(it, pixelDensity) }
                                val side =
                                    event.pointerType.toString().takeIf {
                                        it == "LEFT" || it == "RIGHT"
                                    } ?: handTracking.pinched.singleOrNull()
                                val hand = side?.let { handTracking.points[it] }
                                val head = viewer.get()
                                if (local != null && hand == null) {
                                    angularPending = local
                                    nativeMove = true
                                    nativeGestureAt = SystemClock.uptimeMillis()
                                } else if (local != null && head != null) {
                                    val contact = transformPoint(existing.pose, local)
                                    val pane =
                                        MagnifiedWindow(
                                            0,
                                            existing.pose,
                                            existing.physicalWidthM,
                                            existing.physicalHeightM,
                                            existing.pixelWidth,
                                            existing.pixelHeight,
                                            units = handTracking.unitsPerMeter,
                                        )
                                    angularDrag.begin(
                                        pane,
                                        head,
                                        head.position,
                                        subtract(contact, head.position),
                                        contact,
                                        hand,
                                    )
                                    angularHand = side
                                    nativeMove = true
                                    nativeGestureAt = SystemClock.uptimeMillis()
                                }
                            } else if (next != null && !nativeMove)
                                onWorkspace(
                                    file.monitorPlaced(
                                        index,
                                        next,
                                        store,
                                        event.action == InputEvent.Action.UP ||
                                            event.action == InputEvent.Action.CANCEL,
                                    )
                                )
                            val active = hands.busy || nativeMove
                            if (wasActive != active) onManipulate(active)
                        }
                    }
                }
            SpatialExternalSurface(
                stereoMode = StereoMode.Mono,
                superSamplingPattern = androidx.xr.compose.subspace.SuperSamplingPattern.None,
                modifier =
                    placedPanel(
                            pose = placement.pose,
                            widthM = placement.physicalWidthM,
                            heightM = placement.physicalHeightM,
                            density = density,
                            pixelDensity = pixelDensity,
                        )
                        .pointerHoverIcon(SpatialPointerIcon.NONE),
            ) {
                onSurfaceCreated { surface ->
                    val current = session ?: return@onSurfaceCreated
                    submittedSurfaces.withdrawDesktop(index, warp)
                    videoSurface.getAndSet(null)?.let {
                        connection.detachSurface(index, it)
                        warp.noteOutputDetached(it)
                    }
                    val display =
                        warp.attach(
                            current,
                            surface,
                            latest.value.monitorAt(index) ?: placement,
                            pixelDensity,
                            inputPolicy::onInputEvent,
                            onHover = { side, point, flat, width, height ->
                                pointerControl.hover(
                                    index,
                                    side,
                                    point,
                                    flat,
                                    width,
                                    height,
                                    SystemClock.uptimeMillis(),
                                )
                            },
                            forwardGaze = { latest.value.layoutModeActive },
                            hideHandMarker = { connection.cursorLocation?.key == "desktop" },
                        )
                    warp.coordinateParent?.let(onDeskRoot)
                    videoSurface.set(display)
                    warp.setVisible(!controlsOpenNow.value)
                    connection.attachSurface(index, display)
                }
                onSurfaceDestroyed {
                    submittedSurfaces.withdrawDesktop(index, warp)
                    cornerHandles.cancel()
                    nativeMove = false
                    nativeResize = false
                    angularHand = null
                    angularPending = null
                    angularDrag.clear()
                    nativeGeometryPending = false
                    onManipulate(false)
                    val previousSurface = videoSurface.getAndSet(null)
                    if (previousSurface != null) {
                        connection.detachSurface(index, previousSurface)
                        warp.noteOutputDetached(previousSurface)
                    }
                    hands.cancel()
                    warp.close()
                    pointerControl.clearMonitor(index)
                }
            }
            // Debug SpatialPanels intercept the system rays. Keep the video as the only hit target.
        }
    }
}

@Composable
internal fun placedPanel(
    pose: Pose,
    widthM: Float,
    heightM: Float,
    density: Density,
    pixelDensity: PixelDensity,
    dx: Float = 0f,
    dy: Float = 0f,
    dz: Float = 0f,
    scale: Float = 1f,
): SubspaceModifier {
    // Translation must wrap rotation: T * R, so turning a panel cannot orbit its center.
    val placed =
        SubspaceModifier.requiredWidth(widthM.meters(density, pixelDensity))
            .requiredHeight(heightM.meters(density, pixelDensity))
            .offset3d(
                x = (pose.position[0] + dx).meters(density, pixelDensity),
                y = (pose.position[1] + dy).meters(density, pixelDensity),
                z = (pose.position[2] + dz).meters(density, pixelDensity),
            )
            .rotate(pose.toQuaternion())
    return if (scale == 1f) placed else placed.scale(scale)
}

/**
 * The Settings panel was laid out for 0.9 scene units; keep that apparent size on the controls
 * layer.
 */
internal fun settingsPanelScale(unitsPerMeter: Float) =
    ViewLayers.ControlsDistanceM * unitsPerMeter / .9f

@Composable
internal fun MonitorCursor(
    connection: DeskConnection,
    index: Int,
    monitor: MonitorPlacement,
    density: Density,
    pixelDensity: PixelDensity,
) {
    val cursors by connection.cursors
    CursorPanel(monitor, cursors[index], density, pixelDensity)
}

@Composable
internal fun CursorPanel(
    monitor: MonitorPlacement,
    cursor: CursorView?,
    density: Density,
    pixelDensity: PixelDensity,
) {
    val fragment = cursor?.fragment ?: return
    if (!fragment.visible) return
    val bitmap =
        remember(fragment.shapeId, cursor.pixels) {
            cursorBitmap(cursor)
        } ?: return
    val pixelW = max(monitor.pixelWidth, 1).toFloat()
    val pixelH = max(monitor.pixelHeight, 1).toFloat()
    var widthM = monitor.physicalWidthM * bitmap.width / pixelW
    var heightM = monitor.physicalHeightM * bitmap.height / pixelH
    val longest = max(widthM, heightM)
    if (longest < 0.028f && longest > 0f) {
        val scale = 0.028f / longest
        widthM *= scale
        heightM *= scale
    }
    val hotspotX = widthM * fragment.hotspotX / max(bitmap.width, 1)
    val hotspotY = heightM * fragment.hotspotY / max(bitmap.height, 1)
    val pointerX = (fragment.normX - 0.5f) * monitor.physicalWidthM
    val pointerY = (0.5f - fragment.normY) * monitor.physicalHeightM
    val centerX = pointerX + widthM / 2f - hotspotX
    val centerY = pointerY - heightM / 2f + hotspotY
    val rotated = rotateVector(monitor.pose.rotation, centerX, centerY, -0.02f)
    SpatialPanel(
        modifier =
            SubspaceModifier.requiredWidth(widthM.meters(density, pixelDensity))
                .requiredHeight(heightM.meters(density, pixelDensity))
                .offset3d(
                    x = (monitor.pose.position[0] + rotated[0]).meters(density, pixelDensity),
                    y = (monitor.pose.position[1] + rotated[1]).meters(density, pixelDensity),
                    z = (monitor.pose.position[2] + rotated[2]).meters(density, pixelDensity),
                )
                .rotate(monitor.pose.toQuaternion())
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.FillBounds,
        )
    }
}

@Composable
internal fun ControlPanel(
    status: String,
    spatial: Boolean,
    onDisconnect: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onReset: () -> Unit,
    headLocked: Boolean,
    latchedFollow: Boolean,
    gestureNote: String,
    onToggleHead: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF1C1C1E)).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Floatdesk", color = Color.White)
        Text(status, color = Color.White)
        Text(
            if (spatial) {
                when {
                    headLocked && latchedFollow ->
                        "Follow is latched with the button. Use Unlock follow to stop. Turn an open palm toward your face for controls."
                    headLocked ->
                        "Following your head while that fist stays closed. Open the hand to stop."
                    else ->
                        "The desk stays where you put it. Close a fist and hold it to follow your head. Use the button to latch follow. Turn an open palm toward your face for controls."
                }
            } else {
                "Opening the workspace. If this stays flat, close the app and open it once more."
            },
            color = Color.White,
        )
        if (gestureNote.isNotEmpty()) {
            Text(gestureNote, color = Color.White)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onDisconnect) { Text("Search again") }
            Button(onClick = onOpenWorkspace) { Text("Settings") }
            Button(onClick = onReset) { Text("Reset desk") }
            Button(onClick = onToggleHead) {
                Text(if (latchedFollow) "Unlock follow" else "Latch follow")
            }
        }
    }
}
