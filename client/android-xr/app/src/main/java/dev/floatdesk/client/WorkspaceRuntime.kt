package dev.floatdesk.client

import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.xr.arcore.Hand
import androidx.xr.arcore.TrackingState
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.compose.spatial.Subspace
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.scene
import dev.floatdesk.client.cursor.CursorLocation
import dev.floatdesk.client.cursor.PublishWorkspaceCursorTopology
import dev.floatdesk.client.desktop.ControlPanel
import dev.floatdesk.client.desktop.DeskContent
import dev.floatdesk.client.desktop.desktopVideoAim
import dev.floatdesk.client.desktop.focusReplyBounds
import dev.floatdesk.client.desktop.pointerWorldPoint
import dev.floatdesk.client.desktop.referenceVideoAim
import dev.floatdesk.client.desktop.settingsPanelScale
import dev.floatdesk.client.diagnostics.HudGazeRegions
import dev.floatdesk.client.geometry.add
import dev.floatdesk.client.geometry.distance
import dev.floatdesk.client.geometry.subtract
import dev.floatdesk.client.geometry.transformPoint
import dev.floatdesk.client.geometry.viewerInMonitor
import dev.floatdesk.client.input.FocusGestures
import dev.floatdesk.client.input.FocusTarget
import dev.floatdesk.client.input.GazeStabilizer
import dev.floatdesk.client.input.HandAimPose
import dev.floatdesk.client.input.HandMouseAim
import dev.floatdesk.client.input.MouseGestures
import dev.floatdesk.client.input.PinchFrameBuffer
import dev.floatdesk.client.input.PointerControl
import dev.floatdesk.client.input.PointerMode
import dev.floatdesk.client.input.PointerTarget
import dev.floatdesk.client.input.WindowDragRay
import dev.floatdesk.client.input.WindowGrabController
import dev.floatdesk.client.input.WorkspaceGestureDispatch
import dev.floatdesk.client.input.WorkspaceInputGate
import dev.floatdesk.client.input.captureWorkspacePinches
import dev.floatdesk.client.input.focusAimContacts
import dev.floatdesk.client.input.handPreviewMonitor
import dev.floatdesk.client.input.resolveWorkspaceMouseAim
import dev.floatdesk.client.input.workspaceAimRays
import dev.floatdesk.client.input.workspaceGazeFrame
import dev.floatdesk.client.layout.executeLayoutCommand
import dev.floatdesk.client.manipulation.FollowLock
import dev.floatdesk.client.manipulation.GrabGuideRenderer
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.manipulation.TwoHandManipulation
import dev.floatdesk.client.manipulation.TwoHandTargetFrame
import dev.floatdesk.client.manipulation.WorkspaceOriginInteraction
import dev.floatdesk.client.manipulation.acquireDesktopGrab
import dev.floatdesk.client.manipulation.advanceDesktopGrabs
import dev.floatdesk.client.manipulation.desktopGrabPreviews
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.sendWakeOnLan
import dev.floatdesk.client.palm.PalmAction
import dev.floatdesk.client.palm.PalmCustomLayout
import dev.floatdesk.client.palm.PalmEditSession
import dev.floatdesk.client.palm.PalmInputEpoch
import dev.floatdesk.client.palm.PalmPage
import dev.floatdesk.client.palm.WorkspacePalmInteraction
import dev.floatdesk.client.palm.encode
import dev.floatdesk.client.palm.nextMagnifier
import dev.floatdesk.client.palm.palmActionEnabled
import dev.floatdesk.client.palm.read
import dev.floatdesk.client.pane.InPlaceWindowDetail
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.pane.MagnifierContacts
import dev.floatdesk.client.pane.WindowMagnifierPanel
import dev.floatdesk.client.pane.WorkspaceCompanionPanes
import dev.floatdesk.client.pane.WorkspaceFixedMagnifiers
import dev.floatdesk.client.pane.WorkspaceReferencePane
import dev.floatdesk.client.pane.WorkspaceShellPanels
import dev.floatdesk.client.pane.WorkspaceWindowSelection
import dev.floatdesk.client.pane.magnifiedWindow
import dev.floatdesk.client.pane.magnifierHandTargets
import dev.floatdesk.client.pane.magnifierPointerTarget
import dev.floatdesk.client.pane.saveFixedMagnifier
import dev.floatdesk.client.pane.workspacePaneIncluded
import dev.floatdesk.client.surface.RenderPolicy
import dev.floatdesk.client.surface.SubmittedSurfaces
import dev.floatdesk.client.surface.deskPose
import dev.floatdesk.client.surface.distance
import dev.floatdesk.client.surface.liveOrNull
import dev.floatdesk.client.surface.toArray
import dev.floatdesk.client.surface.toWorkspacePose
import dev.floatdesk.client.toolbar.ToolbarTarget
import dev.floatdesk.client.toolbar.WorkspaceToolbarUi
import dev.floatdesk.client.toolbar.WorkspaceWindowToolbar
import dev.floatdesk.client.toolbar.gazeOver
import dev.floatdesk.client.toolbar.updateHover
import dev.floatdesk.client.toolbar.updatePresence
import dev.floatdesk.client.toolbar.workspaceToolbarStrip
import dev.floatdesk.client.tracking.WorkspaceEyeTracking
import dev.floatdesk.client.tracking.WorkspaceHandTracking
import dev.floatdesk.client.tracking.WorkspaceHeadTracking
import dev.floatdesk.client.tracking.WorkspaceTrackingPlacement
import dev.floatdesk.client.tracking.frameConversion
import dev.floatdesk.client.tracking.recoverGestureFrame
import dev.floatdesk.client.tracking.trackingResult
import dev.floatdesk.client.workspace.FixedMagnifierPlacement
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore
import dev.floatdesk.client.workspace.focusDesktopRegion
import dev.floatdesk.client.workspace.monitorAt
import dev.floatdesk.client.workspace.monitorPlaced
import dev.floatdesk.client.workspace.rebaseLayoutOrigin
import dev.floatdesk.client.workspace.rebaseSupportingPlacement
import dev.floatdesk.client.workspace.reconcileMonitors
import dev.floatdesk.client.workspace.resetDesktopForViewer
import dev.floatdesk.client.workspace.restoreDesktopFraming
import dev.floatdesk.client.workspace.withoutDesktopFocus
import dev.floatdesk.client.workspace.workspaceSeat
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun FloatdeskApp(
    store: WorkspaceStore,
    dumpFile: File?,
    activityResumed: Boolean,
    onSession: (androidx.xr.runtime.Session?) -> Unit,
) {
    val connection = remember { DeskConnection(dumpFile) }
    val deskSpace = remember { AtomicReference<Entity?>(null) }
    var deskRootVersion by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val deviceInteractive by rememberDeviceInteractive(context)
    LaunchedEffect(connection) { connection.start(context) }
    DisposableEffect(connection) { onDispose { connection.disconnect() } }
    val session = LocalSession.current
    var sceneEpoch by remember { mutableIntStateOf(0) }
    var sceneActive by remember { mutableStateOf(false) }
    var workspace by remember { mutableStateOf(store.load()) }
    val startupWakeMac = remember { workspace.wakeMac }
    LaunchedEffect(startupWakeMac) {
        if (startupWakeMac.isNotEmpty())
            kotlinx.coroutines.withContext(Dispatchers.IO) { sendWakeOnLan(startupWakeMac) }
    }
    var pendingOriginSeat by remember { mutableStateOf<String?>("launch") }
    val (xrResumed, spatialUiAvailable) =
        observeWorkspaceSession(session, activityResumed, deviceInteractive, onSession) {
            store.save(workspace)
        }
    CoordinateWorkspaceWake(
        session,
        deviceInteractive,
        activityResumed,
        xrResumed,
        spatialUiAvailable,
        connection,
        sceneActive = { sceneActive },
        onSuspended = { if (pendingOriginSeat == null) pendingOriginSeat = "wake" },
        onSceneActive = { sceneActive = it },
        generation = { sceneEpoch },
        desktopRoot = deskSpace::get,
        onDetachedRoot = {
            deskSpace.set(null)
            deskRootVersion++
            sceneEpoch++
        },
    )
    LaunchedEffect(workspace.screenSpacing) {
        connection.configurePresentation(workspace.screenSpacing)
    }
    LaunchedEffect(
        workspace.encoderQuality,
        workspace.encoderMbps,
        workspace.sharpening,
        workspace.detailTargetFps,
    ) {
        connection.configureVideo(
            workspace.encoderQuality,
            workspace.encoderMbps,
            workspace.sharpening,
            workspace.detailTargetFps,
        )
    }
    val pointerControl = remember { PointerControl() }
    val gazeStabilizer = remember { GazeStabilizer() }
    val windowSelection = remember(connection) { WorkspaceWindowSelection(connection) }
    val magnifierViewer = remember { AtomicReference<Pose?>(null) }
    var magnifierViewerReady by remember { mutableStateOf(false) }
    var magnifierMoving by remember { mutableStateOf(false) }
    var layoutPlacementRevision by remember { mutableIntStateOf(0) }
    var typingLocked by remember { mutableStateOf(false) }
    val magnifierHands = remember { MagnifierContacts() }
    val systemRuntime = remember {
        androidx.compose.runtime.mutableStateMapOf<Long, MagnifiedWindow>()
    }
    val systemPlacements = remember {
        mutableMapOf<String, FixedMagnifierPlacement>()
    }
    val appliedDistances = remember { floatArrayOf(Float.NaN, Float.NaN) }
    if (
        appliedDistances[0] != workspace.nearestDistanceM ||
            appliedDistances[1] != workspace.farthestDistanceM
    ) {
        val first = appliedDistances[0].isNaN()
        ViewLayers.configure(workspace.nearestDistanceM, workspace.farthestDistanceM)
        appliedDistances[0] = workspace.nearestDistanceM
        appliedDistances[1] = workspace.farthestDistanceM
        if (!first) {
            // Saved records were rescaled with the workspace; re-read them and move live panes.
            systemPlacements.clear()
        }
    }
    val fixedRuntime = remember {
        androidx.compose.runtime.mutableStateMapOf<String, MagnifiedWindow>()
    }
    val referenceInk = remember { AtomicReference(VideoAim()) }
    var referencePane by remember { mutableStateOf<MagnifiedWindow?>(null) }
    val fixedPins = remember { androidx.compose.runtime.mutableStateMapOf<String, Long>() }
    val fixedEditing = remember { mutableSetOf<String>() }
    val toolbarUi = remember { WorkspaceToolbarUi() }
    val magnifierPointerHover = remember {
        androidx.compose.runtime.mutableStateMapOf<String, Pair<Boolean, Boolean>>()
    }
    var dragProxy by remember { mutableStateOf<MagnifiedWindow?>(null) }
    val windowDragRay = remember { WindowDragRay() }
    val windowGrab = remember { WindowGrabController { workspace.pinchThresholds } }
    val pinchSettings = rememberUpdatedState(workspace.pinchThresholds)
    val mouseGestures = remember {
        MouseGestures(thresholds = { pinchSettings.value }) { Log.i("Floatdesk", it) }
    }
    val palmInteraction = remember { WorkspacePalmInteraction() }
    var panelPressed by remember { mutableStateOf<PalmAction?>(null) }
    var feedbackAt by remember { mutableStateOf(0L) }
    var panelEyePermissionAsked by remember { mutableStateOf(false) }
    val clickView = LocalView.current
    LaunchedEffect(feedbackAt) {
        if (feedbackAt > 0) {
            delay(180)
            panelPressed = null
        }
    }
    var palmInputEpoch by remember { mutableStateOf(PalmInputEpoch()) }
    var dimPointer by remember { mutableStateOf(false) }
    val eyePermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted)
                android.widget.Toast.makeText(
                        context,
                        "Gaze permission was not granted. Hand pointing remains available.",
                        android.widget.Toast.LENGTH_LONG,
                    )
                    .show()
        }
    val windowDetailAvailable = connection.workspaceInfo.value?.windowMagnify == true
    LaunchedEffect(
        workspace.sphericalWarp,
        workspace.gazeToFocus,
        workspace.magnifyWindow,
        windowDetailAvailable,
    ) {
        if (
            (workspace.sphericalWarp ||
                workspace.gazeToFocus ||
                workspace.magnifyWindow ||
                windowDetailAvailable) &&
                context.checkSelfPermission("android.permission.EYE_TRACKING_FINE") !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
        )
            eyePermission.launch("android.permission.EYE_TRACKING_FINE")
    }
    val monitors by connection.monitors
    val status by connection.status
    val spatial = LocalSpatialCapabilities.current.isSpatialUiEnabled
    var latchedFollow by remember { mutableStateOf(false) }
    var holdingFist by remember { mutableStateOf(false) }
    var suppressFist by remember { mutableStateOf(false) }
    var manipulating by remember { mutableStateOf(false) }
    var followGeneration by remember { mutableIntStateOf(0) }
    var gestureNote by remember { mutableStateOf("Waiting for hand tracking…") }
    var pendingFocusMonitor by remember { mutableStateOf<Int?>(null) }
    var pendingFocusWindow by remember { mutableStateOf<Long?>(null) }
    var focusedDetailWindow by remember { mutableStateOf<Long?>(null) }
    fun requestFocus(target: FocusTarget) {
        if (connection.requestFocus(target)) {
            pendingFocusMonitor = 0
            pendingFocusWindow = target.windowId
        }
    }
    val focusGestures = remember { FocusGestures { pinchSettings.value } }
    val following = workspace.followRequested(latchedFollow, holdingFist, suppressFist)

    val grabs = remember { mutableMapOf<Int, TwoHandManipulation>() }
    val originInteraction = remember { WorkspaceOriginInteraction() }
    DisposableEffect(session) {
        session?.scene?.panelClippingConfig =
            androidx.xr.scenecore.PanelClippingConfig(isDepthTestEnabled = false)
        val current = session
        val listener = Runnable {
            Log.w("Floatdesk", "XR activity origin changed; cancelling gestures")
            if (pendingOriginSeat == null) pendingOriginSeat = "xr_origin_change"
            grabs.values.forEach { it.cancel() }
            manipulating = false
            suppressFist = true
            followGeneration += 1
        }
        current?.scene?.activitySpace?.addOriginChangedListener(listener)
        onDispose {
            runCatching { current?.scene?.activitySpace?.removeOriginChangedListener(listener) }
        }
    }
    val handTracking = remember { GrabTracking() }
    var submittedPaneRevision by remember { mutableIntStateOf(0) }
    val submittedSurfaces = remember { SubmittedSurfaces { submittedPaneRevision++ } }
    val grips = handTracking.points
    val displayHead = remember { AtomicReference<Pose?>(null) }
    val viewHalfAngles = remember {
        AtomicReference(
            floatArrayOf(Math.toRadians(35.0).toFloat(), Math.toRadians(30.0).toFloat())
        )
    }
    fun rebaseOrigin(target: Pose, units: Float) {
        val prior = workspace.layoutOrigin ?: return
        systemPlacements.replaceAll { _, record ->
            rebaseSupportingPlacement(record, prior, target, units)
        }
        workspace = workspace.rebaseLayoutOrigin(target, units)
    }

    fun recordPlacement(reason: String) {
        if (!store.hasPlacementChange(workspace)) return
        val view = magnifierViewer.get() ?: displayHead.get()
        if (view != null) workspace = workspace.copy(cursorMapReference = view)
        store.recordLayout(workspace, reason)
    }
    fun addFixedMagnifier() {
        val desktop = workspace.monitorAt(0) ?: return
        val viewer = magnifierViewer.get() ?: displayHead.get() ?: return
        val id = java.util.UUID.randomUUID().toString()
        val source =
            connection.workspaceInfo.value?.windows?.firstOrNull {
                it.id == (windowSelection.inPlaceWindow ?: windowSelection.lastFixedWindow)
            } ?: connection.workspaceInfo.value?.windows?.firstOrNull()
        if (windowSelection.lastFixedWindow == null) windowSelection.lastFixedWindow = source?.id
        val window =
            magnifiedWindow(
                source?.id ?: 0,
                source?.width ?: 1280,
                source?.height ?: 800,
                viewer,
                viewHalfAngles.get()[0],
                viewHalfAngles.get()[1],
                handTracking.unitsPerMeter,
                workspace.sphericalWarp && RenderPolicy.CustomMeshes,
            )
        val record =
            saveFixedMagnifier(
                id,
                window,
                desktop.copy(pose = workspace.layoutOrigin ?: desktop.pose),
                handTracking.unitsPerMeter,
            )
        store.recordLayout(workspace, "before adding magnifier")
        workspace =
            workspace.copy(
                magnifyWindow = true,
                fixedMagnifiers = workspace.fixedMagnifiers + record,
            )
        recordPlacement("add magnifier")
    }
    LaunchedEffect(workspace.magnifyWindow, workspace.fixedMagnifiers.isEmpty()) {
        windowSelection.dismiss(SystemClock.uptimeMillis())
        windowSelection.inPlaceWindow = null
        windowSelection.magnifierReady = false
        if (workspace.magnifyWindow) {
            while (
                workspace.fixedMagnifiers.isEmpty() &&
                    (workspace.monitorAt(0) == null || magnifierViewer.get() == null)
            ) delay(100)
            if (workspace.fixedMagnifiers.isEmpty()) {
                delay(100)
                if (workspace.fixedMagnifiers.isEmpty()) addFixedMagnifier()
            }
        }
    }
    fun resetDesk() {
        originInteraction.clear()
        windowSelection.dismiss(SystemClock.uptimeMillis())
        windowSelection.inPlaceWindow = null
        pendingFocusMonitor = null
        pendingFocusWindow = null
        focusedDetailWindow = null
        grabs.values.forEach { it.cancel() }
        pointerControl.clear()
        manipulating = false
        holdingFist = false
        suppressFist = true
        val head = magnifierViewer.get() ?: store.viewerReference ?: return
        val viewer =
            Pose(
                handTracking.points["VIEWER"]?.copyOf() ?: head.position.copyOf(),
                head.rotation.copyOf(),
            )
        val units = handTracking.unitsPerMeter
        store.recordLayout(workspace, "before reset")
        workspace =
            workspace.resetDesktopForViewer(
                monitors.map { Triple(it.name, it.width, it.height) },
                viewer,
                viewHalfAngles.get(),
                units,
            )
        layoutPlacementRevision++
        store.recordLayout(workspace, "reset")
        store.save(workspace)
        systemPlacements.clear()
        pendingOriginSeat = null
        followGeneration += 1
    }
    fun applyRestoredLayout(restored: WorkspaceFile) {
        pendingFocusMonitor = null
        pendingFocusWindow = null
        focusedDetailWindow = null
        grabs.values.forEach { it.cancel() }
        originInteraction.clear()
        originInteraction.pendingDownAt = null
        systemPlacements.clear()
        pointerControl.clear()
        workspace = restored
        layoutPlacementRevision++
        followGeneration++
    }
    val focusReply by connection.focusResult
    LaunchedEffect(focusReply) {
        val reply = focusReply ?: return@LaunchedEffect
        val index = pendingFocusMonitor ?: return@LaunchedEffect
        pendingFocusMonitor = null
        val selectedWindow = pendingFocusWindow
        pendingFocusWindow = null
        if (workspace.layoutModeActive) return@LaunchedEffect
        val rect = reply.rect
        if (!reply.ok || rect == null) {
            gestureNote = reply.message.ifEmpty { "Could not focus target" }
            return@LaunchedEffect
        }
        val bounds =
            focusReplyBounds(rect, submittedSurfaces.desktop(index)) {
                connection.directDesktopMapping(index)
            } ?: return@LaunchedEffect
        val screen = workspace.monitorAt(index) ?: return@LaunchedEffect
        val head = store.viewerReference ?: displayHead.get() ?: return@LaunchedEffect
        val viewer =
            Pose(
                handTracking.points["VIEWER"]?.copyOf() ?: head.position.copyOf(),
                head.rotation.copyOf(),
            )
        val angles = viewHalfAngles.get()
        grabs.values.forEach { it.cancel() }
        pointerControl.clear()
        manipulating = false
        val authored = workspace.unfocusedDesktop ?: screen
        val fitted =
            focusDesktopRegion(
                screen,
                bounds,
                viewer,
                angles[0],
                angles[1],
                handTracking.unitsPerMeter,
                workspace.sphericalWarp,
                workspace.desktopHome ?: authored.pose,
                authored,
            )
        if (workspace.layoutOrigin == null || workspace.desktopHome == null)
            workspace =
                workspace.copy(
                    layoutOrigin = workspace.layoutOrigin ?: screen.pose,
                    desktopHome = workspace.desktopHome ?: screen.pose,
                )
        workspace =
            workspace.copy(unfocusedDesktop = authored).monitorPlaced(index, fitted, store, false)
        focusedDetailWindow = selectedWindow
        gestureNote = ""
        pendingOriginSeat = null
        suppressFist = true
        followGeneration += 1
        clickView.playSoundEffect(android.view.SoundEffectConstants.CLICK)
    }
    var displayControlsOpen by remember { mutableStateOf(false) }
    fun includeSubmittedPane(key: String, file: WorkspaceFile): Boolean =
        workspacePaneIncluded(key, file, sceneActive, displayControlsOpen)
    LaunchedEffect(displayControlsOpen, sceneActive) {
        connection.setDesktopVisible(!displayControlsOpen)
        if (displayControlsOpen || !sceneActive) {
            toolbarUi.selection.clear()
            toolbarUi.target = null
        }
    }
    var displayControlsPose by remember { mutableStateOf(workspace.control.pose) }
    fun toggleDisplays() {
        displayControlsOpen = !displayControlsOpen
        if (displayControlsOpen) {
            displayHead.get()?.let { head ->
                val scale = settingsPanelScale(handTracking.unitsPerMeter)
                displayControlsPose =
                    Pose(
                        transformPoint(head, floatArrayOf(0f, -.15f * scale, -.9f * scale)),
                        head.rotation.copyOf(),
                    )
            }
        }
    }

    val redrawAim = remember { AtomicReference<() -> Unit>({}) }
    LaunchedEffect(session) {
        var frames = 0
        var began = SystemClock.uptimeMillis()
        while (isActive) {
            if (
                !connection.isRenderingActive() ||
                    session
                        ?.lifecycleOwner
                        ?.lifecycle
                        ?.currentState
                        ?.isAtLeast(Lifecycle.State.RESUMED) != true
            ) {
                delay(100)
                continue
            }
            androidx.compose.runtime.withFrameNanos {}
            frames++
            val now = SystemClock.uptimeMillis()
            if (now - began >= 5000) {
                Log.i("Floatdesk", "ray display frames=$frames windowMs=${now-began}")
                frames = 0
                began = now
            }
            runCatching { redrawAim.get().invoke() }
                .onFailure { Log.w("Floatdesk", "Ray frame update failed", it) }
        }
    }
    var guideRenderer by remember(session) { mutableStateOf<GrabGuideRenderer?>(null) }
    LaunchedEffect(session) {
        if (!RenderPolicy.GrabGuides) return@LaunchedEffect
        val current = session ?: return@LaunchedEffect
        val renderer =
            try {
                GrabGuideRenderer.create(current)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                Log.e("Floatdesk", "Could not load grab guide meshes", failure)
                return@LaunchedEffect
            }
        guideRenderer = renderer
        try {
            awaitCancellation()
        } finally {
            guideRenderer = null
            renderer.close()
        }
    }
    DisposableEffect(guideRenderer) {
        val renderer = guideRenderer
        onDispose { renderer?.close() }
    }
    fun toolbarOccluders(): List<MagnifiedWindow> =
        submittedSurfaces
            .visiblePanes()
            .filter { includeSubmittedPane(it.key, workspace) }
            .map { it.geometry }
    fun toolbarStripFor(target: ToolbarTarget?) =
        workspaceToolbarStrip(
            target,
            handTracking.unitsPerMeter,
            magnifierViewer.get(),
            handTracking.desktopSphereRadius,
            submittedSurfaces,
            connection.workspaceInfo.value?.windows.orEmpty(),
            ::toolbarOccluders,
        )
    var savedLayoutPreviews by remember(store) { mutableStateOf(store.layoutPreviews()) }
    val palmPreferences =
        remember(context) {
            context.getSharedPreferences("palm-menu", android.content.Context.MODE_PRIVATE)
        }
    val palmLayouts =
        remember(palmPreferences) {
            mutableStateMapOf<PalmPage, PalmCustomLayout>().apply {
                PalmPage.entries.forEach { page ->
                    PalmCustomLayout.read(palmPreferences.getString(page.name, null))?.let {
                        put(page, it)
                    }
                }
            }
        }
    var palmEdit by remember { mutableStateOf<PalmEditSession?>(null) }
    // The session effect survives recomposition. Read the editor state at each use.
    fun palmEditing() = palmEdit != null
    val palmAction: (PalmAction) -> Unit = { action ->
        val now = SystemClock.uptimeMillis()
        val eligible =
            !palmEditing() &&
                palmInputEpoch.allowed &&
                palmInteraction.panel != null &&
                now - palmInteraction.lastAction > 450 &&
                palmActionEnabled(action, workspace, connection.workspaceInfo.value)
        val traceAction =
            action == PalmAction.UNDO ||
                action == PalmAction.REDO ||
                action == PalmAction.RESET_SUPPORT ||
                action in PalmAction.LOAD_1..PalmAction.LOAD_3
        if (traceAction)
            Log.i(
                "FloatdeskLayout",
                "op=palm action=$action eligible=$eligible manipulating=$manipulating pane_editing=$magnifierMoving",
            )
        if (eligible) {
            palmInteraction.lastAction = now
            panelPressed = action
            feedbackAt = now
            clickView.playSoundEffect(android.view.SoundEffectConstants.CLICK)
            when (action) {
                PalmAction.EDIT -> {
                    palmInteraction.panel?.let { panel ->
                        palmEdit =
                            PalmEditSession(
                                panel,
                                panel.customLayout ?: PalmCustomLayout.defaults(panel.page),
                            )
                    }
                    palmInteraction.clearPoke()
                }
                PalmAction.FOLLOW -> {
                    latchedFollow = !latchedFollow
                    suppressFist = true
                    followGeneration += 1
                }
                PalmAction.RESET -> resetDesk()
                PalmAction.TAP_TO_FOCUS -> {
                    workspace = workspace.copy(tapToFocus = !workspace.tapToFocus)
                    store.save(workspace)
                }
                PalmAction.DRAG_TO_MOVE -> {
                    workspace = workspace.copy(dragToMove = !workspace.dragToMove)
                    store.save(workspace)
                }
                PalmAction.HANDS_OFF -> {
                    workspace = workspace.copy(handsOff = !workspace.handsOff)
                    if (workspace.handsOff) {
                        holdingFist = false
                        suppressFist = true
                    }
                    store.save(workspace)
                }
                PalmAction.SEARCH -> {
                    connection.disconnect()
                    connection.start(context)
                }
                PalmAction.SETTINGS -> {
                    session?.scene?.requestFullSpace()
                    toggleDisplays()
                }
                PalmAction.HAND_MOUSE -> {
                    workspace = workspace.copy(handMouse = !workspace.handMouse)
                    store.save(workspace)
                }
                PalmAction.LAYOUT,
                PalmAction.DONE -> {
                    if (action == PalmAction.LAYOUT) {
                        val view = magnifierViewer.get() ?: displayHead.get()
                        val legacyFocus =
                            workspace.unfocusedDesktop == null &&
                                workspace.monitorAt(0)?.let {
                                    it.viewCenterU != .5f || it.viewCenterV != .5f
                                } == true
                        workspace =
                            if (legacyFocus && view != null)
                                workspace.restoreDesktopFraming(
                                    monitors.map { Triple(it.name, it.width, it.height) },
                                    view,
                                    viewHalfAngles.get(),
                                    handTracking.unitsPerMeter,
                                )
                            else workspace.withoutDesktopFocus()
                        pendingFocusMonitor = null
                        pendingFocusWindow = null
                        focusedDetailWindow = null
                        store.recordLayout(workspace, "enter layout")
                    }
                    val done = action == PalmAction.DONE
                    grabs.values.forEach { it.cancel() }
                    originInteraction.clear()
                    pointerControl.clear()
                    manipulating = false
                    pendingFocusMonitor = null
                    toolbarUi.close()
                    latchedFollow = false
                    connection.cancelGazeFocus()
                    workspace = workspace.copy(layoutMode = !done)
                    palmInteraction.panel =
                        if (done) null else palmInteraction.panel?.copy(page = PalmPage.LAYOUT)
                    store.save(workspace)
                }
                PalmAction.RESET_ORIGIN -> {
                    val desktop = workspace.monitorAt(0)?.pose
                    val prior = workspace.layoutOrigin
                    if (desktop != null && prior != null) {
                        val origin = prior.copy(position = desktop.position.copyOf())
                        rebaseOrigin(origin, handTracking.unitsPerMeter)
                        store.recordLayout(workspace, "reset origin")
                    }
                }
                PalmAction.ALIGN_AXES,
                PalmAction.SNAP_OBJECTS,
                PalmAction.FACE_USER,
                PalmAction.AUTO_ADJUST,
                PalmAction.RESET_SUPPORT,
                PalmAction.UNDO,
                PalmAction.REDO,
                PalmAction.SAVE_1,
                PalmAction.SAVE_2,
                PalmAction.SAVE_3,
                PalmAction.LOAD_1,
                PalmAction.LOAD_2,
                PalmAction.LOAD_3 -> {
                    executeLayoutCommand(
                        action,
                        workspace,
                        manipulating || magnifierMoving,
                        store,
                        connection,
                        submittedSurfaces,
                        handTracking.unitsPerMeter,
                        magnifierViewer.get() ?: displayHead.get(),
                        layoutPlacementRevision,
                        includePane = ::includeSubmittedPane,
                        onAdjusted = { next, reason, reset ->
                            workspace = next
                            if (reset) layoutPlacementRevision++
                            systemPlacements.clear()
                            store.recordLayout(workspace, reason)
                        },
                        onRestored = ::applyRestoredLayout,
                        onPreviews = { savedLayoutPreviews = it },
                    )
                }
                PalmAction.PANELS -> {
                    workspace = workspace.copy(magnifySystemPanels = !workspace.magnifySystemPanels)
                    store.save(workspace)
                }
                PalmAction.REFERENCE -> {
                    workspace = workspace.copy(desktopReference = !workspace.desktopReference)
                    store.save(workspace)
                }
                PalmAction.WARP -> {
                    grabs.values.forEach { it.cancel() }
                    manipulating = false
                    followGeneration += 1
                    workspace =
                        workspace.copy(
                            sphericalWarp =
                                RenderPolicy.SphericalDesktop && !workspace.sphericalWarp
                        )
                    store.save(workspace)
                }
                PalmAction.DIAGNOSTICS -> {
                    workspace = workspace.copy(viewDetailDebug = !workspace.viewDetailDebug)
                    store.save(workspace)
                }
                PalmAction.AIM_MAGNIFY -> {
                    workspace = workspace.copy(aimToMagnify = !workspace.aimToMagnify)
                    store.save(workspace)
                }
                PalmAction.GAZE_FOCUS -> {
                    workspace = workspace.copy(gazeToFocus = !workspace.gazeToFocus)
                    store.save(workspace)
                }
                PalmAction.MAGNIFIER -> {
                    workspace = nextMagnifier(workspace)
                    store.save(workspace)
                }
                PalmAction.MOUSE_SPACES -> {
                    workspace = workspace.copy(cursorRemap = !workspace.cursorRemap)
                    store.save(workspace)
                }
            }
        }
    }
    val palmActionNow = rememberUpdatedState(palmAction)
    fun updateManipulation(active: Boolean, movingOrigin: Boolean = false) {
        if (!active && manipulating && workspace.layoutModeActive) {
            if (movingOrigin) store.recordLayout(workspace, "origin gesture")
            else recordPlacement("desktop gesture")
        }
        manipulating = active
        holdingFist = false
        suppressFist = true
        followGeneration += 1
    }
    val density = LocalDensity.current
    val pixelDensity = session?.scene?.virtualPixelDensity
    LaunchedEffect(session) {
        val current = session ?: return@LaunchedEffect
        var hands = emptyList<Pair<String, Hand>>()
        val sampledHands =
            java.util.concurrent.atomic.AtomicReference<List<Pair<String, Hand>>>(emptyList())
        val pinchFrames = PinchFrameBuffer()
        captureWorkspacePinches(sampledHands, pinchFrames)
        val headTracking = WorkspaceHeadTracking(current)
        Log.i(
            "Floatdesk",
            "head source view=${headTracking.hasViewpoint} device=${headTracking.hasDevice}",
        )
        val trackingPlacement = WorkspaceTrackingPlacement(store)
        val handFrames = WorkspaceHandTracking(current)
        val eyeTracking = WorkspaceEyeTracking(current, context)
        var lastPointerMode: PointerMode? = null
        var lastCursorTrace: CursorLocation? = null
        var lastCursorTraceAt = 0L
        val handMouseAim = HandMouseAim()
        val gestureDispatch =
            WorkspaceGestureDispatch(
                connection,
                windowGrab,
                windowDragRay,
                focusGestures,
                mouseGestures,
                handMouseAim,
            )
        val hudGaze = HudGazeRegions(ViewLayers.DiagnosticsDistanceM)
        var inputWasResumed = true
        var fistHeld = 0
        palmInteraction.beginSession()
        windowSelection.beginSession()
        var followLock: FollowLock? = null
        var seenGeneration = followGeneration
        var tick = 0
        fun skipGestureFrame() {
            sampledHands.set(emptyList())
            val now = SystemClock.uptimeMillis()
            pinchFrames.drain(now)
            palmInputEpoch = palmInputEpoch.update(false)
            windowGrab.cancel()
            windowDragRay.clear()
            dragProxy = null
            gestureDispatch.releaseHeldInput(now, handTracking)
            grips.clear()
            handTracking.pinched.clear()
        }
        while (isActive) {
            delay(if (connection.thermalPaused.value) 50 else 10)
            tick += 1
            val wantEyes =
                context.checkSelfPermission("android.permission.EYE_TRACKING_FINE") ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            val resumed =
                connection.isRenderingActive() &&
                    current.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            eyeTracking.update(wantEyes, resumed)
            if (!resumed) {
                windowSelection.dismiss(SystemClock.uptimeMillis())
                windowSelection.inPlaceWindow = null
                sampledHands.set(emptyList())
                if (inputWasResumed) {
                    if (pendingOriginSeat == null) pendingOriginSeat = "wake"
                    originInteraction.clear()
                    originInteraction.pendingDownAt = null
                    manipulating = false
                    windowGrab.cancel()
                    windowDragRay.clear()
                    dragProxy = null
                    toolbarUi.selection.clear()
                    toolbarUi.target = null
                    pinchFrames.drain(SystemClock.uptimeMillis())
                    palmInputEpoch = palmInputEpoch.update(false)
                    gestureDispatch.releaseHeldInput(SystemClock.uptimeMillis(), handTracking)
                    grabs.values.forEach { it.cancel() }
                    pointerControl.clear(resetAiming = true)
                    palmInteraction.panel = null
                    holdingFist = false
                    followLock = null
                    deskSpace.get()?.let { parent ->
                        guideRenderer?.update(
                            parent,
                            emptyList(),
                            submitSurface = connection::tryAuxiliarySurfaceUpdate,
                            submitModel = connection::tryAuxiliaryModelUpdate,
                        )
                        guideRenderer?.updateRays(
                            parent,
                            emptyMap(),
                            1f,
                            true,
                            connection::tryAuxiliarySurfaceUpdate,
                        )
                        guideRenderer?.updateLayoutOrigin(
                            parent,
                            null,
                            handTracking.unitsPerMeter,
                            submitSurface = connection::tryAuxiliarySurfaceUpdate,
                        ) {}
                    }
                    toolbarUi.highlight.value = null
                }
                inputWasResumed = false
                delay(100)
                continue
            }
            if (!inputWasResumed) {
                trackingPlacement.reacquire()
                hands = emptyList()
                headTracking.reacquire()
                tick = 1
                Log.i("Floatdesk", "tracking resources reacquired after wake")
            }
            inputWasResumed = true
            if (followGeneration != seenGeneration) {
                followLock = null
                seenGeneration = followGeneration
            }
            if (hands.size < 2 && tick % 50 == 1) {
                hands =
                    listOfNotNull(
                        trackingResult { "LEFT" to Hand.left(current) }.getOrNull(),
                        trackingResult { "RIGHT" to Hand.right(current) }.getOrNull(),
                    )
            }
            if (tick % 25 == 1) headTracking.retryMissing()
            val deviceState = headTracking.deviceState
            val trackingAvailable =
                current.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    (deviceState == null || deviceState.trackingState == TrackingState.TRACKING)
            val perceived =
                headTracking.leftPose ?: deviceState?.devicePose?.takeIf { trackingAvailable }
            headTracking.viewHalfAngles()?.let(viewHalfAngles::set)

            // SpatialExternalSurface is under Compose's recommended root, whose scale/pose
            // are independent of ActivitySpace. Always target the actual surface parent.
            val root = deskSpace.get().liveOrNull()
            if (root == null) {
                palmInteraction.panel = null
                skipGestureFrame()
                pointerControl.clear()
                continue
            }
            // A detached Compose root can still be returned by SceneCore until its
            // replacement is parented. Skip that frame instead of treating it as live.
            val coordinates =
                recoverGestureFrame(::skipGestureFrame) {
                    frameConversion {
                        val scale =
                            current.scene.perceptionSpace
                                .transformVectorTo(Vector3.Right, root)
                                .length
                        scale to perceived?.let { deskPose(current, root, it) }
                    }
                } ?: continue
            val (unitsPerMeter, candidateHead) = coordinates
            if (!unitsPerMeter.isFinite() || unitsPerMeter <= 0f) {
                skipGestureFrame()
                continue
            }
            handTracking.unitsPerMeter = unitsPerMeter
            handTracking.nowMs = SystemClock.uptimeMillis()
            handTracking.pinched.clear()
            val candidateReference = candidateHead?.toWorkspacePose()
            displayHead.set(candidateReference)
            val reliable =
                trackingPlacement.update(
                    handTracking.nowMs,
                    candidateReference,
                    trackingAvailable,
                    unitsPerMeter,
                    viewHalfAngles::get,
                    { workspace },
                    { pendingOriginSeat },
                    onWorkspace = { workspace = it },
                    onRecovered = {
                        followLock = null
                        grabs.values.forEach { it.cancel() }
                    },
                    onSeated = {
                        pendingOriginSeat = null
                        originInteraction.clear()
                        originInteraction.pendingDownAt = null
                        grabs.values.forEach { it.cancel() }
                        pointerControl.clear()
                        manipulating = false
                        holdingFist = false
                        suppressFist = true
                        followLock = null
                        windowSelection.dismiss(handTracking.nowMs)
                        windowSelection.inPlaceWindow = null
                    },
                )
            val head = candidateHead?.takeIf { reliable }
            // Head quality controls follow, not availability of independently tracked hands.
            if (!reliable) followLock = null
            val eyeRays =
                recoverGestureFrame(::skipGestureFrame) {
                    eyeTracking.rays(root, deviceState?.devicePose.takeIf { trackingAvailable })
                } ?: continue
            val hudHead = displayHead.get()
            val hudReading =
                hudHead != null &&
                    eyeRays.any { (origin, direction) ->
                        val local =
                            viewerInMonitor(origin, hudHead.position, hudHead.rotation)
                                .map { it / unitsPerMeter }
                                .toFloatArray()
                        val end =
                            viewerInMonitor(
                                    add(origin, direction),
                                    hudHead.position,
                                    hudHead.rotation,
                                )
                                .map { it / unitsPerMeter }
                                .toFloatArray()
                        hudGaze.hit(
                            local,
                            subtract(end, local),
                            viewHalfAngles.get()[0],
                            viewHalfAngles.get()[1],
                            workspace.showResources && workspace.viewDetailDebug,
                            workspace.viewDetailDebug || workspace.layoutModeActive,
                            workspace.sphericalWarp,
                        )
                    }
            val contentEyeRays = if (hudReading) emptyList() else eyeRays
            val renderedDesktop = submittedSurfaces.desktop(0)
            val currentEye = handTracking.points["VIEWER"] ?: candidateHead?.translation?.toArray()
            val desktopGuideRange =
                if (renderedDesktop != null && currentEye != null) {
                    val localEye =
                        viewerInMonitor(
                            currentEye,
                            renderedDesktop.pose.position,
                            renderedDesktop.pose.rotation,
                        )
                    val mesh = renderedDesktop.mesh
                    if (mesh != null)
                        (mesh.innerRadius - distance(localEye, mesh.eye)).takeIf {
                            it > .02f * unitsPerMeter
                        }
                    else {
                        val closest =
                            floatArrayOf(
                                localEye[0].coerceIn(
                                    -renderedDesktop.width * .5f,
                                    renderedDesktop.width * .5f,
                                ),
                                localEye[1].coerceIn(
                                    -renderedDesktop.height * .5f,
                                    renderedDesktop.height * .5f,
                                ),
                                0f,
                            )
                        distance(localEye, closest).takeIf { it > .02f * unitsPerMeter }
                    }
                } else null
            handTracking.desktopSphereRadius = desktopGuideRange
            connection.detailDebug(workspace.viewDetailDebug, workspace.showResources)
            grips.clear()
            head?.let {
                grips["HEAD"] = it.translation.toArray()
                val q = it.rotation
                grips["VIEW_DIRECTION"] =
                    floatArrayOf(
                        -2f * (q.x * q.z + q.w * q.y),
                        2f * (q.w * q.x - q.y * q.z),
                        -1f + 2f * (q.x * q.x + q.y * q.y),
                    )
            }
            // A sphere can be equidistant from one point: use the midpoint between the eyes.
            val rightEye = headTracking.rightPose
            val viewer =
                if (perceived != null && rightEye != null) {
                    androidx.xr.runtime.math.Pose(
                        (perceived.translation + rightEye.translation) * 0.5f
                    )
                } else perceived
            if (viewer != null && reliable) {
                grips["VIEWER"] =
                    recoverGestureFrame(::skipGestureFrame) {
                        frameConversion { deskPose(current, root, viewer) }.translation.toArray()
                    } ?: continue
            }
            displayHead
                .get()
                ?.takeIf { reliable }
                ?.let { reference ->
                    magnifierViewer.set(
                        Pose(grips["VIEWER"]?.copyOf() ?: reference.position, reference.rotation)
                    )
                    if (!magnifierViewerReady) magnifierViewerReady = true
                }
            sampledHands.set(hands)
            val handFrame =
                recoverGestureFrame(::skipGestureFrame) {
                    handFrames.sample(
                        hands,
                        root,
                        perceived,
                        tick % 100 == 0,
                        palmInteraction.hostSide,
                        workspace.pinchThresholds,
                        handTracking,
                    ) { allowed, quality ->
                        palmInputEpoch = palmInputEpoch.update(allowed)
                        for (side in quality.rejected) pointerControl.rejectHand(side)
                    }
                } ?: continue
            val quality = handFrame.quality
            val palmCandidates = handFrame.palmCandidates
            val aimPoses = handFrame.aimPoses
            val fingerTips = handFrame.fingerTips
            val mouseSamples = handFrame.mouseSamples
            val anyFist = handFrame.anyFist
            val anyOpen = handFrame.anyOpen
            if (tick % 100 == 0) {
                val note =
                    when {
                        hands.isEmpty() -> "This app is not receiving hand joints from the system."
                        handFrame.rawTracking == 0 ->
                            "Hand joints are paused, even though the system hands are visible."
                        head == null -> "Head pose is not updating, so follow cannot move the desk."
                        else -> ""
                    }
                if (note.isNotEmpty()) {
                    gestureNote = note
                } else if (
                    gestureNote.startsWith("Hand") ||
                        gestureNote.startsWith("This") ||
                        gestureNote.startsWith("Waiting") ||
                        gestureNote.startsWith("Head")
                ) {
                    gestureNote = ""
                }
                Log.i(
                    "Floatdesk",
                    "hands=${hands.size} raw=${handFrame.rawTracking} read=${handFrame.tracking} fist=$anyFist palm=${handFrame.palmShown} head=${head?.translation}",
                )
            }
            if (workspace.handsOff) suppressFist = true
            else if (anyOpen && !anyFist) suppressFist = false
            val fingerContact = mouseSamples.any { (side, sample) ->
                workspace.pinchThresholds.indexClosed(side, sample.indexMetres) ||
                    workspace.pinchThresholds.middleClosed(side, sample.middleMetres)
            }
            if (anyFist && workspace.fistFollowAllowed(suppressFist) && !fingerContact) {
                fistHeld += 1
                holdingFist = fistHeld >= 16
            } else {
                fistHeld = 0
                holdingFist = false
            }
            palmInteraction.updateVisibility(
                hands,
                palmCandidates,
                quality.overlapping,
                head,
                unitsPerMeter,
                workspace.layoutModeActive,
                palmEditing(),
                palmLayouts,
                fingerTips,
            ) {
                palmActionNow.value(it)
            }
            if (
                palmInteraction.panel != null &&
                    !panelEyePermissionAsked &&
                    context.checkSelfPermission("android.permission.EYE_TRACKING_FINE") !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                panelEyePermissionAsked = true
                eyePermission.launch("android.permission.EYE_TRACKING_FINE")
            }
            originInteraction.update(
                root,
                guideRenderer,
                handTracking,
                reliable,
                desktopGuideRange,
                submitSurface = connection::tryAuxiliarySurfaceUpdate,
                workspace = { workspace },
                viewer = magnifierViewer::get,
                displaysOpen = { displayControlsOpen },
                manipulating = { manipulating },
                inputAllowed = { palmInputEpoch.allowed },
                onMoved = ::rebaseOrigin,
                onStarted = {
                    grabs.values.forEach { it.cancel() }
                    pointerControl.clear()
                    updateManipulation(true)
                },
                onFinished = {
                    updateManipulation(false, movingOrigin = true)
                    store.save(workspace)
                },
            )
            advanceDesktopGrabs(
                workspace.layoutModeActive && !originInteraction.active,
                grabs,
                handTracking,
                store,
                workspace = { workspace },
                onWorkspace = { workspace = it },
                onManipulate = { updateManipulation(it) },
            )
            val hoverHands =
                pointerControl.hands(grips.keys, handTracking.nowMs, aimPoses).filterValues {
                    connection.desktopPoint(it.monitor, it.u, it.v) != null
                }
            acquireDesktopGrab(
                workspace.layoutModeActive &&
                    !originInteraction.active &&
                    !(toolbarUi.target != null &&
                        (toolbarUi.hovered || toolbarUi.gridHovered || toolbarUi.gridDragging)),
                workspace,
                grabs,
                handTracking,
                pointerControl.meshes,
                hoverHands,
                magnifierHands,
                contactTimes =
                    mapOf(
                        "LEFT" to pointerControl.contactTime("LEFT"),
                        "RIGHT" to pointerControl.contactTime("RIGHT"),
                    ),
                onManipulate = { updateManipulation(it) },
            )
            palmInteraction.updateGaze(
                handTracking.nowMs,
                workspace,
                latchedFollow,
                palmEditing(),
                contentEyeRays,
                mouseSamples,
                onAction = { palmActionNow.value(it) },
                onDiagnostics = { hits ->
                    if (tick % 50 == 0)
                        Log.i(
                            "Floatdesk",
                            "panel gaze resources=${eyeTracking.count} tracked=${eyeTracking.tracked} open=${eyeTracking.open} device=${deviceState?.trackingState} rays=${eyeRays.size} hits=$hits",
                        )
                },
            )
            fun magnifiedTarget(
                uv: Pair<Float, Float>,
                windowId: Long?,
                key: String,
            ): PointerTarget? {
                val bounds = connection.workspaceInfo.value?.bounds()
                return magnifierPointerTarget(
                    uv,
                    windowId,
                    key,
                    submittedSurfaces,
                    bounds,
                    connection.presentation(),
                )
            }
            val submittedReference = submittedSurfaces.pane("reference")?.geometry
            val desktopHands = hoverHands.filterKeys { it !in magnifierHands }
            val panelHands =
                magnifierHandTargets(magnifierHands, submittedReference != null, ::magnifiedTarget)
            val contextHands =
                if (workspace.handMouseActive)
                    desktopHands + panelHands.filterValues { it.spaceKey != "reference" }
                else emptyMap()
            val nativeFocusGazeEnabled =
                (workspace.focusMode || workspace.windowGrabMode) &&
                    pointerControl.systemGazeEnabled
            val desktopSubmissions = submittedSurfaces.visibleDesktops()
            fun desktopContact(hit: PointerTarget): FloatArray? =
                desktopSubmissions[hit.monitor]?.pointerWorldPoint(hit)
            val visibleMagnifiers =
                submittedSurfaces
                    .visiblePanes()
                    .filter { includeSubmittedPane(it.key, workspace) }
                    .map { it.key to it.geometry }
            val gaze =
                workspaceGazeFrame(
                    contentEyeRays,
                    desktopSubmissions,
                    visibleMagnifiers,
                    unitsPerMeter,
                    reliable,
                    nativeFocusGazeEnabled ||
                        connection.workspaceInfo.value?.windowMagnify == true ||
                        workspace.gazeToFocus,
                    nativeFocusGazeEnabled,
                    hudReading,
                    contextHands.isEmpty(),
                    pointerControl.systemGaze(),
                    gazeStabilizer,
                    handTracking.nowMs,
                    connection::desktopPoint,
                    ::magnifiedTarget,
                    toolbarGaze = { toolbarUi.gazeOver(contentEyeRays) },
                )
            val paneGaze = gaze.paneGaze
            val monitorGrab = originInteraction.active || grabs.values.any { it.engaged }
            val nativeManipulation = pointerControl.nativeManipulating
            val choice =
                pointerControl.choose(
                    nativeFocusGazeEnabled,
                    gaze.pointerTarget,
                    contextHands,
                    monitorGrab || nativeManipulation,
                    handTracking.nowMs,
                    previewHands = desktopHands.takeIf { workspace.layoutModeActive }.orEmpty(),
                )
            if (choice.mode != lastPointerMode) {
                Log.i(
                    "Floatdesk",
                    "mouse source=${choice.mode} hands=${hoverHands.mapValues {it.value.monitor}} eyes=${gaze.desktopHitCount} native=$nativeManipulation palm=${palmInteraction.panel!=null}",
                )
                lastPointerMode = choice.mode
            }
            dimPointer = workspace.handMouseActive && choice.mode == PointerMode.HAND
            val aimWasHeld = mouseGestures.engaged
            val aim =
                recoverGestureFrame(::skipGestureFrame) {
                    resolveWorkspaceMouseAim(
                        handMouseAim,
                        workspace.handMouseActive,
                        aimWasHeld,
                        choice.mode,
                        mouseGestures.heldTarget,
                        contextHands,
                        handTracking.nowMs,
                        unitsPerMeter,
                        magnifierViewer.get()?.position,
                        submittedSurfaces,
                        visibleMagnifiers,
                        magnifierHands,
                        pointerControl,
                        ::magnifiedTarget,
                        wristInDesk = { side ->
                            aimPoses[side]?.position?.let { point ->
                                frameConversion {
                                    deskPose(
                                        current,
                                        root,
                                        androidx.xr.runtime.math.Pose(
                                            Vector3(point[0], point[1], point[2])
                                        ),
                                    )
                                }
                                    .translation
                                    .toArray()
                            }
                        },
                    )
                } ?: continue
            val mouseBeamContact = aim.contact
            val focusInfo = connection.workspaceInfo.value
            val capturedChildren = connection.windowCaptures.popupGroups()
            connection.typingQuietMs = workspace.typingQuietMs
            if (!windowGrab.engaged && (workspace.gazeToFocus || focusInfo?.windowMagnify == true))
                connection.pollTyping(handTracking.nowMs)
            typingLocked = connection.typingLocked(handTracking.nowMs)
            val paneOwner = paneGaze?.first?.id?.let { connection.windowCaptures.owner(it) }
            val popupGaze = paneGaze?.third?.startsWith("menu:") == true
            val handChild =
                panelHands.keys.firstNotNullOfOrNull { side ->
                    val key = panelHands[side]?.spaceKey
                    visibleMagnifiers
                        .firstOrNull { it.first == key && it.first.startsWith("menu:") }
                        ?.second
                        ?.id
                }
            val shellGaze =
                paneOwner?.let { id -> focusInfo?.systemWindows?.any { it.id == id } } == true
            val toolbarEngaged =
                toolbarUi.updatePresence(
                    handTracking.nowMs,
                    contentEyeRays,
                    desktopHands,
                    grips,
                    ::desktopContact,
                    gaze.toolbarGaze,
                )
            windowSelection.update(
                handTracking.nowMs,
                workspace,
                focusInfo,
                capturedChildren,
                paneGaze,
                paneOwner,
                popupGaze,
                handChild,
                shellGaze,
                gaze.rawTarget,
                gaze.desktopTarget,
                pointerControl,
                magnifierHands,
                desktopHands,
                panelHands,
                pointerMode = choice.mode,
                hasEyeRays = eyeRays.isNotEmpty(),
                toolbarGaze = gaze.toolbarGaze,
                toolbarEngaged = toolbarEngaged,
                windowGrabbing = windowGrab.engaged,
                mouseEngaged = mouseGestures.engaged,
                typingLocked = typingLocked,
                hudReading = hudReading,
                magnifierMoving = magnifierMoving,
                reliable = reliable,
                resumed = resumed,
                displaysOpen = displayControlsOpen,
                palmOpen = palmInteraction.panel != null,
                monitorGrab = monitorGrab,
                nativeManipulation = nativeManipulation,
            )
            val referenceFocusEnabled = workspace.focusMode || workspace.windowGrabMode
            val referenceFocus =
                if (referenceFocusEnabled) panelHands.filterValues { it.spaceKey == "reference" }
                else emptyMap()
            val referenceGaze =
                paneGaze
                    ?.takeIf { referenceFocusEnabled && it.third == "reference" }
                    ?.second
                    ?.let { uv ->
                        PointerTarget(0, uv.first, uv.second, floatArrayOf(0f, 0f, 0f), "reference")
                    }
            val liveFocusContacts =
                focusAimContacts(
                    referenceFocus,
                    if (nativeFocusGazeEnabled && !hudReading) referenceGaze else null,
                )
            val dragPoses =
                grips
                    .filterKeys { it == "LEFT" || it == "RIGHT" }
                    .mapValues { (_, point) -> HandAimPose(point, floatArrayOf(0f, 0f, 0f, 1f)) }
            val heldDragContact =
                if (windowGrab.engaged) windowDragRay.point(dragPoses, handTracking.nowMs) else null
            val focusContacts = heldDragContact?.let { mapOf(it) } ?: liveFocusContacts
            val referenceMapping = submittedSurfaces.pane("reference")?.sourceMapping
            val dragPoint =
                heldDragContact?.second?.let { hit ->
                    referenceMapping?.extendedDesktopPoint(hit.u, hit.v)
                }
            val focusHover =
                if ((workspace.focusMode || workspace.windowGrabMode) && focusInfo != null)
                    focusContacts
                        .mapNotNull { (side, hit) ->
                            if (hit.monitor != 0) return@mapNotNull null
                            referenceMapping
                                ?.desktopPoint(hit.u, hit.v)
                                ?.let { (u, v) -> focusInfo.hover(u, v, capturedChildren) }
                                ?.let { side to it }
                        }
                        .toMap()
                else emptyMap()
            toolbarUi.updateHover(
                handTracking.nowMs,
                workspace,
                focusInfo,
                capturedChildren,
                pointerControl,
                paneGaze,
                panelHands,
                hoverHands,
                magnifierHands,
                magnifierPointerHover,
                gaze.desktopTarget,
                hudReading,
                contentEyeRays,
                grips["VIEWER"] ?: grips["HEAD"],
                ::desktopContact,
                connection::desktopPoint,
                toolbarEngaged,
                windowGrab.engaged ||
                    magnifierMoving ||
                    monitorGrab ||
                    nativeManipulation ||
                    displayControlsOpen ||
                    palmInteraction.panel != null ||
                    !sceneActive ||
                    !resumed,
                submittedSurfaces,
                ::toolbarStripFor,
            )
            val paneGrabPreview =
                workspace.layoutModeActive &&
                    magnifierHands.owner("LEFT")?.let { it == magnifierHands.owner("RIGHT") } ==
                        true
            val inputGate =
                WorkspaceInputGate(
                    thermalPaused = connection.thermalPaused.value,
                    layoutMode = workspace.layoutModeActive,
                    movingMagnifier = magnifierMoving,
                    workspacePanel = displayControlsOpen,
                    palmPanel = palmInteraction.panel != null,
                    editingPalm = palmEditing(),
                    paneGrabPreview = paneGrabPreview,
                    toolbarEngaged = toolbarEngaged,
                    toolbarHovered = toolbarUi.hovered,
                    snapGridDragging = toolbarUi.gridDragging,
                    desktopReserved = choice.mode.reservesDesktop,
                    nativeManipulation = nativeManipulation,
                    ambiguousHands = quality.overlapping && quality.continuousOwner == null,
                )
            val gestureBlocked = inputGate.gestureBlocked
            gestureDispatch.dispatch(
                pinchFrames,
                handTracking,
                { workspace },
                magnifierViewer::get,
                inputGate,
                mouseSamples,
                aim,
                aimWasHeld,
                focusInfo,
                focusHover,
                focusContacts,
                referenceFocus,
                dragPoses,
                submittedReference,
                heldDragContact,
                dragPoint,
                onDragProxy = { dragProxy = it },
                onFocus = { selected ->
                    if (selected.resetDesktop) resetDesk() else requestFocus(selected)
                },
                onScrollContact = {
                    clickView.playSoundEffect(android.view.SoundEffectConstants.CLICK)
                },
            )
            val previews =
                desktopGrabPreviews(
                    workspace.layoutModeActive &&
                        !monitorGrab &&
                        !nativeManipulation &&
                        !displayControlsOpen,
                    workspace,
                    hoverHands,
                    magnifierHands,
                    desktopSubmissions,
                    handTracking,
                )
            referenceInk.set(
                referenceVideoAim(
                    referenceFocusEnabled &&
                        !gestureBlocked &&
                        (heldDragContact == null || windowGrab.engaged),
                    focusContacts,
                    focusHover,
                    referenceMapping,
                    windowGrab.source,
                    windowGrab.preview,
                )
            )
            val keyLabel = connection.typingLabel(handTracking.nowMs)
            for ((index, placement) in
                workspace.layouts[workspace.activeLayout].orEmpty().withIndex()) {
                val typingWindow =
                    if (index == 0 && keyLabel != null)
                        focusInfo?.windows?.firstOrNull { it.id == connection.typingWindow }
                    else null
                connection.aimOverlay(
                    index,
                    desktopVideoAim(
                        index,
                        placement.pixelWidth,
                        desktopSubmissions[index],
                        keyLabel,
                        typingWindow,
                        connection.cursorWires["desktop"],
                        connection.cursorLocation,
                        magnifierViewer.get(),
                    ),
                )
            }
            guideRenderer?.let { renderer ->
                runCatching {
                    val guides =
                        grabs.mapNotNull { (index, grab) ->
                            workspace.monitorAt(index)?.let {
                                grab.displayGuide(
                                    TwoHandTargetFrame(
                                        "desktop:$index",
                                        it,
                                        pointerControl.meshes[index],
                                        workspace.workspaceSeat(handTracking.unitsPerMeter),
                                    )
                                )
                            } ?: previews[index]
                        } + handTracking.paneGuides.values
                    renderer.update(
                        root,
                        guides,
                        handTracking.desktopSphereRadius,
                        connection::tryAuxiliarySurfaceUpdate,
                        connection::tryAuxiliaryModelUpdate,
                    )
                    val location = connection.cursorLocation
                    if (location != null && location != lastCursorTrace) {
                        val now = handTracking.nowMs
                        val old = lastCursorTrace
                        if (
                            now - lastCursorTraceAt >= 1000L ||
                                old?.key != location.key && now - lastCursorTraceAt >= 200L
                        ) {
                            lastCursorTrace = location
                            lastCursorTraceAt = now
                            val submission = submittedSurfaces.pane(location.key)
                            Log.i(
                                "FloatdeskCursor",
                                "key=${location.key} mode=${choice.mode} source=${location.sourceX},${location.sourceY} uv=${location.u},${location.v} pane=${submission?.geometry?.id} frame=${submission?.framePts}",
                            )
                        }
                    }
                    val heldBeamContact = gestureDispatch.beam.endpoint(mouseBeamContact)
                    val mouseReleasedThisTick = gestureDispatch.beam.releasedThisFrame
                    val draw: () -> Unit = {
                        val contactsNow =
                            pointerControl
                                .hands(grips.keys, SystemClock.uptimeMillis(), aimPoses)
                                .filterValues {
                                    connection.desktopPoint(it.monitor, it.u, it.v) != null
                                }
                        val show =
                            (!workspace.layoutModeActive ||
                                handPreviewMonitor(contactsNow) == null &&
                                    handTracking.paneGuides.isEmpty()) &&
                                (palmInteraction.panel == null || workspace.layoutModeActive) &&
                                !monitorGrab &&
                                !nativeManipulation
                        val inToolbar = toolbarUi.hovered || toolbarUi.gridHovered
                        val heldAimSide =
                            handMouseAim.side.takeIf {
                                workspace.handMouseActive &&
                                    (mouseGestures.engaged ||
                                        mouseReleasedThisTick ||
                                        aim.path == "release")
                            }
                        val releasedReference =
                            windowDragRay.releasePoint(liveFocusContacts, handTracking.nowMs)
                        val dragHand = windowGrab.handSide ?: releasedReference?.first
                        val rays =
                            workspaceAimRays(
                                show,
                                inToolbar,
                                contactsNow,
                                grips,
                                magnifierHands,
                                visibleMagnifiers,
                                desktopSubmissions,
                                submittedReference,
                                if (windowGrab.engaged)
                                    windowDragRay.beamContact() ?: heldDragContact?.second
                                else releasedReference?.second,
                                heldAimSide,
                                heldBeamContact,
                                dragHand,
                                handTracking.unitsPerMeter,
                                handTracking.desktopSphereRadius,
                                pointerControl::departed,
                            )
                        renderer.updateRays(
                            root,
                            rays,
                            handTracking.unitsPerMeter,
                            true,
                            connection::tryAuxiliarySurfaceUpdate,
                        )
                    }
                    redrawAim.set(draw)
                }
                    .onFailure {
                        if (it is CancellationException) throw it
                        Log.e("Floatdesk", "Could not update grab guides", it)
                        guideRenderer = null
                        renderer.close()
                    }
            }
            val wantFollow =
                pendingOriginSeat == null &&
                    !workspace.layoutModeActive &&
                    !manipulating &&
                    head != null &&
                    (workspace.followRequested(latchedFollow, holdingFist, suppressFist))
            val currentFollowLock = followLock
            if (!wantFollow) {
                if (currentFollowLock != null) {
                    store.save(workspace)
                    followLock = null
                }
            } else if (currentFollowLock == null) {
                followLock = FollowLock.capture(head, workspace)
                gestureNote =
                    if (latchedFollow) {
                        "Following, latched with the button. Use Unlock follow to stop."
                    } else {
                        "Following while the fist stays closed."
                    }
            } else {
                workspace = currentFollowLock.advance(head, workspace)
            }
        }
    }
    LaunchedEffect(monitors) {
        if (monitors.isNotEmpty()) {
            grabs.values.forEach { it.cancel() }
            pointerControl.clear()
            val reconciled =
                workspace.reconcileMonitors(monitors.map { Triple(it.name, it.width, it.height) })
            val first = reconciled.monitorAt(0)
            val savedCenter =
                if (first != null && (first.viewCenterU != .5f || first.viewCenterV != .5f))
                    reconciled.layoutOrigin ?: first.pose
                else first?.pose
            val next =
                reconciled.copy(
                    layoutOrigin = reconciled.layoutOrigin ?: first?.pose,
                    desktopHome = reconciled.desktopHome ?: savedCenter,
                )
            if (next != workspace) {
                workspace = next
                store.save(next)
            }
        }
    }

    val controls =
        @Composable {
            ControlPanel(
                status = status,
                spatial = spatial,
                onDisconnect = {
                    connection.disconnect()
                    connection.start(context)
                },
                onOpenWorkspace = {
                    session?.scene?.requestFullSpace()
                    toggleDisplays()
                },
                onReset = { resetDesk() },
                headLocked = following,
                latchedFollow = latchedFollow,
                gestureNote = gestureNote,
                onToggleHead = {
                    latchedFollow = !latchedFollow
                    suppressFist = false
                    followGeneration += 1
                },
            )
        }

    if (session != null && pixelDensity != null) {
        val actionEpoch = palmInputEpoch.generation
        val desk: @Composable () -> Unit = {
            DeskContent(
                connection = connection,
                onDeskRoot = { root -> if (deskSpace.getAndSet(root) !== root) deskRootVersion++ },
                viewer = displayHead,
                sceneActive = sceneActive,
                viewerAngles = viewHalfAngles,
                workspace = workspace,
                onWorkspace = {
                    workspace = it
                    followGeneration += 1
                },
                monitors = monitors,
                store = store,
                density = density,
                pixelDensity = pixelDensity,
                palmPanel =
                    palmEdit?.let { it.panel.copy(customLayout = it.draft) }
                        ?: palmInteraction.panel,
                latchedFollow = latchedFollow,
                onPalmAction = { action ->
                    if (palmInputEpoch.accepts(actionEpoch)) palmAction(action)
                },
                handInputAllowed = palmInputEpoch.allowed,
                displayControlsOpen = displayControlsOpen,
                displayControlsPose = displayControlsPose,
                onCloseDisplays = { displayControlsOpen = false },
                onAddFixed = { addFixedMagnifier() },
                grabs = grabs,
                handTracking = handTracking,
                submittedSurfaces = submittedSurfaces,
                pointerControl = pointerControl,
                dimPointer = dimPointer,
                panelFocused = palmInteraction.focused,
                panelPressed = panelPressed,
                onManipulate = { updateManipulation(it) },
                savedLayoutPreviews = savedLayoutPreviews,
                palmEditing = palmEditing(),
                onPalmDraft = { draft -> palmEdit = palmEdit?.copy(draft = draft) },
                onPalmEdited = { page, layout ->
                    palmEdit = null
                    if (layout != null) {
                        palmLayouts[page] = layout
                        palmPreferences.edit().putString(page.name, layout.encode()).apply()
                        palmInteraction.panel = palmInteraction.panel?.copy(customLayout = layout)
                    }
                },
            )
        }
        key(sceneEpoch) { Subspace { desk() } }
        val magnifierPatch =
            (windowSelection.inPlaceWindow ?: windowSelection.lastFixedWindow)?.let {
                connection.workspaceInfo.value?.magnificationOwner(it) ?: it
            }
        val detailsVisible = sceneActive && !displayControlsOpen && !connection.thermalPaused.value
        val detailId =
            if (!detailsVisible) null
            else
                windowSelection.gazeDetailWindow
                    ?: focusedDetailWindow?.takeIf { id ->
                        connection.workspaceInfo.value?.windows?.any { it.id == id } == true
                    }
                    ?: magnifierPatch.takeIf { workspace.magnifyWindow }
        val magnifierRoot = remember(deskRootVersion) { deskSpace.get() }
        InPlaceWindowDetail(
            connection,
            detailId,
            { if (workspace.magnifyWindow) windowSelection.magnifierReady = true },
            { message ->
                if (workspace.magnifyWindow) windowSelection.magnifierFailed = true
                Log.w("Floatdesk", message)
            },
        )
        val layoutBasis =
            workspace.monitorAt(0)?.let { desktop ->
                workspace.layoutOrigin?.let { desktop.copy(pose = it) } ?: desktop
            }
        val fixedViewer = if (magnifierViewerReady) magnifierViewer.get() else null
        if (magnifierRoot != null && layoutBasis != null && fixedViewer != null) {
            WorkspaceReferencePane(
                session,
                magnifierRoot,
                layoutBasis,
                fixedViewer,
                magnifierViewer,
                connection,
                workspace,
                referencePane,
                { sceneActive && pendingOriginSeat == null },
                displayControlsOpen,
                layoutPlacementRevision,
                handTracking,
                submittedSurfaces,
                magnifierHands,
                referenceInk::get,
                saveInitialPlacement = { record ->
                    workspace = workspace.copy(referencePlacement = record)
                    store.save(workspace)
                },
                onPlacement = { next, changed, unit ->
                    referencePane = next
                    if (changed)
                        workspace =
                            workspace.copy(
                                referencePlacement =
                                    saveFixedMagnifier("reference", next, layoutBasis, unit)
                            )
                },
                onMoving = { moving ->
                    if (moving) fixedEditing.add("reference")
                    else if (fixedEditing.remove("reference")) recordPlacement("reference gesture")
                    magnifierMoving = fixedEditing.isNotEmpty()
                },
                onPointerHover = { hands, gaze ->
                    magnifierPointerHover["reference"] = hands to gaze
                },
            )
        }
        val renderedFixed =
            if (
                session != null &&
                    magnifierRoot != null &&
                    layoutBasis != null &&
                    fixedViewer != null
            ) {
                WorkspaceFixedMagnifiers(
                    session,
                    magnifierRoot,
                    layoutBasis,
                    fixedViewer,
                    magnifierViewer,
                    connection,
                    { workspace },
                    fixedRuntime,
                    fixedPins,
                    toolbarUi,
                    { windowSelection.inPlaceWindow ?: windowSelection.lastFixedWindow },
                    { sceneActive && pendingOriginSeat == null },
                    displayControlsOpen,
                    layoutPlacementRevision,
                    handTracking,
                    submittedSurfaces,
                    magnifierHands,
                    onReady = { windowSelection.magnifierReady = true },
                    onPlacement = { id, next, manipulated ->
                        fixedRuntime[id] = next
                        if (manipulated) {
                            val saved =
                                saveFixedMagnifier(
                                    id,
                                    next,
                                    layoutBasis,
                                    handTracking.unitsPerMeter,
                                )
                            workspace =
                                workspace.copy(
                                    fixedMagnifiers =
                                        workspace.fixedMagnifiers.map {
                                            if (it.id == id) saved else it
                                        }
                                )
                        }
                    },
                    onMoving = { id, editing ->
                        if (editing) fixedEditing.add(id)
                        else if (fixedEditing.remove(id)) recordPlacement("magnifier gesture")
                        magnifierMoving = fixedEditing.isNotEmpty()
                    },
                    onPointerHover = { id, hands, gaze ->
                        if (gaze) pointerControl.noteSystemGaze()
                        if (hands || gaze) magnifierPointerHover[id] = hands to gaze
                        else magnifierPointerHover.remove(id)
                    },
                )
            } else emptyList()
        val systemInfo by connection.workspaceInfo
        val renderedSystem =
            if (
                session != null &&
                    magnifierRoot != null &&
                    layoutBasis != null &&
                    fixedViewer != null &&
                    workspace.magnifySystemPanels
            ) {
                WorkspaceShellPanels(
                    session,
                    magnifierRoot,
                    layoutBasis,
                    fixedViewer,
                    magnifierViewer,
                    viewHalfAngles,
                    connection,
                    systemInfo,
                    { workspace },
                    { sceneActive && pendingOriginSeat == null },
                    displayControlsOpen,
                    layoutPlacementRevision,
                    handTracking,
                    submittedSurfaces,
                    magnifierHands,
                    systemRuntime,
                    systemPlacements,
                    editing = { id -> "system:$id" in fixedEditing },
                    onMoving = { id, moving ->
                        val key = "system:$id"
                        if (moving) fixedEditing.add(key)
                        else if (fixedEditing.remove(key)) recordPlacement("panel gesture")
                        magnifierMoving = fixedEditing.isNotEmpty()
                    },
                    savePlacement = { saved, persist ->
                        workspace =
                            workspace.copy(
                                systemPanels =
                                    workspace.systemPanels.filter { it.id != saved.id } + saved
                            )
                        if (persist) store.save(workspace)
                    },
                )
            } else emptyList()
        if (session != null && magnifierRoot != null && sceneActive && !displayControlsOpen) {
            WindowMagnifierPanel(
                session,
                magnifierRoot,
                dragProxy,
                connection,
                false,
                magnifierViewer,
                { handTracking.unitsPerMeter },
                handTracking,
                submittedSurfaces,
                {},
                { message -> Log.w("Floatdesk", message) },
                { _, _, _ -> },
                { _, _ -> },
                {},
                allowManipulation = false,
                showFrame = false,
                topologyKey = "window-drag-preview",
                receiveInput = false,
                projectFrame = false,
                projectionMode = workspace.sphericalWarp,
                foregroundOwnerKey = "reference",
            )
        }
        if (
            session != null &&
                magnifierRoot != null &&
                fixedViewer != null &&
                sceneActive &&
                !displayControlsOpen
        ) {
            WorkspaceCompanionPanes(
                session,
                magnifierRoot,
                connection,
                submittedSurfaces,
                submittedPaneRevision,
                renderedFixed,
                renderedSystem,
                systemInfo,
                fixedViewer,
                magnifierViewer,
                viewHalfAngles,
                handTracking,
                magnifierHands,
                workspace.sphericalWarp,
            )
        }
        PublishWorkspaceCursorTopology(
            connection,
            submittedSurfaces,
            workspace = { workspace },
            sceneActive = { sceneActive },
            displaysOpen = { displayControlsOpen },
            originPending = { pendingOriginSeat != null },
            viewer = magnifierViewer::get,
            unitsPerMeter = { handTracking.unitsPerMeter },
            includePane = ::includeSubmittedPane,
        )

        WorkspaceWindowToolbar(
            toolbarUi,
            workspace,
            systemInfo,
            density,
            pixelDensity,
            units = { handTracking.unitsPerMeter },
            viewerPose = magnifierViewer::get,
            desktopRadius = { handTracking.desktopSphereRadius },
            submissions = submittedSurfaces,
            occluders = ::toolbarOccluders,
            connection = connection,
            fixedPins = fixedPins,
            requestFocus = ::requestFocus,
            onAdd = ::addFixedMagnifier,
            onReferenceReset = {
                workspace = workspace.withoutDesktopFocus()
                pendingFocusMonitor = null
                pendingFocusWindow = null
                focusedDetailWindow = null
                store.save(workspace)
            },
            onReferenceGrid = { columns, rows ->
                workspace = workspace.copy(dragGridColumns = columns, dragGridRows = rows)
                store.save(workspace)
            },
            onRemove = { selected ->
                if (selected != null && workspace.fixedMagnifiers.size <= 1) {
                    workspace = workspace.copy(magnifyWindow = false)
                    store.save(workspace)
                    windowSelection.dismiss(SystemClock.uptimeMillis())
                } else if (selected != null) {
                    store.recordLayout(workspace, "before removing magnifier")
                    workspace =
                        workspace.copy(
                            fixedMagnifiers = workspace.fixedMagnifiers.filter { it.id != selected }
                        )
                    fixedPins.remove(selected)
                    fixedRuntime.remove(selected)
                    recordPlacement("remove magnifier")
                }
                magnifierPointerHover.remove(selected)
            },
        )
    } else {
        controls()
    }
}
