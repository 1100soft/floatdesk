package dev.floatdesk.client.net

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.compose.runtime.mutableStateOf
import dev.floatdesk.client.cursor.CursorLocation
import dev.floatdesk.client.cursor.CursorTopology
import dev.floatdesk.client.cursor.debugSegments
import dev.floatdesk.client.cursor.wires
import dev.floatdesk.client.geometry.ViewProjection
import dev.floatdesk.client.input.FocusTarget
import dev.floatdesk.client.input.WindowMove
import dev.floatdesk.client.media.AudioPlayer
import dev.floatdesk.client.media.MonitorDecoder
import dev.floatdesk.client.media.ScreenPresentation
import dev.floatdesk.client.media.VideoAim
import dev.floatdesk.client.media.VideoCompositor
import dev.floatdesk.client.surface.NativeJournal
import dev.floatdesk.client.surface.NativeSubmissionGate
import dev.floatdesk.client.surface.NativeTag
import dev.floatdesk.client.surface.RenderPolicy
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The connection to the host and everything the rest of the app reads from it or asks of it.
 *
 * Three threads change it. Main calls the public functions and owns all Compose states.
 * "floatdesk-control" runs the control loop, which ends with its epoch ([ControlLoopOwnership]).
 * "floatdesk-input" sends packets. The decoders, their surfaces and the presentation are guarded by
 * this object's monitor. A second epoch, `inputEpoch`, advances whenever the host may have
 * forgotten this client, and voids open requests and input of the time before.
 *
 * [dumpFile] receives the raw luma of decoded frames in place of a display, for tests.
 */
internal class DeskConnection(private val dumpFile: java.io.File? = null) {
    val status = mutableStateOf("Looking for your computer…")
    val problem = mutableStateOf<String?>(null)
    @Volatile private var appContext: Context? = null
    private var events = ConnectionEventLog(null)
    @Volatile private var startedAt = 0L
    @Volatile private var lastHostReplyAt = 0L
    @Volatile private var lastBeaconAt = 0L
    private var lastProblemCheck = 0L
    private var lastProblem: String? = null
    val monitors = mutableStateOf<List<MonitorHello>>(emptyList())
    val cursors = mutableStateOf<Map<Int, CursorView>>(emptyMap())

    val displayState =
        mutableStateOf(Packet.MonitorStatus(0, true, 0, 0, "Checking available displays…"))
    val displayBusy = mutableStateOf(false)
    val workspaceInfo = mutableStateOf<WorkspaceInfo?>(null)
    val resourceStatus = mutableStateOf("Waiting for resource telemetry…")
    @Volatile private var videoQuality = 0
    @Volatile private var videoMbps = 0f
    @Volatile private var videoSharpen = 0f
    @Volatile private var detailTargetFps = 30
    private var localResources: LocalResources? = null
    @Volatile private var hostSoak: HostSoakSample? = null
    private val cooling = ThermalVideoGate()
    val thermalPaused = mutableStateOf(false)
    private val optionalRenderingLimited = mutableStateOf(false)
    val limitOptionalRendering
        get() = optionalRenderingLimited.value

    @Volatile private var heat = HeatStep.Full

    fun isVideoActive() = renderingActive && heat != HeatStep.Paused

    private fun updateThermal(level: Int, celsius: Float?, now: Long) {
        optionalRenderingLimited.value = level >= android.os.PowerManager.THERMAL_STATUS_SEVERE
        val before = heat
        val step = cooling.update(level, celsius, now)
        if (step == before) return
        heat = step
        thermalPaused.value = step == HeatStep.Paused
        Log.i("Floatdesk", "Video $step after $before at thermal level $level, sensor $celsius")
        if (step != HeatStep.Paused && before != HeatStep.Paused) return sendRenderingState()
        applyVideoActivity()
        if (step != HeatStep.Paused && renderingActive) askKeyframe()
    }

    fun configureVideo(quality: Int, mbps: Float, sharpen: Float, targetFps: Int = 30) {
        val encodingChanged = videoQuality != quality || videoMbps != mbps
        detailTargetFps = targetFps
        videoQuality = quality
        videoMbps = mbps
        videoSharpen = sharpen
        decoders.values.forEach { it.sharpening(sharpen) }
        if (encodingChanged) sendEncoderSettings()
    }

    private val audio = AudioPlayer(VideoSockets.AudioPort)

    /** Play the desktop's sound on the headset. The next hello tells the host. */
    fun configureAudio(enabled: Boolean) = audio.setEnabled(enabled)

    private fun sendEncoderSettings() = send(HostCommands.encoderSettings(videoQuality, videoMbps))

    private fun publishResources() {
        val state = detailDiagnostics.get()
        main.post { resourceStatus.value = state.hostResources + "\n" + state.localResources }
    }

