package dev.floatdesk.client.input

import android.util.Log
import dev.floatdesk.client.manipulation.GrabTracking
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.net.WorkspaceInfo
import dev.floatdesk.client.pane.MagnifiedWindow
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.monitorAt

/** Dispatch one batch of pinch samples in window-grab, focus, view and mouse order. */
internal class WorkspaceGestureDispatch(
    private val connection: DeskConnection,
    private val windowGrab: WindowGrabController,
    private val windowDragRay: WindowDragRay,
    private val focusGestures: FocusGestures,
    private val mouseGestures: MouseGestures,
    private val handMouseAim: HandMouseAim,
    private val viewGestures: ViewGestures,
) {
    val beam = MouseDragBeam()
    private var dragReleasedAt = 0L
    private var dragReleasedTarget: PointerTarget? = null
    private val lastMouseContact = mutableMapOf<String, String>()
    private var lastFocusGate = "<initial>"

    /** Cancel buffered gesture ownership and end host input even without a current mapping. */
    fun releaseHeldInput(nowMs: Long, handTracking: GrabTracking) {
        focusGestures.update(false, true, emptyMap(), emptyMap())
        viewGestures.cancel()
        val release = mouseGestures.update(nowMs, false, true, emptyMap(), null)
        beam.beginFrame()
        beam.sample(release, null, null)
        sendMousePointer(release, release.target?.hostPoint(connection::desktopPoint))
        release.scroll?.let { connection.touchpad(it.fingers, it.x, it.y) }
        handTracking.pointerHeld = false
    }

    /**
     * A held mouse button and a held view gesture exclude each other.
     *
     * [mouseMayStart] and [viewMayStart], which gets the side of the hand, are asked once when a
     * pinch would take hold. [onView] receives what the view gestures did, in order.
     */
    fun dispatch(
        pinchFrames: PinchFrameBuffer,
        handTracking: GrabTracking,
        workspace: () -> WorkspaceFile,
        viewer: () -> Pose?,
        inputGate: WorkspaceInputGate,
        mouseSamples: Map<String, FingerPinch>,
        aim: MouseAimResult,
        aimWasHeld: Boolean,
        focusInfo: WorkspaceInfo?,
        focusHover: Map<String, FocusHover>,
        focusContacts: Map<String, PointerTarget>,
        referenceFocus: Map<String, PointerTarget>,
        dragPoses: Map<String, HandAimPose>,
        submittedReference: MagnifiedWindow?,
        heldDragContact: Pair<String, PointerTarget>?,
        dragPoint: Pair<Float, Float>?,
        onDragProxy: (MagnifiedWindow?) -> Unit,
        onFocus: (FocusTarget) -> Unit,
        onScrollContact: () -> Unit,
        mouseMayStart: () -> Boolean,
        viewMayStart: (String) -> Boolean,
        onView: (ViewGestureEvent) -> Unit,
    ) {
        val focusGate =
            inputGate.focusReasons(mouseSamples.isNotEmpty(), connection.focusBusy.value)
        val focusGateKey = "$focusGate|${workspace().pinchThresholds}"
        if (workspace().focusMode && focusGateKey != lastFocusGate) {
            Log.i(
                "Floatdesk",
                "focus input gate=${focusGate.ifEmpty{"open"}} thresholds=${workspace().pinchThresholds}",
            )
            lastFocusGate = focusGateKey
        }
        val gestureBlocked = inputGate.gestureBlocked
        val mouseAim = aim.target
        val mouseBeamContact = aim.contact
        val mouseAimPath = aim.path
        beam.beginFrame()
        val pinchDrain = pinchFrames.drainWithStats(handTracking.nowMs)
        if (pinchDrain.overwritten > 0 || pinchDrain.stale > 0)
            Log.i(
                "FloatdeskPinch",
                "buffer drain overwritten=${pinchDrain.overwritten} stale=${pinchDrain.stale} kept=${pinchDrain.frames.size} at=${handTracking.nowMs}",
            )
        for (frame in pinchDrain.frames) {
            val samples =
                frame.samples
                    .filterKeys { it in mouseSamples }
                    .mapValues { (side, sample) ->
                        val basis = mouseSamples.getValue(side)
                        sample.copy(right = basis.right, up = basis.up)
                    }
            if (workspace().handMouse)
                for ((side, sample) in frame.samples) {
                    val contact =
                        (if (workspace().pinchThresholds.indexClosed(side, sample.indexMetres)) 1
                        else 0) or
                            (if (
                                workspace().pinchThresholds.middleClosed(side, sample.middleMetres)
                            )
                                2
                            else 0) or
                            (if (workspace().pinchThresholds.ringClosed(side, sample.ringMetres)) 4
                            else 0)
                    val accepted = side in samples
                    val mouseBlocked =
                        inputGate.mouseBlocked(
                            mouseGestures.engaged,
                            mouseAim?.sourcePoint != null,
                            referenceFocus.isNotEmpty() && mouseAim == null,
                        )
                    val state = "$contact|$accepted|$mouseBlocked|${workspace().handMouseActive}"
                    if (lastMouseContact.put(side, state) != state)
                        Log.i(
                            "FloatdeskPinch",
                            "contact side=$side fingers=$contact indexMm=${sample.indexMetres*1000} " +
                                "middleMm=${sample.middleMetres*1000} ringMm=${sample.ringMetres*1000} captured=${frame.sources[side]?:"unknown"} " +
                                "indexThresholdMm=${workspace().pinchThresholds.indexMetres(side)*1000} " +
                                "middleThresholdMm=${workspace().pinchThresholds.middleMetres(side)*1000} " +
                                "accepted=$accepted enabled=${workspace().handMouseActive} mouseBlocked=$mouseBlocked " +
                                "gestureBlocked=$gestureBlocked sampleAge=${handTracking.nowMs-frame.at}",
                        )
                }
            val wasGrabbing = windowGrab.engaged
            val trackedSide = windowGrab.handSide
            val trackingClosed =
                trackedSide?.let { side ->
                    mouseSamples[side]?.let {
                        workspace().pinchThresholds.indexClosed(side, it.indexMetres)
                    }
                } == true
            val grabUpdate =
                windowGrab.update(
                    frame.at,
                    workspace().windowGrabMode,
                    inputGate.windowGrabBlocked,
                    samples,
                    focusHover,
                    focusInfo,
                    dragPoint.takeIf { trackingClosed },
                    workspace().dragGridColumns to workspace().dragGridRows,
                )
            if (wasGrabbing || windowGrab.engaged) {
                val hit = heldDragContact?.second
                Log.i(
                    "FloatdeskDrag",
                    "reference sample_ms=${frame.at} held=${windowGrab.engaged} uv=${hit?.u},${hit?.v} " +
                        "mapped=${dragPoint?.first},${dragPoint?.second} preview=${grabUpdate.preview} move=${grabUpdate.move}",
                )
            }
            if (wasGrabbing != windowGrab.engaged)
                Log.i(
                    "Floatdesk",
                    "reference drag engaged=${windowGrab.engaged} aim=${windowGrab.aimSide} tracked=${dragPoint!=null} " +
                        "blocked=${inputGate.windowGrabBlocked} moved=${grabUpdate.move!=null} suppressFocus=${grabUpdate.suppressFocus}",
                )
            if (windowGrab.engaged) {
                if (trackingClosed) windowDragRay.acceptContact(heldDragContact?.second)
                val side = windowGrab.aimSide
                val handSide = windowGrab.handSide
                val hit = focusContacts[side]
                val hand = dragPoses[handSide]
                val reference = submittedReference
                val desktop =
                    workspace().monitorAt(0)?.let { base ->
                        reference?.let {
                            base.copy(
                                pose = it.pose,
                                physicalWidthM = it.width,
                                physicalHeightM = it.height,
                            )
                        }
                    }
                val source = windowGrab.source
                val b = focusInfo?.bounds()
                val view = viewer()
                if (
                    side != null &&
                        handSide != null &&
                        hit != null &&
                        hand != null &&
                        desktop != null &&
                        source != null &&
                        b != null &&
                        view != null
                )
                    windowDragRay.begin(
                        handSide,
                        hand,
                        hit,
                        desktop,
                        reference?.mesh,
                        view,
                        source,
                        b,
                        handTracking.unitsPerMeter,
                        side,
                    )
            } else if (wasGrabbing) windowDragRay.finish(handTracking.nowMs)
            onDragProxy(windowDragRay.pane)
            grabUpdate.raiseWindowId?.let { connection.windowAction(it, "raise") }
            grabUpdate.move?.let {
                connection.windowAction(it.id, if (it.width != null) "geometry" else "move", it)
            }
            val selected =
                focusGestures.update(
                    workspace().focusMode,
                    focusGate.isNotEmpty() || grabUpdate.suppressFocus,
                    samples,
                    focusHover,
                )
            if (selected != null) onFocus(selected)
            val viewFingers =
                workspace().viewFingers.takeUnless {
                    inputGate.viewBlocked(viewGestures.hold != null) ||
                        windowGrab.engaged ||
                        mouseGestures.engaged
                }
            viewGestures
                .update(
                    frame.at,
                    viewFingers.orEmpty(),
                    samples,
                    workspace().viewGestures.zoomWithIndex,
                    viewMayStart,
                )
                .takeIf { it != ViewGestureEvent.NONE }
                ?.let(onView)
            val mouseEngaged = mouseGestures.engaged
            val supportAim = mouseAim?.sourcePoint != null
            // The hand that pans and zooms moves no cursor, and the other one clicks nothing.
            val mouseBlocked =
                viewGestures.hold != null ||
                    inputGate.mouseBlocked(
                        mouseEngaged,
                        supportAim,
                        referenceFocus.isNotEmpty() && mouseAim == null,
                    )
            val mouse =
                mouseGestures.update(
                    frame.at,
                    workspace().handMouseActive,
                    mouseBlocked,
                    if (mouseEngaged) samples else samples.filterKeys { it !in referenceFocus },
                    mouseAim.takeUnless { aimWasHeld && !mouseEngaged },
                    mouseSamples,
                    mouseMayStart,
                )
            mouse.scroll?.let {
                if (it.fingers == 0) Log.i("Floatdesk", "mouse scroll released at=${frame.at}")
                connection.touchpad(
                    it.fingers,
                    if (workspace().reverseHandScroll) 1f - it.x else it.x,
                    if (workspace().reverseHandScroll) 1f - it.y else it.y,
                )
            }
            val dragEdge = beam.sample(mouse, mouseAim, mouseBeamContact)
            if (dragEdge) Log.i("Floatdesk", "mouse drag=${mouse.dragging}")
            val target = mouse.target
            val hostPoint = target?.hostPoint(connection::desktopPoint)
            if (dragEdge || mouse.dragging) {
                Log.i(
                    "FloatdeskDrag",
                    "dispatch down=${mouse.dragging} edge=$dragEdge sample_ms=${frame.at} " +
                        "aim_ms=${handTracking.nowMs} path=$mouseAimPath aim=${mouseAim?.u},${mouseAim?.v} " +
                        "target=${target?.u},${target?.v} host=${hostPoint?.first},${hostPoint?.second} key=${target?.spaceKey}",
                )
            }
            if (dragEdge) {
                dragReleasedAt = frame.at
                dragReleasedTarget = target.takeUnless { mouse.dragging }
                if (!mouse.dragging && target != null)
                    handMouseAim.releaseDrag(handTracking.nowMs, target)
            } else if (target != null && hostPoint != null) {
                dragReleasedTarget?.let { previous ->
                    if (frame.at - dragReleasedAt <= 1000L)
                        Log.i(
                            "Floatdesk",
                            "drag post-release delay_ms=${frame.at-dragReleasedAt} " +
                                "previous=${previous.spaceKey}:${previous.u},${previous.v} next=${target.spaceKey}:${target.u},${target.v} " +
                                "path=$mouseAimPath host=${hostPoint.first},${hostPoint.second}",
                        )
                    dragReleasedTarget = null
                }
            }
            sendMousePointer(mouse, hostPoint)
            mouse.clicked?.let { handMouseAim.pauseAfterClick(handTracking.nowMs, it) }
            mouse.click?.let {
                if (it.button == 3) onScrollContact()
                Log.i(
                    "FloatdeskPinch",
                    "click emitted button=${it.button} sampleAt=${frame.at} " +
                        "key=${it.target.spaceKey} child=${it.target.targetWindowId} owner=${it.target.captureOwnerId} uv=${it.target.paneUv}",
                )
                val hostPoint = it.target.hostPoint(connection::desktopPoint)
                if (hostPoint == null)
                    Log.i(
                        "FloatdeskPinch",
                        "click not dispatched reason=unmappable button=${it.button} key=${it.target.spaceKey}",
                    )
                else
                    connection.clickPointer(
                        it.target.monitor,
                        hostPoint.first,
                        hostPoint.second,
                        it.button,
                        it.target.targetWindowId,
                        it.target.captureOwnerId,
                    )
            }
        }
        handTracking.pointerHeld = mouseGestures.engaged || windowGrab.engaged
    }

    /** A released button must reach the host even when the current surface no longer maps. */
    private fun sendMousePointer(mouse: MouseGestureOutput, hostPoint: Pair<Float, Float>?) {
        val target = mouse.target
        if (target != null && hostPoint != null)
            connection.movePointer(
                target.monitor,
                hostPoint.first,
                hostPoint.second,
                mouse.dragging,
                target.spaceKey,
            )
        else if (!mouse.dragging) connection.releasePointer()
    }
}