    val windowCaptureEpoch = androidx.compose.runtime.mutableIntStateOf(0)
    @Volatile private var detailSession = 0L
    private val detailDiagnostics = AtomicReference(DetailDiagnostics())

    fun refreshOutput(index: Int) {
        decoders[index]?.refreshOutput()
    }

    /** Stop drawing the desktop until [refreshOutput]. Its surface keeps the last picture. */
    fun releaseOutput(index: Int) {
        decoders[index]?.releaseOutput()
    }

    fun outputPixels(index: Int) = decoders[index]?.outputPixels()

    fun diagnosticSnapshot() =
        decoders[0]?.diagnosticSnapshot()
            ?: DiagnosticSnapshot(detailDiagnostics.get(), "Waiting for video")

    fun qualityOutputLimit(): Int = decoders[0]?.qualityOutputLimit() ?: 4096

    fun detailDebug(showOverlay: Boolean, showResources: Boolean) {
        if (
            detailDiagnostics.get().let {
                it.showOverlay == showOverlay && it.showResources == showResources
            }
        )
            return
        val state = detailDiagnostics.updateAndGet {
            it.copy(showOverlay = showOverlay, showResources = showResources)
        }
        decoders[0]?.detailDebug(state)
    }

    private val screenPresentation = AtomicReference(ScreenPresentation())
    private var screenSpacing = 0f
    val reloading = mutableStateOf(false)
    private val videoPending = AtomicBoolean(false)
    private val decoderGeneration = AtomicInteger()
    private val monitorSequence = AtomicInteger()
    private val monitorPending = AtomicInteger()
    private var currentMonitors = emptyList<MonitorHello>()
    private val hostDiscovery = HostDiscovery(cable = UsbRelay.Endpoint)
    @Volatile private var usb: UsbRelay? = null
    @Volatile private var lastAcceptedHello = 0L
    private val activeSurfaces = ConcurrentHashMap<Int, Surface>()
    private val main = Handler(Looper.getMainLooper())
    private val cursorImages = HostCursorImages(main, cursors)
    private val inputEpoch = AtomicInteger()
    @Volatile private var renderingActive = true
    @Volatile private var desktopVisible = true
    private val decoders = ConcurrentHashMap<Int, MonitorDecoder>()
    private val viewProjections = HashMap<Int, ViewProjection?>()
    @Volatile private var outgoing: Handler? = null
    private val pointerDispatch =
        PointerDispatch(
            outgoing = { outgoing },
            connected = { lastAcceptedHello != 0L },
            hasMonitor = { monitor -> monitors.value.any { it.index == monitor } },
            inputEpoch = inputEpoch,
            running = { running },
            control = { control },
            remote = { pendingRemote },
        )
    private var outgoingThread: HandlerThread? = null
    private val focusRequests =
        FocusRequests(main, { outgoing }, ::send, monitorSequence::incrementAndGet)
    val focusResult
        get() = focusRequests.result

    val focusBusy
        get() = focusRequests.busy

    val gazeFocusError
        get() = focusRequests.gazeError

    private var lastGapAsk = 0L
    @Volatile private var control: DatagramSocket? = null
    private var beacon: DatagramSocket? = null
    private var videos: List<DatagramSocket> = emptyList()
    private var thread: Thread? = null
    private val controlOwner = ControlLoopOwnership()
    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var running = false
    @Volatile private var pendingRemote: InetSocketAddress? = null

    fun start(context: Context) {
        if (running) return
        appContext = context.applicationContext
        events =
            ConnectionEventLog(
                java.io.File(context.applicationContext.filesDir, "connection-events.log")
            )
        startedAt = android.os.SystemClock.elapsedRealtime()
        lastHostReplyAt = 0L
        lastBeaconAt = 0L
        lastProblem = null
        var opened = emptyList<DatagramSocket>()
        try {
            opened = VideoSockets.openAll()
            control = DatagramSocket().apply { broadcast = true }
            beacon =
                DatagramSocket(47001).apply {
                    broadcast = true
                    soTimeout = 1 // Beacon polling must not stall each control packet for 200 ms.
                }
        } catch (err: Exception) {
            opened.forEach { it.close() }
            control?.close()
            beacon?.close()
            status.value = "Could not listen for the computer: ${err.message}"
            problem.value = status.value
            Log.e("Floatdesk", status.value, err)
            events.append(status.value)
            return
        }
        videos = opened
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        multicastLock =
            wifi?.createMulticastLock("floatdesk")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        running = true
        usb = UsbRelay(log = ::logUsb).also { it.start() }
        audio.setOpen(true)
        val power = context.applicationContext.getSystemService(android.os.PowerManager::class.java)
        hostSoak = null
        val soakRates = SoakFrameRates()
        localResources =
            LocalResources(
                thermalStatus = { power?.currentThermalStatus ?: -1 },
                celsius = HeatSensor()::celsius,
                onThermal = { level, celsius, now ->
                    main.post { if (running) updateThermal(level, celsius, now) }
                },
                diagnosticsVisible = {
                    detailDiagnostics.get().let { it.showResources && it.showOverlay }
                },
                onSoak = { sample -> logSoakSample(sample, soakRates) },
            ) { message ->
                val value = detailDiagnostics.updateAndGet { it.copy(localResources = message) }
                decoders[0]?.detailDebug(value)
                publishResources()
            }
        outgoingThread =
            HandlerThread("floatdesk-input").also {
                it.start()
                outgoing = Handler(it.looper)
            }
        status.value = "Looking for your computer…"
        val epoch = controlOwner.claim()
        thread = Thread({ controlLoop(epoch) }, "floatdesk-control").also { it.start() }
    }

    private fun logUsb(message: String) {
        Log.i("Floatdesk", message)
        events.append(message)
    }

    private fun logSoakSample(sample: LocalSoakSample, rates: SoakFrameRates) {
        val native = NativeJournal.videoCounts()
        val frames = rates.sample(sample.at, decoders[0]?.windowRenderer()?.frameCounters())
        val host = hostSoak?.takeIf { sample.at - it.at in 0..HostSampleMaxAgeMs }
        val json =
            soakSampleJson(
                android.os.Process.myPid(),
                sample,
                native,
                renderingActive,
                heat,
                frames,
                host,
            )
        Log.i("Floatdesk", "soak_sample $json")
    }

    /**
     * End the connection and free its sockets and decoders. A hello that is being handled is
     * finished first, so nothing can open them again afterwards, and [start] may follow at once.
     */
    fun disconnect() {
        controlOwner.revoke()
        publishCursorMap(CursorTopology())
        invalidateHostState()
        localResources?.close()
        localResources = null
        hostSoak = null
        running = false
        control?.close()
        beacon?.close()
        audio.setOpen(false)
        usb?.stop()
        usb = null
        pointerDispatch.reset()
        outgoing = null
        outgoingThread?.quitSafely()
        outgoingThread?.join(500)
        outgoingThread = null
        pointerDispatch.resetPointerFlush()
        decoders.values.forEach { it.stop() }
        decoders.clear()
        currentMonitors = emptyList()
        screenPresentation.set(ScreenPresentation())
        monitorPending.set(0)
        focusRequests.clear()
        videoPending.set(false)
        decoderGeneration.incrementAndGet()
        videos.forEach { runCatching { it.close() } }
        videos = emptyList()
        thread?.join(500)
        thread = null
        control = null
        beacon = null
        pendingRemote = null
        hostDiscovery.clear()
        lastAcceptedHello = 0L
        multicastLock?.let { if (it.isHeld) it.release() }
        multicastLock = null
        main.post {
            monitors.value = emptyList()
            cursors.value = emptyMap()
            displayBusy.value = false
            workspaceInfo.value = null
            focusRequests.busy.value = false
            focusRequests.result.value = null
            reloading.value = false
            status.value = "Disconnected"
            problem.value = null
        }
    }

    fun isRenderingActive(): Boolean = renderingActive

    @Synchronized
    fun setDesktopVisible(visible: Boolean) {
        if (desktopVisible == visible) return
        desktopVisible = visible
        sendRenderingState()
        decoders.values.forEach { it.setRenderingActive(isVideoActive() && visible) }
    }

    private fun sendRenderingState() =
        send(HostCommands.renderState(isVideoActive() && desktopVisible, easedFps()))

    /** The most pictures per second while the headset is too warm for the full rate. */
    private fun easedFps() = RenderPolicy.EasedFps.takeIf { heat == HeatStep.Eased }

    @Synchronized
    fun setRenderingActive(active: Boolean) {
        renderingActive = active
        audio.setActive(active)
        if (!active) {
            cancelGazeFocus()
            publishCursorMap(CursorTopology())
        }
        applyVideoActivity()
    }

    @Synchronized
    private fun applyVideoActivity() {
        sendRenderingState()
        val active = isVideoActive()
        if (windowCapturesLazy.isInitialized()) windowCaptures.setActive(active)
        decoders.values.forEach { it.setRenderingActive(active && desktopVisible) }
    }

    private val rebuildStalledDecoders = java.util.concurrent.atomic.AtomicBoolean()
    private val outputRecoveryEpoch = java.util.concurrent.atomic.AtomicInteger()

    fun recoverRenderingOutputs() {
        val epoch = outputRecoveryEpoch.incrementAndGet()
        val started = android.os.SystemClock.elapsedRealtime()
        fun recover(attempt: Int) {
            if (
                !running ||
                    !isVideoActive() ||
                    !desktopVisible ||
                    outputRecoveryEpoch.get() != epoch
            )
                return
            val awaitingSurface = monitors.value.any { activeSurfaces[it.index]?.isValid != true }
            val stalled = decoders.filter { (index, decoder) ->
                outputNeedsRecovery(
                    activeSurfaces[index]?.isValid == true,
                    decoder.lastPresentedAt(),
                    started,
                )
            }
            if (attempt == 0 || stalled.isNotEmpty()) {
                stalled.values.forEach { it.recoverOutput() }
                pendingRemote?.let { remote -> stalled.values.forEach { it.punch(remote) } }
                send(Protocol.keyframeRequest(0xff))
            }
            if (attempt < 3 && (attempt == 0 || awaitingSurface || stalled.isNotEmpty()))
                main.postDelayed({ recover(attempt + 1) }, 1500L)
            else if (attempt == 3 && stalled.isNotEmpty() && dumpFile == null) {
                Log.w(
                    "Floatdesk",
                    "Rebuilding desktop decoders after wake without a presented frame",
                )
                rebuildStalledDecoders.set(true)
            }
        }
        main.post {
            windowCaptureEpoch.intValue++
            recover(0)
        }
    }

    private val displayRequests =
        DisplayRequests(
            monitorPending,
            monitorSequence,
            { displayBusy.value = true },
            ::send,
            { delay, run -> main.postDelayed({ run() }, delay) },
            { message ->
                displayState.value = displayState.value.copy(ok = true, message = message)
            },
            { requestDisplays() },
        )

    fun requestDisplays(action: Int = 0, index: Int = 0, width: Int = 1920, height: Int = 1080) {
        if (lastAcceptedHello == 0L || outgoing == null) return
        val id = displayRequests.begin() ?: return
        submitDisplayRequest(id, monitorCommand(id, action, index, width, height), action == 0)
    }

    fun requestRemoveDisplay(name: String) {
        if (lastAcceptedHello == 0L || outgoing == null) return
        val id = displayRequests.begin() ?: return
        submitDisplayRequest(id, HostCommands.display(id, 2, name, 0, 0), false)
    }

    fun requestArrangement(positions: List<Pair<Int, Int>>) {
        if (lastAcceptedHello == 0L) return
        val info = workspaceInfo.value ?: return
        if (positions.size != info.screens.size || outgoing == null) return
        val id = displayRequests.begin() ?: return
        val packet = HostCommands.arrangement(id, info.screens, positions)
        submitDisplayRequest(id, packet, false)
    }

    private fun submitDisplayRequest(id: Int, packet: ByteArray, readOnly: Boolean) {
        val handler = outgoing ?: return
        displayRequests.submit(id, packet, readOnly) { delay, run ->
            if (delay == 0L) handler.post { run() } else handler.postDelayed({ run() }, delay)
        }
    }

    private val windowCapturesLazy = lazy { WindowCapturePool(this) }
    val windowCaptures by windowCapturesLazy

    fun captureWindow(
        id: Long,
        video: VideoCompositor,
        failed: (String) -> Unit,
        frame: (Long, org.json.JSONObject) -> Unit,
    ): WindowVideo? {
        val remote = pendingRemote ?: return null
        return WindowVideo(
            java.net.InetSocketAddress(remote.address, remote.port + 2),
            detailSession,
            id,
            { minOf(detailTargetFps, easedFps() ?: RenderPolicy.WindowFps) },
            video,
            failed,
            video.input,
            frame,
            false,
        )
    }

    fun windowRenderer() = decoders[0]?.windowRenderer()

    fun hasWindowDetail() = decoders[0]?.windowRenderer()?.hasWindowDetail() == true

    private val typing = TypingActivity(::send)
    val typingWindow
        get() = typing.window

    var typingQuietMs by typing::quietMs

    fun typingLocked(now: Long = android.os.SystemClock.uptimeMillis()): Boolean =
        typing.locked(now)

    fun typingLabel(now: Long): String? = typing.label(now)

    fun pollTyping(now: Long) = typing.poll(now)

    fun cancelGazeFocus() = focusRequests.cancelGaze()

    fun requestGazeFocus(window: Long) {
        if (lastAcceptedHello == 0L) return
        focusRequests.requestGaze(window, typingQuietMs)
    }

    @Volatile var cursorLocation: CursorLocation? = null
    @Volatile var layoutMapDebug = floatArrayOf()
    private val cursorMap =
        CursorMapPublisher(
            inputEpoch,
            ::send,
            { workspaceInfo.value?.bounds() },
            ::presentation,
            { "active=$renderingActive visible=$desktopVisible" },
            { cursorLocation = null },
        )
    val cursorMapDebug
        get() = cursorMap.debugSegments

    val cursorWires
        get() = cursorMap.wires

    fun publishCursorMap(map: CursorTopology) = cursorMap.publish(map)

    private val windowRequests = WindowActionRequests(main, { outgoing }, ::send)

    fun windowAction(window: Long, action: String, move: WindowMove? = null) {
        if (lastAcceptedHello == 0L) return
        windowRequests.submit(monitorSequence.incrementAndGet(), window, action, move)
    }

    fun requestFocus(target: FocusTarget): Boolean =
        lastAcceptedHello != 0L && focusRequests.request(target)

    private fun monitorCommand(
        id: Int,
        action: Int,
        index: Int,
        width: Int,
        height: Int,
    ): ByteArray {
        val info =
            workspaceInfo.value ?: return Protocol.monitorCommand(id, action, index, width, height)
        val name = info.screens.getOrNull(index)?.name ?: ""
        return HostCommands.display(id, action, name, width, height)
    }

    @Synchronized
    fun attachSurface(index: Int, surface: Surface) {
        NativeJournal.record(
            NativeTag("desktop:$index"),
            "producer-attach",
            "surface=${System.identityHashCode(surface)}",
        )
        activeSurfaces[index] = surface
        decoders[index]?.attach(surface)
        send(Protocol.keyframeRequest(index))
    }

    @Synchronized
    fun configurePresentation(spacing: Float) {
        screenSpacing = spacing
        val state = displayState.value
        val value =
            if (currentMonitors.size > 1) ScreenPresentation()
            else
                workspaceInfo.value?.let { info ->
                    ScreenPresentation.from(
                        info.screens.map { it.width to it.height },
                        info.screens.map { it.x to it.y },
                        spacing,
                    )
                } ?: ScreenPresentation.from(state.screens, state.positions, spacing)
        screenPresentation.set(value)
        decoders.values.forEach { it.presentation(value) }
    }

    fun presentation(): ScreenPresentation = screenPresentation.get()

    fun presentedDesktopMapping(index: Int): ScreenPresentation? {
        val renderer = decoders[index]?.windowRenderer() ?: return screenPresentation.get()
        val output = activeSurfaces[index] ?: return null
        return renderer.presentedMapping(output)
    }

    fun directDesktopMapping(index: Int): ScreenPresentation? =
        decoders[index]?.takeIf { it.windowRenderer() == null }?.let { screenPresentation.get() }

    fun desktopPoint(monitor: Int, u: Float, v: Float): Pair<Float, Float>? =
        if (monitors.value.size == 1 && monitor == 0)
            presentedDesktopMapping(monitor)?.desktopPoint(u, v)
        else u to v

    @Synchronized
    fun projection(index: Int, value: ViewProjection?) {
        viewProjections[index] = value
        decoders[index]?.projection(value)
    }

    /** Whether the renderer has stopped. The frame loop sets the check that fits its session. */
    var rendererRejected: () -> Boolean = { false }
    private val nativeGate =
        NativeSubmissionGate(
            main,
            { thermalPaused.value },
            { limitOptionalRendering },
            { rendererRejected() },
        )
    internal val videoSurfaceTransactions
        get() = nativeGate.transactions

    internal fun queueVideoRetirement(tag: NativeTag, retire: () -> Unit) =
        nativeGate.queueRetirement(tag, retire)

    fun deferNativeMeshUpdates() = nativeGate.deferMeshUpdates()

    fun tryNativeMeshUpdate(submit: () -> Boolean): Boolean = nativeGate.tryMeshUpdate(0L, submit)

    fun tryNativeMeshUpdate(uploadBytes: Long, submit: () -> Boolean): Boolean =
        nativeGate.tryMeshUpdate(uploadBytes, submit)

    fun tryAuxiliarySurfaceUpdate(tag: NativeTag, target: String, submit: () -> Unit): Boolean =
        nativeGate.tryAuxiliarySurface(tag, target, submit)

    fun tryAuxiliaryModelUpdate(tag: NativeTag, target: String, submit: () -> Unit): Boolean =
        nativeGate.tryAuxiliaryModel(tag, target, submit)

    fun desktopPresentation(index: Int, surface: Surface): ScreenPresentation? =
        decoders[index]?.windowRenderer()?.presentedMapping(surface)

    fun desktopPresented(index: Int, surface: Surface): Boolean =
        desktopPresentation(index, surface) != null

    fun tryCornerMeshUpdate(submit: () -> Boolean): Boolean = nativeGate.tryIdleMeshUpdate(submit)

    fun tryDesktopShapeUpdate(index: Int, uploadBytes: Long, update: () -> Unit): Boolean {
        val compositor = decoders[index]?.windowRenderer()
        return tryNativeMeshUpdate(uploadBytes) {
            if (compositor != null) compositor.tryShapeUpdate(update)
            else {
                update()
                true
            }
        }
    }

    fun aimOverlay(index: Int, value: VideoAim) {
        decoders[index]?.overlay(value)
    }

    @Synchronized
    fun detachSurface(index: Int, expected: Surface? = null) {
        if (expected == null) activeSurfaces.remove(index)
        else if (!activeSurfaces.remove(index, expected)) return
        NativeJournal.record(
            NativeTag("desktop:$index"),
            "producer-detach",
            "surface=${System.identityHashCode(expected)}",
        )
        decoders[index]?.detach()
    }

    private fun invalidateHostState() {
        inputEpoch.incrementAndGet()
        windowRequests.clear()
        pointerDispatch.clearPending()
        cursorLocation = null
        cursorImages.clear()
        typing.clear()
        monitorPending.set(0)
        focusRequests.clear()
        val epoch = inputEpoch.get()
        main.post {
            if (inputEpoch.get() != epoch) return@post
            pointerDispatch.resetEdges()
            cursors.value = emptyMap()
            displayBusy.value = false
            focusRequests.busy.value = false
            focusRequests.result.value = null
        }
    }

    /** Runs on "floatdesk-control" until the ownership of [epoch] ends. */
    private fun controlLoop(epoch: Int) = control?.let { ControlLoop(epoch, it).run() }

    /**
     * Finds the host, says hello every second and handles the replies. Only packets from the
     * selected host count. All of its state is used on its own thread.
     */
    private inner class ControlLoop(private val epoch: Int, private var socket: DatagramSocket) {
        private val buffer = ByteArray(65535)
        private val incoming = DatagramPacket(buffer, buffer.size)
        private var lastHello = 0L
        private var lastReplyAt = android.os.SystemClock.elapsedRealtime()

        fun run() {
            socket.soTimeout = ReceiveTimeoutMs
            while (controlOwner.owns(epoch)) {
                try {
                    if (!(controlOwner.step(epoch, ::maintain) ?: break))
                        Thread.sleep(ReopenRetryMs)
                    incoming.setLength(buffer.size)
                    socket.receive(incoming)
                    val decoded = Protocol.decode(buffer.copyOf(incoming.length)) ?: continue
                    controlOwner.step(epoch) { handle(decoded) } ?: break
                } catch (_: SocketTimeoutException) {} catch (error: java.net.SocketException) {
                    if (!controlOwner.owns(epoch)) break
                    Log.w("Floatdesk", "Control socket failed", error)
                    events.append("control socket failed: $error")
                    if (controlOwner.step(epoch) { reopen("socket failure") } == false)
                        Thread.sleep(ReopenRetryMs)
                } catch (error: Exception) {
                    // A malformed/unexpected reply must not permanently stop heartbeats and
                    // telemetry.
                    if (!controlOwner.owns(epoch)) break
                    Log.w("Floatdesk", "Control packet rejected; keeping connection alive", error)
                }
            }
        }

        /**
         * Everything that is due without a packet. False if the control socket could not be
         * reopened.
         */
        private fun maintain(): Boolean {
            var reopened = true
            pollBeacon()
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastProblemCheck >= 1000) {
                lastProblemCheck = now
                reportProblem(
                    connectionProblem(
                        now,
                        startedAt,
                        lastHostReplyAt,
                        lastBeaconAt,
                        if (usb?.connected == true) HeadsetNetwork.USB
                        else headsetNetwork(appContext),
                    )
                )
            }
            if (pendingRemote != null && now - lastReplyAt >= ReplyTimeoutMs) {
                reopened = reopen("host replies timed out")
            }
            selectHost(now)
            sayHello(now)
            return reopened
        }

        /** Move to another address of the same host if it is better or this one does not answer. */
        private fun selectHost(now: Long) {
            if (usb?.consumeLoss() == true) hostDiscovery.withdraw(UsbRelay.Endpoint)
            val selected =
                hostDiscovery.select(
                    pendingRemote,
                    lastAcceptedHello != 0L && now - lastAcceptedHello < 5000,
                    now,
                )
            if (selected != null && selected != pendingRemote) {
                Log.i("Floatdesk", "Changing host interface $pendingRemote -> $selected")
                events.append("host interface: ${hostLabel(selected)}")
                lastAcceptedHello = 0L
                invalidateHostState()
                pendingRemote = selected
                lastHello = 0L
            }
        }

        /** Until a host is known, the hello goes to everyone on the network. */
        private fun sayHello(now: Long) {
            if (now - lastHello <= HelloIntervalMs) return
            if (pendingRemote == null && usb?.undecided() == true) return
            val hello =
                Protocol.clientHello("floatdesk", VideoSockets.FirstPort, audio.requestedPort)
            if (pendingRemote == null)
                runCatching { socket.send(DatagramPacket(hello, hello.size, Broadcast)) }
            else send(hello)
            lastHello = now
        }

        private fun reopen(reason: String): Boolean {
            val next =
                try {
                    DatagramSocket().apply {
                        broadcast = true
                        soTimeout = ReceiveTimeoutMs
                    }
                } catch (error: Exception) {
                    Log.e("Floatdesk", "Control socket reopen failed", error)
                    return false
                }
            val previous = socket
            socket = next
            control = next
            previous.close()
            // Host mutation deduplication includes the source endpoint. Never
            // resend an uncertain mutation after changing our ephemeral port.
            lastAcceptedHello = 0L
            invalidateHostState()
            lastHello = 0L
            lastReplyAt = android.os.SystemClock.elapsedRealtime()
            Log.w("Floatdesk", "Control socket reopened: $reason")
            events.append("control socket reopened: $reason")
            return true
        }

        private fun fromHost() =
            incoming.address == pendingRemote?.address && incoming.port == pendingRemote?.port

        private fun handle(decoded: Packet) {
            if (fromHost()) {
                lastReplyAt = android.os.SystemClock.elapsedRealtime()
                lastHostReplyAt = lastReplyAt
            }
            when (decoded) {
                is Packet.HostHello -> if (pendingRemote == null || fromHost()) acceptHello(decoded)
                is Packet.StreamState ->
                    if (fromHost())
                        main.post { reloading.value = decoded.reloading || videoPending.get() }
                is Packet.MonitorStatus -> if (fromHost()) onMonitorStatus(decoded)
                is Packet.Workspace -> if (fromHost()) onWorkspaceReply(decoded.json)
                is Packet.Cursor -> if (fromHost()) cursorImages.push(decoded.fragment)
                is Packet.Beacon -> Unit
                is Packet.Ignored -> Unit
            }
        }

        private fun acceptHello(hello: Packet.HostHello) {
            lastHostReplyAt = android.os.SystemClock.elapsedRealtime()
            if (pendingRemote == null) {
                pendingRemote = InetSocketAddress(incoming.address, incoming.port)
            }
            val recovered =
                lastAcceptedHello == 0L ||
                    detailSession != hello.sessionId ||
                    android.os.SystemClock.elapsedRealtime() - lastAcceptedHello > 3500L
            lastAcceptedHello = android.os.SystemClock.elapsedRealtime()
            onHello(hello, InetSocketAddress(incoming.address, incoming.port), recovered)
        }
    }

    /** Accept the answer to the open display request, or a state the host sent by itself. */
    private fun onMonitorStatus(status: Packet.MonitorStatus) {
        main.post {
            if (
                (status.requestId == 0 && monitorPending.get() == 0) ||
                    (status.requestId != 0 && monitorPending.compareAndSet(status.requestId, 0))
            ) {
                displayBusy.value = false
                displayState.value = status
                configurePresentation(screenSpacing)
            }
        }
    }

    private fun onWorkspaceReply(text: String) {
        val reply = runCatching { org.json.JSONObject(text) }.getOrNull() ?: return
        when (reply.optString("type")) {
            "windowActionResult" -> windowRequests.onResult(reply)
            "cursorOwner" -> cursorLocation = HostCommands.cursorLocation(reply)
            "typingState" -> typing.onReply(reply)
            "gazeFocusResult" -> focusRequests.onGazeResult(reply)
            "focusResult" -> focusRequests.onResult(reply)
            "resourceStats" -> onHostResources(HostResourceStats(reply))
            "status" ->
                parseWorkspaceInfo(text)?.let { info ->
                    main.post {
                        workspaceInfo.value = info
                        configurePresentation(screenSpacing)
                    }
                }
        }
    }

    private fun onHostResources(stats: HostResourceStats) {
        hostSoak = stats.soakSample(android.os.SystemClock.elapsedRealtime())
        val text = stats.text()
        val value = detailDiagnostics.updateAndGet { it.copy(hostResources = text) }
        decoders[0]?.detailDebug(value)
        publishResources()
    }

    private fun reportProblem(next: String?) {
        val previous = lastProblem
        lastProblem = next
        if (next == previous) return
        if ((next == null) != (previous == null)) {
            val message = next?.let { "connection problem: $it" } ?: "connection recovered"
            if (next == null) Log.i("Floatdesk", message) else Log.w("Floatdesk", message)
            events.append(message)
        }
        main.post { if (running) problem.value = next }
    }

    private fun pollBeacon() {
        val socket = beacon ?: return
        val buffer = ByteArray(512)
        val packet = DatagramPacket(buffer, buffer.size)
        try {
            packet.setLength(buffer.size)
            socket.receive(packet)
        } catch (_: Exception) {
            return
        }
        val decoded = Protocol.decode(buffer.copyOf(packet.length)) ?: return
        if (decoded is Packet.Beacon) {
            lastBeaconAt = android.os.SystemClock.elapsedRealtime()
            val remote = InetSocketAddress(packet.address, decoded.listenPort)
            hostDiscovery.observe(remote, decoded.name, android.os.SystemClock.elapsedRealtime())
            if (pendingRemote != null) return
            pendingRemote = remote
            val label = decoded.name.ifEmpty { packet.address.hostAddress ?: "computer" }
            main.post { status.value = "Found $label" }
        }
    }

    @Synchronized
    private fun onHello(hello: Packet.HostHello, remote: InetSocketAddress, recovered: Boolean) {
        sendRenderingState()
        sendEncoderSettings()
        if (recovered) {
            invalidateHostState()
            detailSession = hello.sessionId
            decoders.values.forEach { it.punch(remote) }
            recoverRenderingOutputs()
            main.post {
                status.value =
                    "Connected to ${hostLabel(remote)}, ${hello.monitors.size} monitor(s)"
                requestDisplays()
            }
        }
        val healthy =
            !rebuildStalledDecoders.getAndSet(false) &&
                decoders.size == hello.monitors.size &&
                hello.monitors.all { decoders[it.index]?.isHealthy() == true }
        if (hello.monitors == currentMonitors && healthy) {
            // A dropped one-shot progress notification must not leave an overlay
            // behind after the host has returned to its normal heartbeat.
            if (!videoPending.get() && monitorPending.get() == 0)
                main.post { reloading.value = false }
            return
        }
        Log.i("Floatdesk", "Host handshake from $remote: ${hello.monitors.size} video stream(s)")
        main.post { reloading.value = hello.monitors.isNotEmpty() }
        val sameFormat =
            hello.monitors.map { it.copy(ssrc = 0) } == currentMonitors.map { it.copy(ssrc = 0) } &&
                healthy
        if (sameFormat) {
            currentMonitors = hello.monitors
            videoPending.set(true)
            main.post { monitors.value = hello.monitors }
            send(Protocol.keyframeRequest(0xff))
            return
        }
        val generation = decoderGeneration.incrementAndGet()
        decoders.values.forEach { it.stop() }
        decoders.clear()
        videoPending.set(hello.monitors.isNotEmpty())
        videos =
            try {
                VideoSockets.reopenClosed(videos)
            } catch (error: java.net.SocketException) {
                // Without decoders the next hello, a second later, comes back here.
                Log.w("Floatdesk", "Video ports unavailable", error)
                events.append("video ports unavailable: $error")
                return
            }
        currentMonitors = hello.monitors
        for (monitor in hello.monitors) {
            val video = videos.getOrNull(monitor.index) ?: continue
            val decoder =
                MonitorDecoder(
                    video,
                    monitor.width,
                    monitor.height,
                    dumpFile,
                    ::askKeyframe,
                    onFrame = {
                        if (
                            decoderGeneration.get() == generation &&
                                videoPending.compareAndSet(true, false)
                        )
                            main.post { reloading.value = false }
                    },
                    onNack = { source, sequence ->
                        send(Protocol.videoNack(monitor.index, source, sequence))
                    },
                )
            decoder.sharpening(videoSharpen)
            decoder.presentation(
                if (hello.monitors.size > 1) ScreenPresentation() else screenPresentation.get()
            )
            decoder.projection(viewProjections[monitor.index])
            activeSurfaces[monitor.index]?.let { decoder.attach(it) }
            decoder.punch(remote)
            decoder.setRenderingActive(isVideoActive() && desktopVisible)
            decoder.start()
            decoders[monitor.index] = decoder
        }
        send(Protocol.keyframeRequest(0xff))
        main.post {
            monitors.value = hello.monitors
            if (monitorPending.get() == 0) requestDisplays()
            status.value = "Connected to ${hostLabel(remote)}, ${hello.monitors.size} monitor(s)"
        }
    }

    private fun hostLabel(remote: InetSocketAddress) =
        if (remote == UsbRelay.Endpoint) "the computer over USB"
        else "${remote.hostString}:${remote.port}"

    private fun askKeyframe() {
        val now = System.currentTimeMillis()
        if (now - lastGapAsk < 1000) return
        lastGapAsk = now
        send(Protocol.keyframeRequest(0xff))
    }

    fun movePointer(
        monitor: Int,
        x: Float,
        y: Float,
        dragging: Boolean = false,
        spaceKey: String? = null,
    ) = pointerDispatch.movePointer(monitor, x, y, dragging, spaceKey)

    fun releasePointer() = pointerDispatch.releasePointer()

    fun clickPointer(
        monitor: Int,
        x: Float,
        y: Float,
        button: Int,
        targetWindowId: Long? = null,
        captureOwnerId: Long? = null,
    ) = pointerDispatch.clickPointer(monitor, x, y, button, targetWindowId, captureOwnerId)

    fun touchpad(fingers: Int, x: Float, y: Float) = pointerDispatch.touchpad(fingers, x, y)

    private fun send(bytes: ByteArray) = pointerDispatch.send(bytes)

    private companion object {
        const val HelloIntervalMs = 1000L
        /** Longest wait for a packet before the control loop looks after its other duties. */
        const val ReceiveTimeoutMs = 200
        /** Silence after which the control socket is replaced. */
        const val ReplyTimeoutMs = 10_000L
        const val ReopenRetryMs = 250L
        /** A host sample older than this does not describe the same moment. */
        const val HostSampleMaxAgeMs = 5_000L
        val Broadcast = InetSocketAddress("255.255.255.255", 47000)
    }
}
