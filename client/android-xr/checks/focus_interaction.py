#!/usr/bin/env python3
"""Focus pinch arbitration, window stacking, spacing and view-fit geometry without XR dependencies."""

from kotlin_harness import production, run_check, source_text


# The session effect must call the live accessor for visibility, gaze and input arbitration.
frame_loop = source_text("WorkspaceFrameLoop.kt")
assert "editingPalm = palm.palmEditing()," in frame_loop
for call in ("updateVisibility", "updateGaze"):
    arguments = frame_loop.split(f"palmInteraction.{call}(", 1)[1].split(
        "palmLayouts" if call == "updateVisibility" else "contentEyeRays", 1
    )[0]
    assert "palm.palmEditing()," in arguments
# `fixed` alone does not mean that a pane keeps its depth: popups and the drag preview are fixed too.
pane_panel = "".join(
    source_text(name)
    for name in (
        "WindowMagnifierPanel.kt",
        "PaneFit.kt",
        "PaneCanvas.kt",
        "PaneFrame.kt",
    )
)
for policy in ("keepsDepth(frame) -> frame", "keepsCanvas(target) -> canvas.keptScale"):
    assert policy in pane_panel
# A popup sheet keeps its depth, but its canvas was made for another one and has to follow.
assert (
    "keepsCanvas(frame: MagnifiedWindow) = request.sheet == null && keepsDepth(frame)"
    in pane_panel
)
assert "if (fit.keepsCanvas(requested)) canvas.keptScale" in pane_panel
# Only a magnifier can have a canvas that was made for another distance. All other panes that keep
# their depth are presented exactly as their canvas was made.
assert (
    "if (request.slot == null || canvas == null || !requested.spherical) 1f"
    in pane_panel
)
for shortcut in ("frame.fixed ->", "target.fixed ->", "if (requested.fixed)"):
    assert shortcut not in pane_panel
editor_accessor = next(
    line.strip()
    for line in source_text("WorkspaceRuntimeState.kt").splitlines()
    if line.strip().startswith("fun palmEditing()")
)

code = (
    "import kotlin.math.*\n"
    + production(
        "PaneKeys.kt",
        "MonitorMesh.kt",
        "MeshBlocks.kt",
        "InteractionPatches.kt",
        "MonitorRayHit.kt",
        "ViewProjection.kt",
        "ViewerGeometry.kt",
        "SurfaceHit.kt",
        "PointerControl.kt",
        "PinchPolicy.kt",
        "ViewGestureSettings.kt",
        "ViewGestures.kt",
        "GazeCheck.kt",
        "MouseGestures.kt",
        "PinchFrameBuffer.kt",
        "FocusRect.kt",
        "FocusInteraction.kt",
        "WorkspaceInputGate.kt",
        "WorkspaceModel.kt",
        "DeskLayout.kt",
        "WorkspacePlacement.kt",
        "ViewLayers.kt",
        "OriginTransforms.kt",
        "LayoutRecords.kt",
        "WorkspaceInfo.kt",
        "WindowMagnification.kt",
        "FocusedWindow.kt",
        "MagnifiedWindow.kt",
        "MagnifierGeometry.kt",
        "PaneClearance.kt",
        "PaneHitMapping.kt",
        "SavedPanePlacement.kt",
        "CompanionPaneGeometry.kt",
        "MagnifierDrag.kt",
        "LayoutOrigin.kt",
        "LayoutAdjustment.kt",
        "SupportSeats.kt",
        "LayoutPacking.kt",
        "LayoutProjection.kt",
        "LayoutGuideInk.kt",
        "WindowInteraction.kt",
        "WindowGrabController.kt",
        "WindowDragRay.kt",
        "WindowToolbarState.kt",
        "SnapCell.kt",
        "ToolbarStrip.kt",
        "WindowMenuLayout.kt",
        "CursorTopology.kt",
        "CursorProjection.kt",
        "WorkspaceCursorMap.kt",
        "WorkspaceChart.kt",
        "CursorMarker.kt",
        "VideoGeometry.kt",
        "MagnifierContacts.kt",
        "BoundedHistory.kt",
        "RenderPolicy.kt",
        "WindowCaptureRetry.kt",
        "WindowCaptureFormat.kt",
        "PoseMath.kt",
        "VectorMath.kt",
        "SubmittedDesktop.kt",
        "DesktopSurfaceInteraction.kt",
        "WorkspaceFocusFraming.kt",
        "SubmittedSurfaces.kt",
        "ScreenPresentation.kt",
        "NativePaneReuse.kt",
        "RetainedPaneAperture.kt",
        "CompanionPanePlacement.kt",
        "HandMouseAim.kt",
        "ClickPause.kt",
        "HandRays.kt",
        "MagnifierPointerRouting.kt",
        "ShellPanelPlacement.kt",
        "SupportResetInputs.kt",
        "ToolbarAnchor.kt",
        "FocusOverlay.kt",
        "DesktopTypingOverlay.kt",
        "VideoAim.kt",
        "WorkspaceVideoOverlays.kt",
        "GrabGuide.kt",
        "WorkspaceAimRays.kt",
        "MouseDragBeam.kt",
        "WorkspaceGestureDispatch.kt",
        "GestureFrameConversion.kt",
        "WorkspaceWindowSelection.kt",
        "ToolbarHover.kt",
        "ToolbarCommands.kt",
        "GazeStabilizer.kt",
        "WorkspacePointerRouting.kt",
    )
    + """
/** The snap grid and tooltip open around the toolbar and scale with it. */
internal fun checkToolbarPanels() {
    val strip = toolbarStrip(Pose(floatArrayOf(0f, 0f, -1f)), .05f, true)
    fun local(other: ToolbarStrip) = viewerInMonitor(other.pose.position, strip.pose.position, strip.pose.rotation)
    val grid = strip.snapGrid(true, null, null, { null }, { emptyList() }, 1f)
    check(abs(local(grid)[1] + (strip.height + grid.height) * .5f) < 1e-5f) { "grid leaves a gap below the toolbar" }
    check(grid.cell == strip.cell && grid.width > 0f)
    // In front of a near desktop the whole grid shrinks, so its buttons keep their share of it.
    val near = strip.snapGrid(true, Pose(), .5f, { null }, { emptyList() }, 1f)
    check(near.cell < grid.cell && abs(near.width / near.cell - grid.width / grid.cell) < 1e-3f)
    val buttons = (0 until 7).map { local(strip.tooltip("Close window", it, true, 1f))[0] }
    check(buttons == buttons.sorted() && abs(buttons.first() + buttons.last()) < 1e-5f)
    check(local(strip.tooltip("Close window", 0, true, 1f))[2] > 0f) { "tooltip is behind the toolbar" }
}

/** The rectangle of a surface in the map that the layout commands and the mouse share. */
internal fun mapped(desk:MonitorPlacement,curved:Boolean,pose:Pose,width:Float,height:Float,screen:MonitorPlacement?=null,seat:FloatArray=FloatArray(3)):FocusRect=
    layoutMap(seat,Pose(),desk,curved)!!.bounds(pose,width,height,screen)!!

/** The published map: exact screens, panes where they are seen, and nothing that follows the eyes. */
internal fun checkCursorMap() {
    val desk=Pose(floatArrayOf(0f,0f,-1.2f))
    val presentation=ScreenPresentation(floatArrayOf(0f,0f,.5f,1f,.5f,.25f,1f,1f),.04f,FocusRect(-1000f,0f,1000f,800f))
    val file=WorkspaceFile(layoutOrigin=desk,cursorRemap=true)
    val seat=file.workspaceSeat(1f)!!
    check(distance(seat.position,FloatArray(3))<.0001f)
    for(curved in listOf(false,true)){
        fun desktop(focus:FloatArray)=SubmittedDesktop(desk,1.6f,.9f,
            if(curved)MonitorMesh(1.6f,.9f,floatArrayOf(0f,0f,1.2f),columns=32,rows=20,focus=focus)else null,presentation)
        val surfaces=SubmittedSurfaces()
        val source=FocusRect(10f,20f,210f,170f)
        fun pane(key:String,x:Float,y:Float){
            val shown=MagnifiedWindow(7,Pose(floatArrayOf(x,y,-.8f)),.3f,.225f,200,150,spherical=curved,
                mesh=if(curved)MonitorMesh(.3f,.225f,floatArrayOf(-x,-y,.8f),columns=32,rows=20,focus=FloatArray(2))else null)
            surfaces.update(key,SubmittedPane(key,7L,null,1,shown,source),true)
        }
        pane("shell:7",.2f,.05f);pane("menu:8:mag",.2f,.05f);pane("reference",.2f,.05f);pane("far",1.5f,0f)
        fun map(focus:FloatArray=FloatArray(2),workspace:WorkspaceFile=file)=
            workspaceCursorMap(workspace,desktop(focus),1f,surfaces){key,_->key!="hidden"}
        val map=map()
        val screens=map.patches.filter{!it.front}
        check(screens.map{it.viewBounds}==screens.map{it.source} && screens.size==2)
        check(screens[0].viewBounds.right==screens[1].viewBounds.left)
        val inside=map.patches.filter{it.front && it.key!="far"}
        check(inside.size==3 && inside.all{it.points==inside[0].points})
        check(inside.single{it.key=="reference"}.source==presentation.sourceBounds)
        check(inside.filter{it.key!="reference"}.all{it.source==source})
        // The middle of a pane lies on the pixel that is seen behind it.
        val patch=inside[0].viewBounds
        val angleX=.2f/.8f;val angleY=.05f/.8f
        val flat=if(!curved)floatArrayOf(angleX*1.2f,angleY*1.2f) else sphericalFlatPoint(
            desktopSphericalMesh(1.6f,.9f,floatArrayOf(0f,0f,1.2f),FloatArray(3),0f),floatArrayOf(.2f,.05f,-.8f))!!
        val behind=presentation.desktopPoint(flat[0]/1.6f+.5f,.5f-flat[1]/.9f)!!
        check(abs(patch.centerU-(-1000f+behind.first*2000f))<12f && abs(patch.centerV-behind.second*800f)<8f){"$patch $behind"}
        check(map.patches.single{it.key=="far"}.viewBounds.left>1000f)
        check(map.patches.all{it.points[0].second==it.points[1].second && it.points[0].first==it.points[3].first})
        check(map(floatArrayOf(.7f,.3f))==map){"the map follows the gaze"}
        check(map(workspace=file.copy(cursorMapReference=Pose(floatArrayOf(.4f,0f,0f),floatArrayOf(0f,0f,.70710677f,.70710677f))))==map)
        check(map(workspace=file.copy(unfocusedDesktop=MonitorPlacement("m","d",desk,.8f,.45f,0f,2000,800,60))).scale==(.5f to .5f))
        check(map.wires().any{it.back=="desktop"} && map.debugSegments().size==map.patches.size*20)
    }
    check(workspaceCursorMap(file,SubmittedDesktop(desk,1.6f,.9f,null,null),1f,SubmittedSurfaces()){_,_->true}.patches.isEmpty())
}

/** Overlap marks follow the shapes that are seen, not the rectangles around them. */
internal fun checkOverlapMarks() {
    val low=cursorPatch("low",FocusRect(0f,0f,100f,100f),FocusRect(0f,0f,100f,100f),1f,true)
    fun front(bounds:FocusRect,outline:List<Pair<Float,Float>>?=null)=
        CursorTopology(listOf(low,cursorPatch("top",bounds,FocusRect(0f,0f,10f,10f),.5f,true,outline))).wires()
    check(front(FocusRect(50f,50f,150f,150f)).size==4)
    check(front(FocusRect(40f,40f,60f,60f)).size==4 && front(FocusRect(-10f,40f,110f,60f)).size==4)
    check(front(FocusRect(100f,0f,200f,100f)).isEmpty() && front(FocusRect(99.5f,0f,200f,100f)).isEmpty())
    // A tilted pane whose rectangle reaches over the corner that it does not touch.
    check(front(FocusRect(80f,80f,180f,180f),listOf(130f to 80f,180f to 130f,130f to 180f,80f to 130f)).isEmpty())
}

/** Only panes that the wearer places keep their depth. Transient panes must clear other surfaces. */
internal fun checkAuthoredPaneDepth() {
    val below = setOf("reference", "fixed-1", "shell:7")
    check(keepsAuthoredPaneDepth(true, null, emptySet()))
    // Shell popups and the drag preview are also fixed.
    check(!keepsAuthoredPaneDepth(true, null, below))
    check(!keepsAuthoredPaneDepth(true, "reference", emptySet()))
    check(!keepsAuthoredPaneDepth(false, null, emptySet()))
}

/** A fitted transient pane is shown at its fitted size and clears the owner in every frame. */
internal fun checkForegroundPaneScale() {
    val eye = Pose()
    for (curved in listOf(false, true)) {
        fun pane(id: Long, x: Float, y: Float, z: Float, w: Float, h: Float) =
            MagnifiedWindow(id, Pose(floatArrayOf(x, y, -z)), w, h, 1000, (1000 * h / w).toInt(),
                spherical = curved, fixed = true,
                mesh = if (curved) MonitorMesh(w, h, floatArrayOf(-x, -y, z)) else null)
        // The owner's canvas covers the whole popup and is nearer.
        val owner = pane(1, 0f, 0f, 1.2f, 2.4f, 2.4f)
        val native = pane(2, .1f, .05f, 1.6f, .5f, .4f)
        val near = minOf(
            paneFrontRadius(owner, eye),
            owner.mesh?.canvasNearDistance(viewerInMonitor(eye.position, owner.pose.position, owner.pose.rotation))
                ?: Float.MAX_VALUE,
        )
        val presented = foregroundMagnifierPopup(owner, native, eye, 2f)
        check(presented.width < native.width * .9f) { "The case must need a fit" }
        val sphere = native.mesh
        run {
            val scale = if (sphere == null) flatPaneScale(presented, native)
                else retainedPaneDepthScale(presented.pose, eye, sphere)
            val canvas = retainedPaneCanvasFrame(presented, scale)
            // Native pixels, submitted geometry and the fit agree on one size.
            check(abs(native.width * scale - presented.width) < .002f)
            check(abs(canvas.width * scale - presented.width) < .0001f)
            check(abs(canvas.width - native.width) < .004f)
            val front = if (sphere == null) distance(presented.pose.position, eye.position)
                else sphere.uniformlyScaled(scale).geometryRadius
            check(front < near) { "curved=$curved front=$front owner=$near" }
        }
        // The angular size does not change.
        check(abs(presented.width / distance(presented.pose.position, eye.position) -
            native.width / distance(native.pose.position, eye.position)) < .001f)
    }
    // An unusable canvas width leaves the pane at its native scale.
    val empty = MagnifiedWindow(3, Pose(), 0f, .2f, 10, 10)
    check(flatPaneScale(empty, empty) == 1f)
}

internal fun checkPalmEditorTransitions() {
    var palmEdit by mutableStateOf<Any?>(null)
    """
    + editor_accessor
    + """
    // Keep the same tick callback across editor transitions, as LaunchedEffect(session) does.
    val tick = { panelVisible: Boolean ->
        WorkspaceInputGate(
            false,false,false,false,panelVisible,palmEditing(),
            false,false,false,false,false,false,false
        )
    }
    fun checkBlocked(gate: WorkspaceInputGate) {
        check(gate.windowGrabBlocked)
        check(gate.mouseBlocked(false,false,false))
        check(gate.mouseBlocked(true,true,false))
    }
    fun checkAvailable(gate: WorkspaceInputGate) {
        check(!gate.windowGrabBlocked)
        check(!gate.mouseBlocked(false,false,false))
        check(!gate.mouseBlocked(true,true,false))
    }
    checkAvailable(tick(false))
    palmEdit = Any()
    checkBlocked(tick(true))
    // The editor remains active when the palm turns away or the panel is temporarily missing.
    checkBlocked(tick(false))
    palmEdit = null
    checkAvailable(tick(false))
    palmEdit = Any()
    checkBlocked(tick(false))
    palmEdit = null
    checkAvailable(tick(false))
}
"""
    + r"""
internal object Log { fun i(tag:String,message:String) {}; fun w(tag:String,message:String,error:Throwable?) {} }
internal class GrabTracking { var nowMs=0L;var unitsPerMeter=1f;var pointerHeld=false }
internal class DeskConnection {
 val events=mutableListOf<String>()
 val focusBusy=TestValue(false)
 val thermalPaused=TestValue(false)
 val reloading=TestValue(false)
 val windowCaptures=TestCaptures()
 fun requestGazeFocus(id:Long){events.add("focus:$id")}
 fun cancelGazeFocus(){events.add("focus:cancel")}
 var mappingAvailable=true
 fun desktopPoint(monitor:Int,u:Float,v:Float)=if(mappingAvailable)u to v else null
 fun releasePointer(){events.add("release")}
 fun movePointer(monitor:Int,u:Float,v:Float,dragging:Boolean,spaceKey:String){events.add("move:$dragging:$spaceKey")}
 fun clickPointer(monitor:Int,u:Float,v:Float,button:Int,targetWindowId:Long?=null,captureOwnerId:Long?=null){events.add(if(targetWindowId==null)"click:$button" else "click:$button:$targetWindowId:$captureOwnerId")}
 fun touchpad(fingers:Int,x:Float,y:Float){events.add("scroll:$fingers")}
 fun windowAction(id:Long,action:String,move:WindowMove?=null){events.add("window:$action")}
}
internal class TestCaptures { fun owner(id:Long)=id }
internal data class TestValue<T>(var value:T) {
 operator fun getValue(owner:Any?,property:kotlin.reflect.KProperty<*>)=value
 operator fun setValue(owner:Any?,property:kotlin.reflect.KProperty<*>,next:T){value=next}
}
internal fun <T> mutableStateOf(value:T)=TestValue(value)
internal fun checkFrameFailureRelease() {
 val connection=DeskConnection()
 val tracking=GrabTracking()
 val mouse=MouseGestures()
 val focus=FocusGestures()
 val dispatch=WorkspaceGestureDispatch(connection,WindowGrabController{PinchThresholds.Default},
    WindowDragRay(),focus,mouse,HandMouseAim(),ViewGestures())
 val buffer=PinchFrameBuffer()
 val file=WorkspaceFile(handMouse=true)
 val target=PointerTarget(0,.5f,.5f,FloatArray(3))
 val gate=WorkspaceInputGate(false,false,false,false,false,false,false,false,false,false,false,false,false)
 val open=mapOf("LEFT" to FingerPinch(.05f,.05f))
 val closed=mapOf("LEFT" to FingerPinch(.001f,.05f))
 fun tick(at:Long,samples:Map<String,FingerPinch>) {
    buffer.push(at,samples)
    tracking.nowMs=at
    dispatch.dispatch(buffer,tracking,{file},{Pose()},gate,samples,MouseAimResult(target),
       mouse.engaged,null,emptyMap(),emptyMap(),emptyMap(),emptyMap(),null,null,null,{},{},{},{true},{false},{})
 }
 fun press(at:Long) {
    tick(at,open);tick(at+20,closed);tick(at+400,closed)
    check(mouse.engaged && tracking.pointerHeld && connection.events.contains("move:true:desktop"))
    connection.events.clear()
 }
 press(100)
 connection.mappingAvailable=false
 // A failed conversion rejects the frame, cancels its recognizers and releases at the
 // last queued host point even though the current desktop cannot be mapped.
 var skipped=0
 fun skip(){skipped++;dispatch.releaseHeldInput(510,tracking)}
 check(recoverGestureFrame(::skip){frameConversion<Int>{throw IllegalStateException("detached")}}==null)
 check(skipped==1 && !mouse.engaged && !tracking.pointerHeld && connection.events==listOf("release"))
 connection.events.clear()
 connection.mappingAvailable=true
 tick(520,closed);tick(540,open)
 check(connection.events.none{it.startsWith("click:") || it.startsWith("move:true")})
 connection.events.clear()
 press(600)
 connection.mappingAvailable=false
 tick(1020,open)
 check(connection.events.contains("release") && !tracking.pointerHeld)
 connection.mappingAvailable=true
 connection.events.clear()
 press(1100)
 dispatch.releaseHeldInput(1510,tracking)
 check(connection.events.contains("move:false:desktop") && !tracking.pointerHeld)
 check(recoverGestureFrame(::skip){frameConversion{42}}==42 && skipped==1)
 val cancellation=java.util.concurrent.CancellationException("cancel")
 check(runCatching{recoverGestureFrame(::skip){frameConversion<Int>{throw cancellation}}}
    .exceptionOrNull()===cancellation && skipped==1)
 check(runCatching{trackingResult<Int>{throw cancellation}}.exceptionOrNull()===cancellation)
 val unrelated=IllegalArgumentException("unrelated")
 check(runCatching{recoverGestureFrame(::skip){throw unrelated}}.exceptionOrNull()===unrelated)
 connection.events.clear()
 tick(1600,open)
 tick(1620,mapOf("LEFT" to FingerPinch(.05f,.001f,FloatArray(3))))
 tick(1640,mapOf("LEFT" to FingerPinch(.05f,.001f,floatArrayOf(.025f,.015f,0f))))
 check(connection.events.contains("scroll:2") && tracking.pointerHeld)
 connection.events.clear()
 connection.mappingAvailable=false
 dispatch.releaseHeldInput(1650,tracking)
 check(connection.events.contains("scroll:0") && !mouse.engaged && !tracking.pointerHeld)
 check(connection.events.none{it.startsWith("click:")})
}
internal fun checkDragContinuity() {
 val aim=HandMouseAim()
 val surface=MouseAimSurface(Pose(floatArrayOf(0f,0f,-1f)),1f,1f,null)
 val start=PointerTarget(0,.5f,.5f,FloatArray(3))
 val rays=HandRays()
 var native=start
 /** Report a ray from the head to the image point [u], [v]. */
 fun aimAt(u:Float,v:Float,now:Long,press:Boolean=false)=
    rays.update("LEFT",FloatArray(3) to floatArrayOf(u-.5f,.5f-v,-1f),press,now)
 fun sample(now:Long,held:PointerTarget?)=aim.resolve(true,held!=null,PointerMode.HAND,held,
    mapOf("LEFT" to native),now,{rays.fresh(it,now)},{surface},
    {_,target->transformPoint(surface.pose,pointerSurfacePoint(target,1f,1f,null))},{_,_->now},{_,_,_->null})
 /** Hold the ray still for some frames, so that no step limit is left. */
 fun settle(from:Long,u:Float,v:Float):PointerTarget {
    var last:PointerTarget?=null
    for(t in from..from+1000 step 10){aimAt(u,v,t);last=sample(t,start).target}
    return last!!
 }
 check(sample(0,null).target===start)
 // The closing fingers move the ray. Until the system reports the pinch the pressed point stays.
 aimAt(.53f,.5f,10)
 check(sample(10,start).run{path=="press" && target?.u==.5f})
 aimAt(.54f,.5f,40,press=true)
 check(sample(40,start).run{path=="ray" && target?.u==.5f})
 aimAt(.60f,.5f,60)
 val moved=sample(60,start).target!!
 check(moved.u>.5f && moved.u<=.55001f)
 check(abs(settle(70,.60f,.45f).u-.56f)<.0001f)
 // Past an edge only that axis stops. The other one goes on, and the way back starts at once.
 val edge=settle(1100,1.6f,.7f)
 check(edge.u==1f && abs(edge.v-.7f)<.0001f)
 check(abs(settle(2200,1.0f,.7f).u-.96f)<.0001f)
 // Without a recent ray the last point stays. The drag then catches up in limited steps.
 check(sample(3300,start).target==null)
 aimAt(.2f,.7f,3310)
 val back=sample(3310,start).target!!
 check(back.u<.96f && .96f-back.u<=.05001f)
 aim.releaseDrag(3320,back)
 native=start.copy(u=.1f)
 check(sample(3330,null).target===back)
 val first=sample(3340,null)
 check(first.path=="release" && first.target!!.u<back.u && back.u-first.target.u<=.02501f)
 for(t in 3350L..4400L step 10L)sample(t,null)
 check(sample(4410,null).target===native)
 // A pinch that the system never reports still drags, after the wait.
 aimAt(.5f,.5f,5000);sample(5000,start.copy())
 val late=start.copy()
 aimAt(.5f,.5f,6000);check(sample(6000,late).path=="press")
 aimAt(.5f,.5f,6120);check(sample(6120,late).path=="ray")

 // After a click the point rests however far the hand wanders, and a second pinch holds it.
 fun hover(now:Long,u:Float):MouseAimResult {
    aimAt(u,.5f,now);native=start.copy(u=u);return sample(now,null)
 }
 fun click(now:Long):PointerTarget {
    hover(now-1000,.5f);for(t in now-990 until now step 10)hover(t,.5f)
    return start.copy().also{aim.pauseAfterClick(now,it)}
 }
 val clicked=click(8000)
 check(hover(8010,.53f).run{path=="pause" && target===clicked} && hover(8390,.2f).target===clicked)
 aimAt(.52f,.5f,8395,press=true);check(sample(8395,clicked).target===clicked)
 for((at,u) in listOf(8500L to .9f,8780L to .55f,8900L to .58f)) {
    aimAt(u,.5f,at);check(sample(at,clicked).run{path=="pause" && target===clicked})
 }
 // Held for longer, a clear movement drags, without the distance moved until then.
 aimAt(.60f,.5f,8920);check(sample(8920,clicked).run{path=="ray" && target!!.u==.5f})
 aimAt(.61f,.5f,8940);check(abs(sample(8940,clicked).target!!.u-.51f)<.0001f)
 // The rest ends with time. Then the point glides on, or goes to another surface at once.
 click(10000)
 check(hover(10400,.53f).path=="pause" && hover(10410,.53f).run{path=="release" && target!!.u in .5f.. .53f})
 for(t in 10420L..10600L step 10L)hover(t,.53f)
 check(hover(10610,.53f).target!!.u==.53f)
 val besideEdge=click(14000)
 native=start.copy(spaceKey="magnifier");check(sample(14010,null).target===besideEdge)
 check(sample(14410,null).target===native)

 val reference=WindowDragRay()
 val desktop=MonitorPlacement("d","desktop",Pose(floatArrayOf(0f,0f,-2f)),4f,4f,0f,1000,1000,30)
 val hand=HandAimPose(floatArrayOf(0f,0f,-.5f),floatArrayOf(0f,0f,0f,1f))
 val initial=PointerTarget(0,.5f,.5f,FloatArray(3),"reference")
 reference.begin("LEFT",hand,initial,desktop,null,Pose(),DesktopWindow(42,250,250,500,500),
    intArrayOf(0,0,1000,1000),1f)
 reference.point(mapOf("LEFT" to hand),0)
 val displaced=mapOf("LEFT" to hand.copy(position=floatArrayOf(.3f,0f,-.5f)))
 val held=reference.point(displaced,10)!!.second
 check(abs(held.u-.5f)<=.026f)
 reference.acceptContact(held)
 reference.point(mapOf("LEFT" to hand.copy(position=floatArrayOf(-.3f,0f,-.5f))),20)
 reference.finish(20)
 check(reference.releasePoint(mapOf("LEFT" to initial.copy(u=.1f)),20)?.second?.u==held.u)
 val restored=reference.releasePoint(mapOf("LEFT" to initial.copy(u=.1f)),30)!!.second
 check(restored.u<held.u && held.u-restored.u<=.02501f)
 reference.clear()
 check(reference.releasePoint(mapOf("LEFT" to initial),40)==null)

 for(curved in listOf(false,true)) {
    val pane=MagnifiedWindow(7L,Pose(floatArrayOf(0f,0f,-1f)),1f,1f,100,100,
        curved,if(curved)MonitorMesh(1f,1f,floatArrayOf(0f,0f,1f),8,8) else null)
    val paneSurface=MouseAimSurface(pane.pose,pane.width,pane.height,pane.mesh,pane)
    fun target(uv:Pair<Float,Float>)=PointerTarget(0,.2f+uv.first*.4f,.3f+uv.second*.2f,
        FloatArray(3),"magnifier",sourcePoint=(.2f+uv.first*.4f to .3f+uv.second*.2f),paneUv=uv)
    val paneAim=HandMouseAim()
    val initialTarget=target(.5f to .5f)
    var hover=initialTarget
    val paneRays=HandRays()
    fun paneSample(now:Long,held:PointerTarget?)=paneAim.resolve(true,held!=null,PointerMode.HAND,held,
        mapOf("LEFT" to hover),now,{paneRays.fresh(it,now)},
        {paneSurface},{_,pt->pt.paneUv!!.let{magnifierCursorPoint(pane,it.first,it.second)}},
        {_,_->now},{uv,_,_->target(uv)})
    paneSample(0,null)
    var dragged:PointerTarget?=null
    for(t in 10L..900L step 10L) {
        val at=if(t<50)floatArrayOf(0f,0f,0f) else floatArrayOf(.2f,-2f,0f)
        val point=if(at[1]<-.5f)floatArrayOf(at[0],at[1],-1f) else magnifierCursorPoint(pane,.5f,.5f)
        paneRays.update("LEFT",FloatArray(3) to point,t==10L,t)
        dragged=paneSample(t,initialTarget).target ?: dragged
    }
    check(dragged!!.paneUv!!.let{it.first>.5f && it.first<1f && it.second==1f})
    paneSample(1000,null);paneAim.releaseDrag(1000);hover=initialTarget
    paneSample(1010,null);paneSample(1020,initialTarget)
    paneAim.releaseDrag(1030,initialTarget)
    hover=target(.9f to .2f)
    check(paneSample(1040,null).target===initialTarget)
    val handoff=paneSample(1050,null)
    val uv=handoff.target!!.paneUv!!
    check(hypot(uv.first-.5f,uv.second-.5f)<=.02501f)
    check(handoff.target.sourcePoint==target(uv).sourcePoint)
    check(distance(handoff.contact!!,magnifierCursorPoint(pane,uv.first,uv.second))<.00001f)
 }
}
internal fun checkRayBeyondEdges() {
 val pose=Pose(floatArrayOf(.1f,-.2f,-1f))
 fun ray(x:Float,y:Float)=FloatArray(3) to floatArrayOf(x,y,-1f)
 check(distance(surfaceRayFlat(ray(1.1f,-.4f),pose,1f,1f,null)!!,floatArrayOf(1f,-.2f,0f))<.0001f)
 check(surfaceRayFlat(FloatArray(3) to floatArrayOf(0f,0f,1f),pose,1f,1f,null)==null)
 // Follow a ray from the centre over each edge. The flat point has no jump and never turns back.
 for(focus in listOf(null,floatArrayOf(.3f,.1f))) {
    val mesh=MonitorMesh(1.2f,.8f,floatArrayOf(0f,0f,1f),16,12,focus=focus)
    for((x,y) in listOf(1f to 0f,-1f to 0f,0f to 1f,.7f to -.7f)) {
        var last:FloatArray?=null
        var outside=0
        for(step in 0..240) {
            val reach=step*.01f
            val at=surfaceRayFlat(FloatArray(3) to floatArrayOf(x*reach,y*reach,-1f),
                Pose(floatArrayOf(0f,0f,-1f)),1.2f,.8f,mesh)!!
            last?.let{check(distance(at,it)<.025f){"focus=${focus?.toList()} $x,$y at $reach: ${distance(at,it)}"}}
            if(abs(at[0])>.6f || abs(at[1])>.4f)outside++
            if(outside>0 && last!=null)check((at[0]-last[0])*x+(at[1]-last[1])*y>0f)
            last=at
        }
        check(outside>50)
    }
 }
}
internal fun checkPopupSettling() {
 val settling=ShellPopupSettling()
 val panel=DesktopWindow(1,0,0,1000,40,panel=true)
 val tooltip=DesktopWindow(2,0,50,100,40)
 val calendar=DesktopWindow(3,0,50,400,400)
 fun at(now:Long,vararg rows:DesktopWindow)=settling.settled(rows.toList(),now).map{it.id}
 check(at(0,panel)==listOf(1L) && settling.remaining(0)==null)
 check(at(10,panel,tooltip)==listOf(1L) && settling.remaining(10)==200L)
 check(at(210,panel,tooltip)==listOf(1L,2L) && settling.remaining(210)==null)
 // The calendar replaces the tooltip. One that comes back for a moment starts over.
 check(at(220,panel,calendar)==listOf(1L) && at(300,panel,calendar,tooltip)==listOf(1L))
 check(at(420,panel,calendar,tooltip)==listOf(1L,3L) && settling.remaining(420)==80L)
}
/** One chain of popups goes on the sheet. Its submenus get panes only if the capture never has them. */
internal fun checkSheetChain() {
 val panel=DesktopWindow(1,0,0,1000,40,panel=true)
 val menu=DesktopWindow(30,0,50,300,400,transientFor=1); val sub=DesktopWindow(20,300,90,200,200,transientFor=30)
 val deep=DesktopWindow(10,500,90,200,200,transientFor=20); val other=DesktopWindow(40,800,50,100,40)
 val rows=shellPaneRows(listOf(deep,sub,menu,other,panel))
 check(popupSheetRoot(null,rows)==30L && popupSheetRoot(40,rows)==40L && popupSheetRoot(20,rows)==30L)
 check(popupSheetRoot(30,listOf(panel,other))==40L && popupSheetRoot(30,listOf(panel))==null)
 check(popupDescendants(30,rows)==setOf(20L,10L) && popupDescendants(null,rows).isEmpty() && popupDescendants(40,rows).isEmpty())
 // A loop of names ends.
 check(popupDescendants(20,listOf(sub.copy(transientFor=10),deep))==setOf(10L))
 val settling=ShellPopupSettling(); val submenus=popupDescendants(30,rows)
 fun at(now:Long)=settling.settled(rows,now,submenus).map{it.id}.toSet()
 check(at(0)==setOf(1L) && settling.remaining(0)==200L)
 check(at(200)==setOf(1L,30L,40L) && settling.remaining(200)==1_300L)
 check(at(1_500)==setOf(1L,30L,20L,10L,40L) && settling.remaining(1_500)==null)
 // Several menus on one surface are published and withdrawn together.
 val registry=SubmittedSurfaces(); val owner=Any()
 fun pane(id:Long)=SubmittedPane("menu:$id",1,id,0,MagnifiedWindow(id,Pose(),1f,1f,10,10))
 registry.update(owner,listOf(pane(30),pane(20)))
 check(registry.visiblePanes().map{it.key}==listOf("menu:30","menu:20") && registry.pane("menu:20")!=null)
 registry.update(owner,listOf(pane(30))); check(registry.pane("menu:20")==null)
 registry.update(owner,emptyList()); check(registry.visiblePanes().isEmpty())
}
internal fun checkCoincidentChildren() {
 val older=DesktopWindow(10,100,120,640,480,transientFor=1,detached=true)
 val newer=older.copy(id=11)
 check(childPaneOrder(1,listOf(older,newer)).map{it.id}==listOf(11L))
 check(childPaneOrder(1,listOf(newer,older)).map{it.id}==listOf(10L))
 check(childPaneOrder(1,listOf(older,newer.copy(x=101))).size==2)
}
/** A window without an extent never reaches mesh construction, which rejects it. */
internal fun checkWindowsWithoutExtent() {
 val menu=DesktopWindow(10,100,120,640,480,transientFor=1)
 val child=menu.copy(id=11,width=200,transientFor=10)
 for(bad in listOf(menu.copy(width=0),menu.copy(height=0),menu.copy(width=-4),menu.copy(height=-1))){
  check(!bad.drawable)
  check(childPaneOrder(1,listOf(bad)).isEmpty())
  // Its child has no visible parent. An unrelated sibling stays.
  check(childPaneOrder(1,listOf(bad,child,menu.copy(id=12))).map{it.id}==listOf(12L))
  check(shellPaneRows(listOf(bad.copy(panel=true),menu.copy(id=12))).map{it.id}==listOf(12L))
 }
 check(childPaneOrder(1,listOf(menu,child)).map{it.id}==listOf(10L,11L))
 // Panels come first, then window ID.
 val rows=listOf(menu.copy(id=5),menu.copy(id=9,panel=true),menu.copy(id=3),menu.copy(id=7,panel=true))
 check(shellPaneRows(rows).map{it.id}==listOf(7L,9L,3L,5L))
}
/** Where [pane] shows the desktop pixel [x],[y], as a direction from the origin. */
private fun shownPixel(pane:MagnifiedWindow,source:DesktopWindow,x:Float,y:Float):FloatArray{
 val flat=floatArrayOf((x-source.x-source.width*.5f)*pane.width/source.width,-(y-source.y-source.height*.5f)*pane.height/source.height,0f)
 return normalize3(transformPoint(pane.pose,pane.mesh?.project(flat) ?: flat))
}
/**
 * A shell popup is where the desktop has it, seen from the menu it opened from. The pointer can go
 * from an entry straight into its submenu, at every level.
 */
internal fun checkNestedShellPopups() {
 val viewer=Pose(); val angles=floatArrayOf(.45f,.35f)
 val right=DesktopWindow(1,5072,0,48,1600,panel=true); val top=DesktopWindow(2,2560,0,2560,36,panel=true)
 // A context menu with two levels of submenus, which open to the left beside the right edge.
 val menu=DesktopWindow(30,4772,700,300,400,transientFor=1)
 val sub=DesktopWindow(20,4484,860,290,240,transientFor=30)
 val deep=DesktopWindow(10,4266,1010,220,158,transientFor=20)
 // Parents come first, although their IDs are higher. A loop of names ends.
 val rows=shellPaneRows(listOf(deep,sub,menu,top,right))
 check(rows.map{it.id}==listOf(1L,2L,30L,20L,10L)){"$rows"}
 check(shellPaneRows(listOf(sub.copy(transientFor=10),deep)).size==2)
 for(curved in listOf(false,true)) for(bar in listOf(right,top)) {
  val distance=ViewLayers.ShellDistanceM
  val seed=magnifiedWindow(bar.id,bar.width,bar.height,viewer,.5f,.45f,1f,curved,layerDistanceM=distance)
  val side=if(bar===right)floatArrayOf(.3f,0f,-distance) else floatArrayOf(0f,.2f,-distance)
  val panel=magnifierFrame(seed.copy(pose=Pose(side),requestedPosition=side,fixed=true),seed,viewer,1f,true)
  val chain=if(bar===right)listOf(menu,sub,deep) else listOf(
   DesktopWindow(30,3000,44,300,400,transientFor=2),DesktopWindow(20,3298,200,290,240,transientFor=30),DesktopWindow(10,3586,350,220,158,transientFor=20))
  val shown=mutableListOf(panel to bar)
  for((level,popup) in chain.withIndex()) {
   // The cursor is on the panel for the first one and in the parent menu later.
   val (parent,parentRow)=shown.last()
   val cursor=(parentRow.x+parentRow.width*.5f) to (popup.y+20f).coerceIn(parentRow.y.toFloat(),parentRow.y+parentRow.height-1f)
   val (id,from)=shellPopupAnchor(popup,shown,cursor)!!
   check(id==parentRow.id && from==cursor){"level=$level owner=$id from=$from cursor=$cursor"}
   val pane=shellPopupPane(parent,parentRow,popup,from,viewer,angles)
   check(pane.layerDistanceM<parent.layerDistanceM){"level=$level"}
   // The scale of a menu holds for its submenus.
   if(level>0)check(abs(pane.width/pane.layerDistanceM/popup.width-parent.width/parent.layerDistanceM/parentRow.width)<1e-6f){"scale at level $level: ${pane.width/pane.layerDistanceM/popup.width} ${parent.width/parent.layerDistanceM/parentRow.width}"}
   // The pixels at the shared edge are at the same place in both. A gap to the panel is closed.
   val left=popup.x+popup.width<=parentRow.x+parentRow.width/2
   val closed=if(bar===top && level==0)8f else 0f
   val edge=if(left)popup.x+popup.width.toFloat() else popup.x.toFloat()
   for(y in listOf(popup.y+1f,popup.y+popup.height*.5f)) {
    val own=shownPixel(pane,popup,edge,y); val onParent=shownPixel(parent,parentRow,edge,y-closed)
    check(distance(own,onParent)<.006f){"curved=$curved bar=${bar.id} level=$level y=$y: ${distance(own,onParent)}"}
   }
   // In front of its menu, also after both were fitted in front of the panel.
   val fitted=foregroundMagnifierPopup(listOf(panel),pane,viewer,ViewLayers.DesktopDistanceM)
   if(level>0){
    val parentFit=foregroundMagnifierPopup(listOf(panel),parent,viewer,ViewLayers.DesktopDistanceM)
    check(distance(fitted.pose.position,viewer.position)<distance(parentFit.pose.position,viewer.position)-.002f){"depth at level $level"}
   }
   shown.add(pane to popup)
  }
  // Without a name the panel is the owner, never another popup.
  check(shellPopupAnchor(chain.last().copy(transientFor=null),shown,null)!!.first==bar.id)
 }
 // A wide preview shrinks towards the task that it was opened from, which stays below it.
 val panel=magnifiedWindow(2,2560,36,viewer,.6f,.3f,1f,true,layerDistanceM=ViewLayers.ShellDistanceM)
 for(task in listOf(2700f,3400f,4900f)) {
  val wide=DesktopWindow(9,2570,36,2540,300,transientFor=2)
  val pane=shellPopupPane(panel,top,wide,task to 18f,viewer,floatArrayOf(.3f,.3f))
  check(pane.width/pane.layerDistanceM/wide.width<.9f*panel.width/panel.layerDistanceM/top.width){"not smaller: ${pane.width/pane.layerDistanceM} ${panel.width/panel.layerDistanceM}"}
  check(distance(shownPixel(pane,wide,task,36f),shownPixel(panel,top,task,36f))<.006f){"task $task: ${distance(shownPixel(pane,wide,task,36f),shownPixel(panel,top,task,36f))}"}
 }
}
/**
 * In the mouse map a popup and its submenu lie beside what they opened from, also when they were
 * brought far forward for a head that is not in the seat.
 */
internal fun checkForwardPopupsInCursorMap() {
 val desk=Pose(floatArrayOf(0f,0f,-1.2f)); val head=Pose(floatArrayOf(.04f,-.02f,-.06f))
 val screen=ScreenPresentation(sourceBounds=FocusRect(0f,0f,2000f,1000f))
 val file=WorkspaceFile(layoutOrigin=desk,cursorRemap=true)
 val bar=DesktopWindow(1,1000,0,1000,40,panel=true)
 val menu=DesktopWindow(2,1600,40,300,400,transientFor=1); val sub=DesktopWindow(3,1300,200,300,240,transientFor=2)
 fun bounds(window:DesktopWindow)=FocusRect(window.x.toFloat(),window.y.toFloat(),(window.x+window.width).toFloat(),(window.y+window.height).toFloat())
 for(curved in listOf(false,true)) {
  val center=floatArrayOf(.3f,.25f,-.9f)
  val seed=MagnifiedWindow(1,Pose(center),.6f,.024f,1000,40,curved,fixed=true,requestedPosition=center,layerDistanceM=.9f)
  val panel=magnifierFrame(seed,seed,head,1f,true)
  val near=magnifiedWindow(9,800,600,head,.5f,.4f,1f,curved,layerDistanceM=.35f)
  fun gaps(attach:Boolean):List<Float>{
   val surfaces=SubmittedSurfaces()
   surfaces.update(1,SubmittedPane("1",1L,null,1,panel,bounds(bar)),true)
   var parent=panel; var parentRow=bar
   for(popup in listOf(menu,sub)) {
    val placed=stickyMagnifier(parent,parentRow,popup,head,openedFrom=1750f to 20f)
    val shown=foregroundMagnifierPopup(listOf(near,panel),placed,head,null)
    check(distance(shown.pose.position,head.position)<.4f){"the popup was not brought forward"}
    val attached=paneAtAttachedDepth(shown,placed.pose.position,head)
    check(distance(attached.pose.position,placed.pose.position)<1e-4f && abs(attached.width-placed.width)<1e-4f)
    surfaces.update(popup.id,SubmittedPane("${popup.id}",popup.id,null,1,shown,bounds(popup),attached=attached.takeIf{attach}),true)
    parent=placed;parentRow=popup
   }
   val desktop=SubmittedDesktop(desk,1.6f,.8f,if(curved)MonitorMesh(1.6f,.8f,floatArrayOf(0f,0f,1.2f),columns=32,rows=20)else null,screen)
   val map=workspaceCursorMap(file,desktop,1f,surfaces){_,_->true}
   fun patch(window:DesktopWindow)=map.patches.single{it.key=="${window.id}"}.viewBounds
   val scale=(patch(bar).right-patch(bar).left)/bar.width
   // The menu hangs from the bar at its own pixels, and the submenu opens from the menu's left edge.
   return listOf(patch(menu).top-patch(bar).bottom,patch(menu).centerU-patch(bar).left-(menu.x+menu.width*.5f-bar.x)*scale,
    patch(sub).right-patch(menu).left,patch(sub).top-patch(menu).top-(sub.y-menu.y)*scale)
  }
  check(gaps(true).all{abs(it)<20f}){"curved=$curved: ${gaps(true)}"}
  check(gaps(false).take(2).any{abs(it)>50f}){"the check does not show the shift: ${gaps(false)}"}
 }
}
/** A menu on a sheet has each pixel where its window has it in the map, also far from the middle. */
internal fun checkContinuedMenuInCursorMap() {
 val desk=Pose(floatArrayOf(0f,0f,-1.2f))
 val screen=ScreenPresentation(sourceBounds=FocusRect(0f,0f,2000f,1000f))
 val desktop=SubmittedDesktop(desk,1.6f,.8f,MonitorMesh(1.6f,.8f,floatArrayOf(0f,0f,1.2f),columns=32,rows=20),screen)
 val center=floatArrayOf(.75f,-.55f,-.75f)
 val seed=MagnifiedWindow(1,Pose(center),.6f,.45f,800,600,true,fixed=true,requestedPosition=center,layerDistanceM=1.1f)
 val pane=magnifierFrame(seed,seed,Pose(),1f,true)
 val window=DesktopWindow(1,100,100,800,600); val menu=DesktopWindow(2,600,500,300,400,transientFor=1)
 fun bounds(w:DesktopWindow)=FocusRect(w.x.toFloat(),w.y.toFloat(),(w.x+w.width).toFloat(),(w.y+w.height).toFloat())
 val placed=stickyMagnifier(pane,window,menu,Pose())
 fun off(continues:String?):Float {
  val surfaces=SubmittedSurfaces()
  surfaces.update(1,SubmittedPane("m",1L,null,1,pane,bounds(window)),true)
  surfaces.update(2,SubmittedPane("menu:2:m",1L,2L,1,placed,bounds(menu),continues=continues),true)
  val map=workspaceCursorMap(WorkspaceFile(layoutOrigin=desk,cursorRemap=true),desktop,1f,surfaces){_,_->true}
  val parent=map.patches.single{it.key=="m"}.viewBounds; val child=map.patches.single{it.key=="menu:2:m"}.viewBounds
  val x=(parent.right-parent.left)/window.width; val y=(parent.bottom-parent.top)/window.height
  return listOf(child.left-parent.left-(menu.x-window.x)*x,child.top-parent.top-(menu.y-window.y)*y,
   child.right-parent.left-(menu.x+menu.width-window.x)*x,child.bottom-parent.top-(menu.y+menu.height-window.y)*y).maxOf{abs(it)}
 }
 check(off("m")<.05f){"the menu is off by ${off("m")}"}
 check(off(null)>3f){"the check does not show the shift: ${off(null)}"}
 // While the parent is not shown, the menu has its own place.
 check(off("gone")==off(null))
}
/** Saved placements, logs and submitted panes depend on the exact text of these keys. */
internal fun checkPaneKeys() {
 check(PaneKeys.Reference=="reference" && PaneKeys.DragPreview=="window-drag-preview")
 check(PaneKeys.menu(44,"shell:43")=="menu:44:shell:43")
 check(PaneKeys.system(43)=="system:43" && PaneKeys.shell(43)=="shell:43")
 check(PaneKeys.emptySlot("system:43",2)=="popup:system:43:2")
 check(PaneKeys.detached("menu:44:root")=="detached:menu:44:root")
 check(PaneKeys.window(7)=="window:7" && PaneKeys.window(null)=="window:null")
 check(PaneKeys.presented("system:43",43)=="shell:43" && PaneKeys.presented("system:43",null)=="shell:null")
 check(PaneKeys.submitted("detached:menu:44:root",44)=="menu:44:root")
 check(PaneKeys.menuChild("menu:44:shell:43")==44L && PaneKeys.menuChild("menu:x:root")==null)
 val magnifier="0b0e4f5c-menu:1"
 for(key in listOf("reference","window-drag-preview","shell:43","system:43","detached:menu:44:root",magnifier)){
  check(!PaneKeys.isMenu(key) && PaneKeys.menuChild(key)==null)
  check(PaneKeys.isShell(key)==(key=="shell:43") && PaneKeys.isSystem(key)==(key=="system:43"))
  if(!PaneKeys.isSystem(key))check(PaneKeys.presented(key,9)==key)
  if(!key.startsWith("detached:"))check(PaneKeys.submitted(key,43)==if(PaneKeys.isSystem(key))"shell:43" else key)
 }
}
/** A slot that changes windows releases the old window's contacts and leaves all others. */
internal fun checkReleasedContacts() {
 val contacts=MagnifierContacts()
 val uv=.5f to .5f
 contacts.update("system:1","LEFT",uv,1L,5L,floatArrayOf(0f,0f,-1f))
 contacts.update("system:2","RIGHT",uv,2L,5L)
 contacts.release("system:1")
 check(contacts.owner("LEFT")==null && contacts["LEFT"]==null && contacts.window("LEFT")==null)
 check(contacts.beamContact("LEFT")==null && contacts.contactTime("LEFT")==null)
 check(contacts.owner("RIGHT")=="system:2" && contacts.paneKey("RIGHT")=="shell:2")
 // The new window can already hold the pointer when the old one is released.
 contacts.update("system:1","LEFT",uv,1L);contacts.update("system:2","LEFT",uv,2L)
 contacts.release("system:1")
 check(contacts.owner("LEFT")=="system:2")
 contacts.release("system:2")
 check(contacts.isEmpty())
}
internal fun checkPartialCompanionStackDepth() {
 val viewer=Pose(floatArrayOf(0f,0f,0f))
 val lower=MagnifiedWindow(10,Pose(floatArrayOf(.25f,0f,-1f)),.6f,.4f,640,480)
 val upper=MagnifiedWindow(11,Pose(floatArrayOf(.30f,0f,-1.1f)),.6f,.4f,640,480,
     spherical=true,mesh=MonitorMesh(.6f,.4f,floatArrayOf(.30f,0f,1.1f),8,8))
 val upperOriginalRange=sqrt(.30f*.30f+1.1f*1.1f)
 val (placedLower,lowerRange)=companionStackPane(lower,viewer,null)
 val (placedUpper,upperRange)=companionStackPane(upper,viewer,lowerRange)
 check(upperRange<lowerRange-.0029f)
 check(abs(placedUpper.width/upperRange-upper.width/upperOriginalRange)<.00001f)
 check(abs(placedUpper.height/upperRange-upper.height/upperOriginalRange)<.00001f)
 check(placedUpper.mesh!=null &&
     abs(placedUpper.mesh!!.geometryRadius/upper.mesh!!.geometryRadius-upperRange/upperOriginalRange)<.00001f)
 check(abs(placedLower.width-lower.width)<.00001f)
}
internal fun checkNestedCompanionFitUsesRootDepth() {
 val viewer=Pose()
 val root=magnifiedWindow(70,1200,800,viewer,.7f,.5f,1f,false,layerDistanceM=ViewLayers.MagnifierDistanceM)
 val rootSubmission=SubmittedPane("root",70,null,1,root,
     FocusRect(0f,0f,1200f,800f))
 val firstPopup=DesktopWindow(71,1100,250,300,300,transientFor=70)
 val first=companionPanePlacement("root",rootSubmission,rootSubmission,firstPopup,0,viewer,
     floatArrayOf(.45f,.35f),null)!!.pane
 val firstSource=DesktopWindow(71,firstPopup.x,firstPopup.y,firstPopup.width,firstPopup.height)
 val firstSubmission=SubmittedPane("menu:71:root",70,71,1,first,
     FocusRect(firstPopup.x.toFloat(),firstPopup.y.toFloat(),(firstPopup.x+firstPopup.width).toFloat(),
         (firstPopup.y+firstPopup.height).toFloat()))
 val secondPopup=DesktopWindow(72,1380,260,260,180,transientFor=71)
 val seed=stickyMagnifier(first,firstSource,secondPopup,viewer)
 val parentFit=foregroundMagnifierPopup(first,seed,viewer,null)
 val rootFit=companionPanePlacement("root",rootSubmission,firstSubmission,secondPopup,0,viewer,
     floatArrayOf(.45f,.35f),null)!!.pane
 val parentRange=distance(parentFit.pose.position,viewer.position)
 val rootRange=distance(rootFit.pose.position,viewer.position)
 val seedRange=distance(seed.pose.position,viewer.position)
 check(rootRange>parentRange+.005f)
 check(abs(rootFit.width/rootRange-seed.width/seedRange)<.00001f)
 check(abs(rootFit.height/rootRange-seed.height/seedRange)<.00001f)
}
internal fun checkReferenceDragFeedback() {
 check(holdCursorMap(true,true,false))
 check(!holdCursorMap(true,true,true))
 check(!holdCursorMap(false,true,false))
 check(!holdCursorMap(true,false,false))
 val spaced=ScreenPresentation.from(listOf(100 to 100,100 to 100),listOf(0 to 0,100 to 0),.1f)
 val referenceContacts=mapOf("LEFT" to PointerTarget(0,.5f,.5f,FloatArray(3),"reference"))
 val referenceHover=mapOf("LEFT" to FocusHover(FocusTarget(FocusRect(.25f,.25f,.75f,.75f),"desktop",42L)))
 val dragged=DesktopWindow(77,10,20,30,40)
 val drop=WindowMove(77,100,0,50,100)
 val dragInk=referenceVideoAim(true,referenceContacts,referenceHover,spaced,dragged,drop)
 val expectedDragInk=focusOutlines(listOf(
     FocusTarget(FocusRect(.05f,.2f,.2f,.6f),"desktop",77L),
     FocusTarget(FocusRect(.5f,0f,.75f,1f),"desktop"),
 ),spaced)
 check(dragInk.segments.contentEquals(expectedDragInk.segments))
 check(dragInk.colors.contentEquals(expectedDragInk.colors))
 check(referenceVideoAim(true,referenceContacts,referenceHover,spaced,dragged,null).segments.size==16)
 check(referenceVideoAim(false,referenceContacts,referenceHover,spaced,dragged,drop).segments.isEmpty())
 val gapMapping=ScreenPresentation.from(listOf(100 to 100,100 to 100),listOf(0 to 0,120 to 0),.1f)
 val gapInk=referenceVideoAim(true,referenceContacts,referenceHover,gapMapping,
     dragged,WindowMove(77,90,20,40,40))
 check(gapInk.segments.size==48) // Source plus clipped destination on either side of the gap.
 val gapPieces=gapMapping.displayPixelPieces(FocusRect(90f,20f,130f,60f))
 check(gapPieces.size==2 && gapPieces[0].right<gapPieces[1].left)
 val source=DesktopWindow(77,100,100,200,200)
 val info=WorkspaceInfo(listOf(DesktopOutput("screen",1000,1000,0,0,false,true,3,emptyList())),0,emptyList(),8,1000000,60,"",false,windowFocus=true,windows=listOf(source))
 check(snapWindowDrop(source,10,10,.7f,.7f,info,3 to 2)==WindowMove(77,666,500,334,500))
 check(snapWindowDrop(source,10,10,.5f,.5f,info,0 to 0)==snapWindowMove(source,10,10,info))
 val drag=WindowGrabController{PinchThresholds.Default}
 fun step(at:Long,closed:Boolean,u:Float=.2f,v:Float=.2f)=drag.update(at,true,false,
     mapOf("LEFT" to FingerPinch(if(closed).001f else .1f,.1f)),
     mapOf("LEFT" to info.hover(u,v)!!),info,u to v)
 step(1190,false)
   step(1200,true)
   step(1210,true,.01f,.01f)
   val snapped=step(1320,true,.01f,.01f).preview!!
   check(snapped==WindowMove(77,0,0,500,500) && drag.preview==snapped)
   val fullMapping=ScreenPresentation.from(listOf(1000 to 1000),listOf(0 to 0),0f)
   val snapInk=referenceVideoAim(true,referenceContacts,referenceHover,fullMapping,drag.source,drag.preview)
   check(snapInk.segments.takeLast(16)==listOf(0f,0f,.5f,0f,.5f,0f,.5f,.5f,.5f,.5f,0f,.5f,0f,.5f,0f,0f))
   check(step(1330,false).move==snapped && drag.preview==null && drag.source==null)
}
internal fun checkReferenceDropBounds() {
 val left=DesktopOutput("left",1000,800,0,0,false,true,3,emptyList())
 val right=left.copy(name="right",x=1000)
 val window=DesktopWindow(5,100,100,400,300)
 fun move(x:Int,y:Int,screens:List<DesktopOutput>)=constrainWindowMove(WindowMove(5,x,y),window,screens)
 check(move(-40,700,listOf(left))==WindowMove(5,0,500))
 check(move(850,200,listOf(left,right))==WindowMove(5,850,200))
 val gap=right.copy(x=1200)
 check(move(900,200,listOf(left,gap))==WindowMove(5,600,200))
 check(move(1120,200,listOf(left,gap))==WindowMove(5,1200,200))
 val large=window.copy(width=3000,height=1000)
 val bounded=constrainWindowMove(WindowMove(5,-4000,-50),large,listOf(left,right))
 check(bounded.x == -2936 && bounded.y == 0)
}
/** Popups of different sizes share one canvas, and each looks as large as on a canvas of its own. */
fun checkShellPopupCanvas() {
  val units=.56f; val eye=Pose(); val radius=.84f
  fun popup(width:Float,height:Float,x:Float,range:Float):MagnifiedWindow {
    val ray=normalize3(floatArrayOf(x,-.1f,-1f))
    val pose=Pose(FloatArray(3){ray[it]*range},quaternionBetween(floatArrayOf(0f,0f,-1f),ray))
    val local=viewerInMonitor(eye.position,pose.position,pose.rotation)
    return MagnifiedWindow(5,pose,width,height,(width*1400).toInt(),(height*1400).toInt(),spherical=true,units=units,
        mesh=MonitorMesh(width,height,local,columns=32,rows=20))
  }
  // The angle between the middles of two opposite edges, seen by the wearer.
  fun span(pane:MagnifiedWindow,across:Boolean):Double {
    val edges=listOf(-.5f,.5f).map { side ->
      val flat=if(across) floatArrayOf(side*pane.width,0f,0f) else floatArrayOf(0f,side*pane.height,0f)
      normalize3(subtract(transformPoint(pane.pose,pane.mesh!!.project(flat)),eye.position))
    }
    return kotlin.math.acos((0..2).sumOf{(edges[0][it]*edges[1][it]).toDouble()}.coerceIn(-1.0,1.0))
  }
  val first=popup(.35f,.14f,.2f,radius)
  val extent=retainedPopupCanvasExtent(first.width,first.height,units,radius)
  check(abs(extent-.7f)<1e-5f)
  val canvas=first.copy(width=extent,height=extent,mesh=MonitorMesh(extent,extent,first.mesh!!.eye,columns=32,rows=20))
  // The sizes that one session needed five surfaces for, at the depth of different panels.
  for((width,height) in listOf(.35f to .14f,.54f to .24f,.06f to .04f,.09f to .07f,.67f to .18f)) for(range in listOf(.84f,.83f,.9f)) {
    val wanted=popup(width,height,-.3f,range)
    val scale=retainedPaneDepthScale(wanted.pose,eye,canvas.mesh!!)
    val (w,h)=companionApertureSize(wanted.width,wanted.height,scale)
    check(w<=canvas.width && h<=canvas.height){"$width x $height at $range needs a new canvas"}
    val opening=retainedPaneAperture(wanted,canvas,eye,true,scale)
    check(opening.width==w && opening.height==h)
    val frame=retainedPaneFrame(wanted,canvas,scale)
    val shown=frame.pane.copy(pose=aimRetainedPaneSphere(wanted.pose,frame.presentedSphere,eye))
    for(across in listOf(true,false)) check(abs(span(shown,across)-span(wanted,across))<.004){"$width x $height at $range: ${span(shown,across)} instead of ${span(wanted,across)}"}
    check(distance(normalize3(shown.pose.position),normalize3(wanted.pose.position))<1e-4f)
    check(abs(distance(shown.pose.position,eye.position)-range)<.002f)
  }
  // A canvas stops growing before it would show its content smaller, but holds the popup itself.
  val safe=UnfocusedCanvasAngularSpan*radius/kotlin.math.sqrt(2f)
  check(abs(retainedPopupCanvasExtent(.6f,.4f,units,radius)-.9f)<1e-5f && abs(retainedPopupCanvasExtent(1f,.45f,units,radius)-safe)<1e-5f){"$safe"}
  check(abs(retainedPopupCanvasExtent(1f,.45f,units,.4f)-(1f+.01f*units))<1e-6f)
  // It has at least as many pixels for the popup as the popup has.
  check(retainedCanvasPixels(1f,1.3f,1400)>=1400*1.3f-2 && retainedCanvasPixels(.35f,.7f,490)==1448)
  // Panels and popups never take each other's slot, and a window keeps its own.
  val panel=DesktopWindow(1,0,0,1000,40,panel=true); val menu=DesktopWindow(2,0,50,100,40); val tip=DesktopWindow(3,0,50,90,40)
  check(shellSlots(true,listOf(1L),listOf(panel))==listOf(ShellSlot(true,0,panel)))
  check(shellSlots(false,listOf(null,3L,2L),listOf(menu,tip))==listOf(ShellSlot(false,2,menu),ShellSlot(false,1,tip),ShellSlot(false,0,null)))
}
fun checkWindowCaptureAndCanvasScale() {
  check(RenderPolicy.WindowFps==30 && RenderPolicy.WindowDimension==WindowCaptureFormat.MaxDimension && RenderPolicy.WindowPixels==WindowCaptureFormat.MaxPixels)
  // Whole blocks around the window, so that no window is scaled. Same cases as in `atlas.rs`.
  check(WindowCaptureFormat.size(1280,800)==(1280 to 800) && WindowCaptureFormat.size(2560,1600)==(2560 to 1600))
  check(WindowCaptureFormat.size(853,533)==(864 to 544) && WindowCaptureFormat.size(838,521)==(848 to 528))
  check(WindowCaptureFormat.size(623,36)==(624 to 128))
  // The window has 1280 pixels of a magnifier's canvas, whatever its spare room, within the limits.
  check(retainedCanvasPixels(1.85f,3.7f,ResizablePanePixels)==2560 && retainedCanvasPixels(2f,3f,ResizablePanePixels)==1920)
  check(retainedCanvasPixels(1f,9f,ResizablePanePixels)==2560 && retainedCanvasPixels(1f,1f,ResizablePanePixels)==1448)
  check(retainedCanvasPixels(1f,3f,null)==1448 && retainedCanvasPixels(0f,3f,ResizablePanePixels)==1448)
  check(WindowCaptureFormat.compositorNeedsRebuild(854,534,1280,828) && !WindowCaptureFormat.compositorNeedsRebuild(1280,828,1280,828))
  val radius=2.73f
  val eye=floatArrayOf(0f,0f,radius)
  val smallCanvas=retainedResizablePaneCanvasExtent(2.225f,1.39f,.56f,radius)
  val largeCanvas=retainedResizablePaneCanvasExtent(9.43f,5.86f,.56f,radius)
  val smallMesh=MonitorMesh(smallCanvas,smallCanvas,eye,columns=8,rows=6)
  val largeMesh=MonitorMesh(largeCanvas,largeCanvas,eye,columns=8,rows=6)
  check(abs(smallMesh.radiansPerMeter-1f/radius)<.0001f && abs(largeMesh.radiansPerMeter-1f/radius)<.0001f)
  check(MonitorMesh(18.86f,18.86f,eye,columns=8,rows=6).radiansPerMeter<1f/radius)
  check(9.43f*largeMesh.radiansPerMeter>2.225f*smallMesh.radiansPerMeter*2f)
}
/** Which window is magnified: by gaze, by the focus of the host, and with following switched off. */
private fun checkWindowSelection(info:WorkspaceInfo) {
 val selectionConnection=DeskConnection()
 val windowSelection=WorkspaceWindowSelection(selectionConnection)
 val selectionInfo=info.copy(gazeFocus=true,windowMagnify=true)
 val selectionWorkspace=WorkspaceFile(gazeToFocus=true,magnifyWindow=true)
 val selectionHit=PointerTarget(0,.05f,.2f,FloatArray(3))
 val selectionPointer=PointerControl();val selectionHands=MagnifierContacts()
 var hostFocus:Long?=null;var selectionPins=emptyList<Long>();var selectionGaze:PointerTarget?=selectionHit
 fun selectAt(at:Long,toolbar:Boolean=false,layout:Boolean=false) {
    windowSelection.update(at,selectionWorkspace.copy(layoutMode=layout),selectionInfo.copy(activeWindow=hostFocus),selectionPins,emptyMap(),
       null,null,false,null,false,selectionGaze,selectionGaze,selectionPointer,selectionHands,emptyMap(),emptyMap(),
       pointerMode=PointerMode.GAZE,hasEyeRays=true,toolbarGaze=toolbar,toolbarEngaged=toolbar,
       windowGrabbing=false,mouseEngaged=false,typingLocked=false,hudReading=false,magnifierMoving=false,
       reliable=true,resumed=true,displaysOpen=false,palmOpen=false,monitorGrab=false,nativeManipulation=false)
 }
 for(at in 100L..700L step 100)selectAt(at)
 check(windowSelection.inPlaceWindow==42L && windowSelection.lastFixedWindow==42L && windowSelection.gazeDetailWindow==42L)
 check(selectionConnection.events.count{it=="window:raise"}==1 && "focus:42" in selectionConnection.events)
 windowSelection.magnifierReady=true
 selectAt(800,true)
 check(windowSelection.inPlaceWindow==42L && selectionConnection.events.last()=="focus:cancel")
 selectAt(900,layout=true)
 check(windowSelection.inPlaceWindow==42L && windowSelection.gazeDetailWindow==null)
 // The focus of the host moves the magnifier, without a raise and without asking for the focus.
 val raisesBefore=selectionConnection.events.count{it=="window:raise"}
 val focusBefore=selectionConnection.events.count{it=="focus:43"}
 hostFocus=43L;selectAt(1000,layout=true)
 check(windowSelection.inPlaceWindow==42L) // Arranging the desk waits with it.
 selectAt(1100)
 check(windowSelection.inPlaceWindow==43L && windowSelection.lastFixedWindow==43L)
 check(selectionConnection.events.count{it=="window:raise"}==raisesBefore)
 check(selectionConnection.events.count{it=="focus:43"}==focusBefore)
 // The gaze is still on 42, which the focus has overruled. It counts again after it was elsewhere.
 windowSelection.magnifierReady=true
 for(at in 1200L..4000L step 100)selectAt(at)
 check(windowSelection.inPlaceWindow==43L)
 selectionGaze=null;selectAt(4100);selectionGaze=selectionHit
 for(at in 4200L..4900L step 100)selectAt(at)
 check(windowSelection.inPlaceWindow==42L) // An unchanged focus does not take it back.
 // With gaze and aim switched off the focus still chooses.
 val plain=WorkspaceWindowSelection(selectionConnection)
 fun plainAt(at:Long,info:WorkspaceInfo,pins:List<Long> =emptyList(),follow:Boolean=true)=plain.update(at,
    WorkspaceFile(magnifyWindow=true,magnifyFocused=follow),info,pins,emptyMap(),null,null,false,null,false,null,null,selectionPointer,
    selectionHands,emptyMap(),emptyMap(),pointerMode=PointerMode.GAZE,hasEyeRays=true,toolbarGaze=false,
    toolbarEngaged=false,windowGrabbing=false,mouseEngaged=false,typingLocked=true,hudReading=false,
    magnifierMoving=false,reliable=true,resumed=true,displaysOpen=false,palmOpen=false,monitorGrab=false,
    nativeManipulation=false)
 plainAt(100,selectionInfo);check(plain.lastFixedWindow==null)
 plainAt(200,selectionInfo.copy(activeWindow=43));check(plain.lastFixedWindow==43L)
 plainAt(300,selectionInfo.copy(activeWindow=42));check(plain.lastFixedWindow==42L && plain.inPlaceWindow==null)
 // When the magnified window closes, the focused one takes its place.
 plain.lastFixedWindow=99;plainAt(400,selectionInfo.copy(activeWindow=42))
 plainAt(500,selectionInfo.copy(activeWindow=42));check(plain.lastFixedWindow==42L)
 // Switched off, the magnifier keeps its window. Switched on again, it shows the focused one at once.
 plainAt(600,selectionInfo.copy(activeWindow=43),follow=false);check(plain.lastFixedWindow==42L)
 plainAt(700,selectionInfo.copy(activeWindow=43));check(plain.lastFixedWindow==43L)
 plainAt(800,selectionInfo.copy(activeWindow=43),follow=false)
 plain.lastFixedWindow=42;plainAt(900,selectionInfo.copy(activeWindow=43));check(plain.lastFixedWindow==43L)
 val dialogInfo=info.copy(windows=info.windows+DesktopWindow(44,0,0,50,50,transientFor=43))
 val follow=FocusedWindow()
 fun focusOn(id:Long?,pins:List<Long> =emptyList(),hold:Boolean=false)=follow.update(dialogInfo.copy(activeWindow=id),pins,hold)
 check(focusOn(null)==null && focusOn(7)==null) // No focus, or a panel.
 check(focusOn(42)==42L && focusOn(42)==null)
 check(focusOn(44,hold=true)==null && focusOn(44)==43L && focusOn(43)==null) // A dialog stands for its owner.
 check(focusOn(42,listOf(42))==null && focusOn(42,listOf(42))==null) // Already in a magnifier of its own.
 check(focusOn(43,listOf(42))==43L && focusOn(42,listOf(42))==null && focusOn(42)==42L) // Unpinned.
 follow.forget();check(focusOn(42)==42L)
}

fun main() {
 checkFrameFailureRelease()
 checkNestedShellPopups()
 checkContinuedMenuInCursorMap();checkForwardPopupsInCursorMap()
 checkShellPopupCanvas()
 checkWindowCaptureAndCanvasScale()
 checkReferenceDropBounds()
 checkCoincidentChildren()
 checkWindowsWithoutExtent()
 checkReleasedContacts()
 checkPaneKeys()
 checkPartialCompanionStackDepth()
 checkNestedCompanionFitUsesRootDepth()
 checkDragContinuity()
 checkRayBeyondEdges()
 checkPopupSettling(); checkSheetChain()
 checkPalmEditorTransitions()
 checkReferenceDragFeedback()
 checkToolbarPanels()
 checkAuthoredPaneDepth()
 checkForegroundPaneScale()
 val spaced=ScreenPresentation(floatArrayOf(0f,0f,.5f,1f,.5f,0f,1f,1f),.1f,FocusRect(0f,0f,200f,100f))
 val frame=SubmittedDesktop(Pose(),2f,1f,null,spaced)
 val focusRect=FocusRect(.25f,.25f,.75f,.75f)
 val focusFrameBounds=focusReplyBounds(focusRect,frame){error("The submitted frame owns the mapping")}!!
 check(abs(focusFrameBounds[0]-.25f)<.00001f && abs(focusFrameBounds[1]-.275f)<.00001f)
 check(abs(focusFrameBounds[2]-.75f)<.00001f && abs(focusFrameBounds[3]-.725f)<.00001f)
 val direct=focusReplyBounds(focusRect,frame.copy(sourceMapping=null)){ScreenPresentation()}!!
 check(direct.contentEquals(floatArrayOf(.25f,.25f,.75f,.75f)))
 check(focusReplyBounds(focusRect,null){null}==null)
 val outline=focusOutlines(listOf(FocusTarget(FocusRect(.25f,.25f,.75f,.75f),"desktop",42L)),spaced)
 check(outline.segments.size==32 && outline.colors.size==24)
 check(abs(outline.segments[2]-.475f)<.00001f)
 check(abs(outline.segments[16]-.525f)<.00001f)
 check(outline.colors.toList().chunked(3).all{it==listOf(.757f,.502f,1f)})
 val handAim=HandMouseAim()
 val handTarget=PointerTarget(0,.5f,.5f,FloatArray(3))
 val handSurface=MouseAimSurface(Pose(floatArrayOf(0f,0f,-1f)),1f,1f,null)
 fun resolveHandAim(enabled:Boolean,engaged:Boolean,held:PointerTarget?,now:Long)=handAim.resolve(
    enabled,engaged,PointerMode.HAND,held,mapOf("LEFT" to handTarget),now,
    {HandRay(FloatArray(3),floatArrayOf(0f,0f,-1f),now)},{handSurface},{_,_->handSurface.pose.position},{_,_->100L},{_,_,_->null})
 check(resolveHandAim(true,false,null,100L).target===handTarget)
 val heldAim=resolveHandAim(true,true,handTarget,105L)
 check(heldAim.path=="ray" && heldAim.target?.u==.5f && heldAim.contact?.get(2)==-1f)
 val bufferedTarget=handTarget.copy()
 check(resolveHandAim(true,true,bufferedTarget,110L).path=="ray")
 check(resolveHandAim(true,true,bufferedTarget,200L).target?.u==.5f)
 check(resolveHandAim(false,false,null,210L).target==null)
 check(resolveHandAim(true,true,handTarget,220L).path=="ray")
 check(resolveHandAim(true,false,null,230L).target===handTarget)
 handAim.releaseDrag(231L)
 check(resolveHandAim(true,false,null,235L).target==null)
 val fresh=handAim.resolve(true,false,PointerMode.HAND,null,mapOf("LEFT" to handTarget),240L,
    {null},{handSurface},{_,_->handSurface.pose.position},{_,_->236L},{_,_,_->null})
 check(fresh.target===handTarget)
 val latestAim=handTarget.copy(spaceKey="reference")
 val magnifyHands=linkedMapOf("LEFT" to handTarget,"RIGHT" to latestAim)
 val contactOrder:(String,PointerTarget)->Long={side,_->if(side=="RIGHT")20L else 10L}
 check(magnificationContactWindow(magnifyHands,8L,true,contactOrder,
    {if(it===latestAim)42L else 7L},{if(it==42L)41L else null})==41L)
 check(magnificationContactWindow(magnifyHands,8L,true,contactOrder,{null},{null})==8L)
 check(magnificationContactWindow(magnifyHands,8L,false,contactOrder,{null},{null})==null)
 val panePolicy=WorkspaceFile(desktopReference=true,magnifySystemPanels=true,magnifyWindow=true,
    fixedMagnifiers=listOf(FixedMagnifierPlacement("stored",Pose(),1f,1f)))
 check(workspacePaneIncluded("reference",panePolicy,false,true))
 check(workspacePaneIncluded("stored",panePolicy,false,true))
 check(!workspacePaneIncluded("missing",panePolicy,true,false))
 for(key in listOf("menu:42:stored","shell:42")){
    check(workspacePaneIncluded(key,panePolicy,true,false))
    check(!workspacePaneIncluded(key,panePolicy,true,true))
    check(!workspacePaneIncluded(key,panePolicy,false,false))
 }
 val shellOutput=DesktopOutput("DP-2",1000,800,-1000,0,false,false,0,emptyList())
 val shellLeft=DesktopWindow(43L,-1000,0,40,800,panel=true)
 val shellTop=DesktopWindow(44L,-1000,0,1000,40,panel=true)
 val shellInfo=WorkspaceInfo(listOf(shellOutput),0,emptyList(),0,0L,0,"",false)
 check(panelOutput(shellLeft,shellInfo)==shellOutput)
 check(panelOutput(shellLeft.copy(x=40),shellInfo)==null)
 check(panelPlacementKey(shellLeft,shellOutput)=="panel:DP-2:left")
 check(panelPlacementKey(shellLeft.copy(x=-40),shellOutput)=="panel:DP-2:right")
 check(panelPlacementKey(shellTop,shellOutput)=="panel:DP-2:top")
 check(panelPlacementKey(shellTop.copy(y=760),shellOutput)=="panel:DP-2:bottom")
 check(panelPlacementKey(shellTop,null)=="panel:desktop:bottom")
 val leftPanel=MagnifiedWindow(shellLeft.id,Pose(),1f,1f,shellLeft.width,shellLeft.height)
 val topPanel=MagnifiedWindow(shellTop.id,Pose(),1f,1f,shellTop.width,shellTop.height)
 val shellPanels=listOf(leftPanel to shellLeft,topPanel to shellTop)
 val shellPopup=DesktopWindow(45L,-900,100,100,100)
 check(shellPopupAnchor(shellPopup,shellPanels,-200f to 12f)==(shellTop.id to (-200f to 12f)))
 check(shellPopupAnchor(shellPopup,shellPanels,null)==(shellLeft.id to (-960f to 150f)))
 check(shellPopupAnchor(shellPopup,emptyList(),null)==null)

 val resetInfo=shellInfo.copy(systemWindows=listOf(shellLeft,shellTop.copy(panel=false)))
 val resetInputs=supportResetInputs(WorkspaceFile(),resetInfo,SubmittedSurfaces()){id->
    if(id==shellLeft.id)shellLeft.copy(x=-40) else null
 }
 check(resetInputs.activePanels==setOf("panel:DP-2:right") && resetInputs.magnifierAspects.isEmpty())

 val anchorRegistry=SubmittedSurfaces()
 val toolbarTarget=ToolbarTarget.Window(42L)
 val toolbarWindows=listOf(DesktopWindow(42L,20,20,40,40))
 check(toolbarAnchor(toolbarTarget,anchorRegistry,toolbarWindows)==null)
 val desktopPose=Pose(floatArrayOf(0f,0f,-1f))
 anchorRegistry.publishDesktop(0,Any(),SubmittedDesktop(desktopPose,2f,1f,null,spaced))
 val windowAnchor=toolbarAnchor(toolbarTarget,anchorRegistry,toolbarWindows)!!
 check(!windowAnchor.magnifier && abs(windowAnchor.point[0]+.59f)<.00001f)
 check(abs(windowAnchor.point[1]-.27f)<.00001f && windowAnchor.point[2]==-1f)
 check(toolbarAnchor(ToolbarTarget.Window(42L,"missing"),anchorRegistry,toolbarWindows)==null)
 val toolbarHit=PointerTarget(0,.5f,.5f,FloatArray(3))
 fun toolbarTargetFor(eye:Boolean,pane:String?=null,hand:PointerTarget?=null,child:PointerTarget?=null,
                      paneHover:Map<String,Pair<Boolean,Boolean>> = emptyMap())=
    toolbarHoverTarget(eye,pane,child?.let{mapOf("LEFT" to it)}.orEmpty(),
       hand?.let{mapOf("RIGHT" to it)}.orEmpty(),paneHover,toolbarHit,toolbarHit,
       {it=="mag"},{true},{it==42L || it==43L},{42L})
 check(toolbarTargetFor(false)==null)
 check(toolbarTargetFor(true)==ToolbarTarget.Window(42L))
 check(toolbarTargetFor(false,hand=toolbarHit)==ToolbarTarget.Window(42L))
 check(toolbarTargetFor(true,pane="mag")==ToolbarTarget.Magnifier("mag"))
 check(toolbarTargetFor(false,pane="mag")==null)
 check(toolbarTargetFor(false,paneHover=mapOf("mag" to (true to false)))==ToolbarTarget.Magnifier("mag"))
 check(toolbarTargetFor(true,pane="mag",child=toolbarHit.copy(spaceKey="menu:43:mag"))==ToolbarTarget.Window(43L,"menu:43:mag"))
 check(toolbarTargetFor(true,pane="shell:9")==null)
 // A hand that aims away from the gaze marks no pane. The other hand, gaze and unknown hands do.
 fun nearGaze(vararg near:String)=paneHoverNearGaze(mapOf("mag" to (true to true)),
    mapOf("LEFT" to "mag","RIGHT" to "mag","OTHER" to "reference")){it in near}
 check(nearGaze("OTHER")==mapOf("mag" to (false to true)) && nearGaze("RIGHT")==mapOf("mag" to (true to true)))
 check(paneHoverNearGaze(mapOf("mag" to (true to false)),mapOf("LEFT" to "reference")){false}["mag"]!!.first)

 val typing=desktopTypingLabel("A",DesktopWindow(42L,75,25,100,50),spaced)!!
 check(typing.text=="A" && abs(typing.bounds.left-.525f)<.00001f)
 check(desktopTypingLabel("A",DesktopWindow(42L,210,25,10,50),spaced)==null)
 val marker=CursorLocation("desktop",.5f,.5f,0f,0f,80f,25f)
 val wires=floatArrayOf(.1f,.2f,.3f,.4f)
 val typed=DesktopWindow(42L,75,25,100,50)
 val overlayDesktop=SubmittedDesktop(desktopPose,2f,1f,null,spaced)
 val ink=desktopVideoAim(0,2000,overlayDesktop,"A",typed,wires,marker,Pose())
 check(ink.keyLabel==typing && ink.segments.contentEquals(wires))
 val cursor=ink.cursorGlow!!
 check(abs(cursor.u-.385f)<.00001f && abs(cursor.v-.275f)<.00001f)
 val other=desktopVideoAim(1,2000,overlayDesktop,"A",typed,wires,marker,Pose())
 check(other.keyLabel==null && other.cursorGlow==null && other.segments.isEmpty())
 check(desktopVideoAim(0,2000,overlayDesktop.copy(sourceMapping=null),"A",typed,wires,marker,Pose()).cursorGlow==null)
 check(desktopVideoAim(0,2000,overlayDesktop,"A",typed,wires,marker.copy(key="reference"),Pose()).cursorGlow==null)
 val overlayTarget=FocusTarget(focusRect,"desktop",42L)
 val referenceContacts=mapOf("LEFT" to PointerTarget(0,.5f,.5f,FloatArray(3),"reference"))
 val referenceHover=mapOf("LEFT" to FocusHover(overlayTarget))
 check(referenceVideoAim(true,referenceContacts,referenceHover,spaced).segments.contentEquals(outline.segments))
 check(referenceVideoAim(false,referenceContacts,referenceHover,spaced).segments.isEmpty())
 check(referenceVideoAim(true,emptyMap(),referenceHover,spaced).segments.isEmpty())
 val beamHands=MagnifierContacts()
 val beamGrips=mapOf("LEFT" to floatArrayOf(0f,0f,-.2f),"VIEWER" to FloatArray(3))
 val beamContacts=mapOf("LEFT" to PointerTarget(0,.5f,.5f,FloatArray(3)))
 val beamDesktop=mapOf(0 to overlayDesktop)
 val beamPane=MagnifiedWindow(42L,Pose(floatArrayOf(0f,0f,-.6f)),.5f,.5f,500,500)
 fun rays(show:Boolean=true,toolbar:Boolean=false,held:String?=null,heldPoint:FloatArray?=null,
          drag:String?=null,dragHit:PointerTarget?=null,desktops:Map<Int,SubmittedDesktop> = beamDesktop)=
    workspaceAimRays(show,toolbar,beamContacts,beamGrips,beamHands,listOf("reference" to beamPane),
       desktops,beamPane,dragHit,held,heldPoint,drag,1f,null){true}
 check(abs(rays().getValue("LEFT").second[2]+.992f)<.00001f)
 check(rays(show=false).isEmpty() && rays(toolbar=true).isEmpty() && rays(desktops=emptyMap()).isEmpty())
 val heldPoint=floatArrayOf(0f,0f,-.4f)
 check(abs(rays(held="LEFT",heldPoint=heldPoint).getValue("LEFT").second[2]+.396f)<.00001f)
 beamHands.update("reference","LEFT",.5f to .5f,42L,beamContact=floatArrayOf(.2f,0f,-1.5f))
 // A pane that comes between the hand and the point it holds does not take the beam over.
 check(abs(rays(held="LEFT",heldPoint=heldPoint).getValue("LEFT").second[2]+.396f)<.00001f)
 val clearBeam=rays().getValue("LEFT").second
 check(clearBeam[2]>-1f && abs(clearBeam[0]/clearBeam[2]+.2f/1.5f)<.00001f)
 val dragBeam=rays(drag="LEFT",dragHit=PointerTarget(0,1.5f,.5f,FloatArray(3),"reference")).getValue("LEFT").second
 check(abs(dragBeam[0]/dragBeam[2]+.25f/.6f)<.00001f)
 val routingRays=listOf(FloatArray(3) to floatArrayOf(0f,0f,-1f))
 val routingTarget=PointerTarget(0,.5f,.5f,FloatArray(3))
 fun routingGaze(panes:List<Pair<String,MagnifiedWindow>> = emptyList(),toolbar:Boolean=false,hand:Boolean=false)=
    workspaceGazeFrame(routingRays,beamDesktop,panes,1f,true,true,false,false,!hand,null,GazeStabilizer(),100,
       {_,u,v->u to v},{uv,_,key->routingTarget.copy(u=uv.first,v=uv.second,spaceKey=key)},{toolbar})
 check(routingGaze().pointerTarget?.spaceKey=="desktop" && routingGaze().desktopHitCount==1)
 check(routingGaze(listOf("reference" to beamPane)).rawTarget==null)
 check(routingGaze(listOf("mag" to beamPane)).pointerTarget?.spaceKey=="mag")
 check(routingGaze(toolbar=true).rawTarget==null && routingGaze(hand=true).pointerTarget==null)
 val routingRegistry=SubmittedSurfaces()
 routingRegistry.publishDesktop(0,Any(),overlayDesktop)
 val routingController=HandMouseAim()
 val outsideGaze=mutableSetOf<String>()
 fun routeMouse(held:Boolean,at:Long,hands:Map<String,PointerTarget> = mapOf("LEFT" to routingTarget))=
    resolveWorkspaceMouseAim(routingController,true,held,PointerMode.HAND,
    routingTarget.takeIf{held},hands,at,routingRegistry,emptyList(),
    MagnifierContacts(),PointerControl(),{_,_,_->null},{HandRay(FloatArray(3),floatArrayOf(0f,0f,-1f),at)},
    {it !in outsideGaze})
 check(routeMouse(false,100).target===routingTarget)
 val routingAim=routeMouse(true,105)
 check(routingAim.path=="ray" && routingAim.contact!!.contentEquals(floatArrayOf(0f,0f,-1f)))
 // A hand that aims far from the gaze does not move the free cursor, but goes on with a held button.
 outsideGaze+="LEFT"
 check(routeMouse(true,110).path=="ray")
 check(routeMouse(false,115).target==null)
 val seenTarget=routingTarget.copy(u=.7f)
 check(routeMouse(false,120,mapOf("LEFT" to routingTarget,"RIGHT" to seenTarget)).target===seenTarget)
 outsideGaze.clear()
 check(routeMouse(false,2000).target===routingTarget)





 fun gate(thermal:Boolean=false,reserved:Boolean=false,hover:Boolean=false,ambiguous:Boolean=false,editing:Boolean=false)=
    WorkspaceInputGate(thermal,false,false,false,false,editing,false,false,hover,false,reserved,false,ambiguous)
 check(gate().focusReasons(true,false).isEmpty())
 check(gate(editing=true).focusReasons(true,false)=="palm panel")
 check(gate(editing=true).windowGrabBlocked && gate(editing=true).mouseBlocked(true,true,false))
 check(gate(reserved=true).windowGrabBlocked)
 check(gate(reserved=true).mouseBlocked(false,false,false))
 // Run the production dispatch with stubbed host transport, preserving batch edges and reference ownership.
 val dispatchConnection=DeskConnection()
 val dispatchTracking=GrabTracking()
 var dispatchFile=WorkspaceFile(handMouse=true)
 val dispatchBuffer=PinchFrameBuffer()
 val dispatchMouse=MouseGestures()
 val dispatch=WorkspaceGestureDispatch(dispatchConnection,WindowGrabController{PinchThresholds.Default},
    WindowDragRay(),FocusGestures(),dispatchMouse,HandMouseAim(),ViewGestures())
 val dispatchFocus=mutableListOf<FocusTarget>()
 var mouseMayStart=true
 var viewMayStart=true
 val viewEvents=mutableListOf<ViewGestureEvent>()
 val dispatchPointer=PointerTarget(0,.5f,.5f,FloatArray(3))
 val dispatchRef=dispatchPointer.copy(spaceKey="reference")
 fun dispatchTap(at:Long,reference:Boolean) {
    val open=mapOf("LEFT" to FingerPinch(.05f,.05f))
    dispatchBuffer.push(at,open)
    dispatchBuffer.push(at+1,mapOf("LEFT" to FingerPinch(.001f,.05f)))
    dispatchBuffer.push(at+2,open)
    dispatchTracking.nowMs=at+2
    val contacts=if(reference)mapOf("LEFT" to dispatchRef) else emptyMap()
    dispatch.dispatch(dispatchBuffer,dispatchTracking,{dispatchFile},{Pose()},gate(),open,
       MouseAimResult(dispatchPointer.takeUnless{reference}),false,null,
       if(reference)mapOf("LEFT" to FocusHover(overlayTarget,overlayTarget)) else emptyMap(),contacts,
       contacts,emptyMap(),null,null,null,{},{dispatchFocus.add(it)},{},{mouseMayStart},{viewMayStart},{viewEvents.add(it)})
 }
 dispatchTap(100,false)
 check(dispatchConnection.events.count{it=="click:1"}==1 && !dispatchTracking.pointerHeld && dispatchFocus.isEmpty())
 dispatchConnection.events.clear()
 dispatchTap(200,true)
 check(dispatchConnection.events.none{it.startsWith("click:")} && dispatchFocus.single()==overlayTarget && !dispatchTracking.pointerHeld)
 // Hand Mouse and the view gestures exclude each other, Hands off and Layout suspend both, and
 // the gaze check can refuse either.
 check(viewEvents.isEmpty())
 mouseMayStart=false
 dispatchConnection.events.clear()
 dispatchTap(300,false)
 check(dispatchConnection.events.none{it.startsWith("click:")})
 mouseMayStart=true
 val viewTap=listOf(ViewGestureEvent.STARTED,ViewGestureEvent.ENDED)
 dispatchFile=WorkspaceFile(handMouse=false)
 dispatchTap(400,false)
 check(viewEvents==viewTap && dispatchConnection.events.none{it.startsWith("click:")})
 viewEvents.clear()
 for(off in listOf(dispatchFile.copy(handsOff=true),dispatchFile.copy(layoutMode=true),dispatchFile.copy(handMouse=true,handsOff=true))) {
    dispatchFile=off
    dispatchConnection.events.clear()
    dispatchTap(500,false)
    check(viewEvents.isEmpty() && dispatchConnection.events.none{it.startsWith("click:")})
 }
 dispatchFile=WorkspaceFile(handMouse=false)
 viewMayStart=false
 dispatchTap(600,false)
 check(viewEvents.isEmpty())
 dispatchFile=WorkspaceFile(handMouse=true)
 check(gate(hover=true).viewBlocked(false) && !gate(hover=true).viewBlocked(true))
 // A ring pinch moves the view while Hand Mouse is on, but not during a click, and nothing is clicked during it.
 val ringOpen=FingerPinch(.09f,.09f,FloatArray(3),ringMetres=.09f)
 val ringDown=ringOpen.copy(ringMetres=.02f);val clickDown=ringOpen.copy(indexMetres=.001f)
 fun dispatchBoth(at:Long,left:FingerPinch,right:FingerPinch) {
    val hands=mapOf("LEFT" to left,"RIGHT" to right)
    dispatchBuffer.push(at,hands)
    dispatchTracking.nowMs=at
    dispatch.dispatch(dispatchBuffer,dispatchTracking,{dispatchFile},{Pose()},gate(),hands,
       MouseAimResult(dispatchPointer),false,null,emptyMap(),emptyMap(),emptyMap(),emptyMap(),null,null,null,
       {},{},{},{true},{true},{viewEvents.add(it)})
 }
 fun ringEvents(vararg steps:Pair<FingerPinch,FingerPinch>):List<ViewGestureEvent> {
    viewEvents.clear();dispatchConnection.events.clear()
    steps.forEach { (left,right)->dispatchBoth(dispatchTracking.nowMs+20,left,right) }
    return viewEvents.toList()
 }
 val ringTap=listOf(ViewGestureEvent.STARTED,ViewGestureEvent.TAPPED)
 check(ringEvents(ringOpen to ringOpen,ringOpen to ringDown,clickDown to ringDown,ringOpen to ringDown,ringOpen to ringOpen)==ringTap)
 check(dispatchConnection.events.none{it.startsWith("click:")}) { "${dispatchConnection.events}" }
 check(ringEvents(ringOpen to ringOpen,clickDown to ringOpen,clickDown to ringDown,ringOpen to ringDown,ringOpen to ringOpen).isEmpty())
 check(dispatchConnection.events.count{it=="click:1"}==1) { "${dispatchConnection.events}" }
 check(gate(ambiguous=true).viewBlocked(false) && gate(reserved=true).viewBlocked(false))
 check(gate(editing=true).viewBlocked(true) && gate(thermal=true).viewBlocked(true) && !gate().viewBlocked(false))

 check(!gate(reserved=true).mouseBlocked(false,true,false))
 check(gate(hover=true).mouseBlocked(false,true,false))
 check(gate(ambiguous=true).mouseBlocked(false,true,false))
 check(!gate(ambiguous=true).mouseBlocked(true,true,false))
 check(gate(thermal=true).mouseBlocked(true,true,false))
 check(gate().focusReasons(false,true)=="hands unavailable,host request pending")
 val magnifyWhileAiming=WindowMagnification(dwellMs=100,travelMs=0)
 magnifyWhileAiming.update(1,true,false,11,false,true)
 check(magnifyWhileAiming.update(101,true,false,11,false,true)==11L)
 check(magnifyWhileAiming.update(102,true,false,12,true,true)==11L)
 check(magnifyWhileAiming.update(202,true,false,12,true,true)==12L)

 val nativeWide=MonitorMesh(1.6f,.8f,floatArrayOf(0f,0f,2f),columns=8,rows=8)
 val fittedTall=nativeWide.forPaneExtent(.6f,1.5f)
 check(fittedTall.width==.6f && fittedTall.height==1.5f)
 check(fittedTall.texCoords.contentEquals(nativeWide.texCoords))
 val picked=floatArrayOf(.18f,-.4f,0f)
 val curvedHit=fittedTall.project(picked,onTriangles=true)
 check(distance(fittedTall.unproject(curvedHit)!!,picked)<.0001f)
 check(distance(meshRayHit(fittedTall,fittedTall.eye,subtract(curvedHit,fittedTall.eye))!!,curvedHit)<.0001f)
 check(fittedTall.forPaneExtent(1.6f,.8f)===nativeWide)
 val squareSphere=MonitorMesh(1.6f,1.6f,floatArrayOf(0f,0f,2f),columns=32,rows=20)
 val tallAperture=squareSphere.forSphericalAperture(.6f,1.5f)
 val coarseCanvas=MonitorMesh(4f,4f,floatArrayOf(0f,0f,1.2f),columns=8,rows=8)
 val shortAperture=coarseCanvas.forSphericalAperture(.55f,.18f)
 val longAperture=coarseCanvas.forSphericalAperture(.55f,1.4f)
 check(shortAperture.canvasNearDistance(coarseCanvas.eye)==longAperture.canvasNearDistance(coarseCanvas.eye))
 check(shortAperture.canvasNearDistance(coarseCanvas.eye)<shortAperture.innerRadius)
 check(shortAperture.innerRadius==coarseCanvas.innerRadius && longAperture.innerRadius==coarseCanvas.innerRadius)
 check(abs(shortAperture.uniformlyScaled(.7f).innerRadius-coarseCanvas.innerRadius*.7f)<.00001f)
 check(tallAperture.eye.contentEquals(squareSphere.eye))
 check(tallAperture.geometryRadius==squareSphere.geometryRadius)
 for(sample in listOf(floatArrayOf(.2f,.65f,0f),floatArrayOf(-.25f,-.7f,0f))){
    val spherePoint=tallAperture.project(sample,onTriangles=true)
    check(abs(distance(spherePoint,tallAperture.eye)-squareSphere.radius)<.002f)
    check(distance(tallAperture.unproject(spherePoint)!!,sample)<.0001f)
 }
 val movedEye=Pose(floatArrayOf(.4f,.2f,.1f))
 val recentered=centerPaneSphere(Pose(),tallAperture,movedEye)
 check(distance(transformPoint(recentered,tallAperture.eye),movedEye.position)<.0001f)
 val authoredPanePose=Pose(floatArrayOf(1f,.1f,-2f))
 val aimed=aimRetainedPaneSphere(authoredPanePose,tallAperture,movedEye)
 check(distance(transformPoint(aimed,tallAperture.eye),movedEye.position)<.0001f)
 check(distance(normalize3(subtract(aimed.position,movedEye.position)),
    normalize3(subtract(authoredPanePose.position,movedEye.position)))<.0001f)
 val cursorPose=Pose(floatArrayOf(.2f,0f,-1.6f))
 val cursorPane=MagnifiedWindow(987,cursorPose,.6f,1.5f,400,1000,spherical=true,mesh=tallAperture)
 val retainedCanvas=cursorPane.copy(width=1.6f,height=1.6f,mesh=squareSphere)
 val fittedTarget=retainedPaneAperture(cursorPane,retainedCanvas,Pose(),false,1f)
 check(abs(fittedTarget.width-.636f)<.00001f && abs(fittedTarget.height-1.59f)<.00001f)
 check(fittedTarget.mesh?.width==fittedTarget.width && fittedTarget.mesh?.height==fittedTarget.height)
 val childTarget=retainedPaneAperture(cursorPane.copy(width=.3f,height=.75f),retainedCanvas,Pose(),true,.5f)
 check(childTarget.width==.6f && childTarget.height==1.5f)
 check(childTarget.mesh?.width==childTarget.width && childTarget.mesh?.height==childTarget.height)

 val tallVideoRect=paneVideoContentRect(cursorPane,cursorPane.copy(width=1.6f,height=1.6f),true)
 check(abs(tallVideoRect.left-.3125f)<.00001f && abs(tallVideoRect.right-.6875f)<.00001f)
 check(abs(tallVideoRect.top-.03125f)<.00001f && abs(tallVideoRect.bottom-.96875f)<.00001f)
 val flatVideoRect=paneVideoContentRect(cursorPane,null,true)
 check(flatVideoRect.left>0f && flatVideoRect.top>0f && flatVideoRect.right<1f && flatVideoRect.bottom<1f)
 val markerUv=cursorSourceUv(CursorLocation("pane",.5f,.5f,0f,0f,430f,510f),30f,10f,500f,1000f)!!
 check(markerUv==(.8f to .5f))
 val markerPoint=magnifierCursorPoint(cursorPane,markerUv.first,markerUv.second)
 check(distance(markerPoint,transformPoint(cursorPose,tallAperture.project(floatArrayOf(.18f,0f,0f),onTriangles=true)))<.0001f)
 for(mesh in listOf(null,tallAperture)){
    val letterboxed=cursorPane.copy(sourceWidth=1000,sourceHeight=400,mesh=mesh,spherical=mesh!=null)
    val hit=.7f to .56f
    val uv=magnifierContentPoint(letterboxed,hit)
    val local=floatArrayOf((hit.first-.5f)*letterboxed.width,(.5f-hit.second)*letterboxed.height,0f)
    val nativeContact=transformPoint(cursorPose,mesh?.project(local,onTriangles=true) ?: local)
    check(distance(magnifierCursorPoint(letterboxed,uv.first,uv.second),nativeContact)<.0001f)
 }
 var lastVertical=1.01f
 for(step in 0..20){
    val v=.98f-step*.048f
    val local=squareSphere.project(floatArrayOf(.12f,(.5f-v)*cursorPane.height,0f),onTriangles=true)
    val world=transformPoint(cursorPose,local)
    val eye=transformPoint(cursorPose,squareSphere.eye)
    val contact=sphericalPaneContact(cursorPane,squareSphere,eye to subtract(world,eye))!!
    check(contact.second.second<lastVertical && abs(contact.second.second-v)<.0001f)
    lastVertical=contact.second.second
 }
 val hitMatrix=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,-.7f,.2f,0f,1f)
 val nativeOffset=floatArrayOf(.7f,-.2f,0f)
 for(v in listOf(.05f,.5f,.95f)){
    val desired=squareSphere.project(floatArrayOf(0f,(.5f-v)*cursorPane.height,0f),onTriangles=true)
    val raw=add(desired,nativeOffset)
    val nativeEye=add(squareSphere.eye,nativeOffset)
    val resolved=eventMatrixHit(raw,hitMatrix,squareSphere.width,squareSphere.height,squareSphere,
        rayDirection=subtract(raw,nativeEye),rayOrigin=nativeEye)!!
    check(abs(sphericalPanePoint(cursorPane,squareSphere,resolved)!!.second.second-v)<.0001f)
 }
 val offPane=transformPoint(cursorPose,squareSphere.project(floatArrayOf(.55f,0f,0f),onTriangles=true))
 val cursorEye=transformPoint(cursorPose,squareSphere.eye)
 check(sphericalPaneContact(cursorPane,squareSphere,cursorEye to subtract(offPane,cursorEye))==null)
 val deepChildren=(2L..45L).map{id->DesktopWindow(id,0,0,20,20,transientFor=id-1)}
 val orphan=DesktopWindow(100,0,0,20,20,transientFor=101)
 check(childPaneOrder(1,deepChildren.reversed()+listOf(orphan,orphan.copy(id=101,transientFor=100)))
     .map{it.id}==(2L..45L).toList())
 val lockedOwner=DesktopWindow(350,2000,100,900,700)
 val farModal=DesktopWindow(351,0,0,600,700,transientFor=350,modal=true)
 val touching=farModal.copy(x=1400)
 val modalCatalogue=WorkspaceInfo(emptyList(),0,emptyList(),1,0,30,"",false,windows=listOf(farModal,lockedOwner))
 // A child never replaces its owner; a far one opens at the magnifier center instead.
 check(modalCatalogue.magnificationOwner(351)==350L && modalCatalogue.magnificationOwner(350)==350L)
 check(farModal.farFrom(lockedOwner) && !touching.farFrom(lockedOwner) && !farModal.copy(x=1350).farFrom(lockedOwner))
 check(farModal.copy(x=2100,y=880).farFrom(lockedOwner) && !farModal.copy(x=2100,y=830).farFrom(lockedOwner))
 val menuScreen=DesktopOutput("A",4000,2000,0,0,true,true,0,emptyList())
 val menuOwner=DesktopWindow(360,0,0,1000,800)
 val beneath=DesktopWindow(361,1000,0,1000,800)
 val contextMenu=DesktopWindow(362,950,100,300,400,transientFor=360)
 val menuInfo=WorkspaceInfo(listOf(menuScreen),0,emptyList(),1,0,30,"",false,windowFocus=true,windows=listOf(beneath,menuOwner))
 val onMenu=1100f/4000f to 300f/2000f
 check(menuInfo.hover(onMenu.first,onMenu.second)?.window?.windowId==361L)
 check(menuInfo.hover(onMenu.first,onMenu.second,mapOf(360L to listOf(contextMenu)))?.window?.windowId==360L)
 check(menuInfo.copy(windows=listOf(contextMenu,beneath,menuOwner)).hover(onMenu.first,onMenu.second,mapOf(360L to listOf(contextMenu)))?.window?.windowId==362L)
 check(menuInfo.hover(1500f/4000f,700f/2000f,mapOf(360L to listOf(contextMenu)))?.window?.windowId==361L)
 val testRays=listOf(floatArrayOf(0f,0f,0f) to floatArrayOf(0f,0f,-1f))
 val behind=MagnifiedWindow(68,Pose(floatArrayOf(0f,0f,-2f)),.5f,.5f,500,500)
 val near=behind.copy(id=69,pose=Pose(floatArrayOf(0f,0f,-.7f)))
 check(foregroundPaneGaze(listOf("behind" to behind),testRays,1f){1f}==null)
 check(foregroundPaneGaze(listOf("behind" to behind,"reference" to near),testRays,1f){1f}?.third=="reference")
 check(foregroundPaneGaze(listOf("menu:68" to behind),testRays,1f){1f}?.third=="menu:68")
 val popupEye=Pose()
 for(curved in listOf(false,true)){
    val popupOwner=MagnifiedWindow(70,Pose(floatArrayOf(.5f,.15f,-1.2f)),1.8f,1.2f,1200,800,
        spherical=curved,mesh=if(curved)MonitorMesh(1.8f,1.2f,floatArrayOf(-.5f,-.15f,1.2f)) else null)
    val largePopup=MagnifiedWindow(71,Pose(floatArrayOf(.7f,.3f,-1.1f)),1.4f,1.3f,400,350,
        spherical=curved,mesh=if(curved)MonitorMesh(1.4f,1.3f,floatArrayOf(-.7f,-.3f,1.1f)) else null)
    val foreground=foregroundMagnifierPopup(popupOwner,largePopup,popupEye,2f)
    val closerOwner=popupOwner.copy(pose=Pose(floatArrayOf(0f,0f,-.5f)),mesh=null)
    val shellForeground=foregroundMagnifierPopup(listOf(popupOwner,closerOwner),largePopup,popupEye,2f)
    check(distance(shellForeground.pose.position,popupEye.position)<.5f)
    check(distance(normalize3(shellForeground.pose.position),normalize3(largePopup.pose.position))<1e-5f)

    val ownerNear=if(curved)minOf(paneFrontRadius(popupOwner,popupEye),
        popupOwner.mesh!!.canvasNearDistance(viewerInMonitor(popupEye.position,popupOwner.pose.position,popupOwner.pose.rotation)))
        else paneFrontRadius(popupOwner,popupEye)
    val outline=foreground.mesh?.outline ?: listOf(
        floatArrayOf(-foreground.width/2,foreground.height/2,0f),floatArrayOf(foreground.width/2,foreground.height/2,0f),
        floatArrayOf(-foreground.width/2,-foreground.height/2,0f),floatArrayOf(foreground.width/2,-foreground.height/2,0f))
    check(outline.all{distance(transformPoint(foreground.pose,it),popupEye.position)<ownerNear})
    check(distance(normalize3(foreground.pose.position),normalize3(largePopup.pose.position))<1e-5f)
    if(curved){
        val retainedSphere=MonitorMesh(2.8f,2.8f,floatArrayOf(.1f,.2f,2.6f),columns=32,rows=20)
        val scale=retainedPaneDepthScale(foreground.pose,popupEye,retainedSphere)
        val placedSphere=retainedSphere.uniformlyScaled(scale)
        val posed=aimRetainedPaneSphere(foreground.pose,placedSphere,popupEye)
        check(placedSphere.geometryRadius<ownerNear)
        check(distance(normalize3(posed.position),normalize3(foreground.pose.position))<1e-5f)
    }
 }

 val parent=DesktopWindow(1,0,0,800,600)
 val companion=DesktopWindow(2,850,50,400,300,transientFor=1)
 val independent=DesktopWindow(3,0,600,800,600)
 val ownership=WorkspaceInfo(emptyList(),0,emptyList(),1,0,30,"",false,windows=listOf(parent,companion,independent))
 check(ownership.magnificationOwner(2)==1L)
 check(ownership.magnificationOwner(3)==3L)
 check(ownership.copy(windows=listOf(companion,independent)).magnificationOwner(2)==2L)

 val repairMonitor=deskLayout(listOf(Triple("desktop",3456,2160))).first()
 val repairViewer=Pose(floatArrayOf(0f,0f,0f))
 val invalidPose=Pose(floatArrayOf(-1.2e8f,2.8e8f,2.7e8f),floatArrayOf(26f,223f,-220f,2305f))
 val broken=WorkspaceFile(layoutOrigin=repairViewer,desktopHome=invalidPose,
    layouts=mutableMapOf("Desk" to mutableListOf(repairMonitor.copy(pose=invalidPose,physicalWidthM=1075f))))
 val repaired=broken.repairDesktopPlacement(repairViewer,floatArrayOf(.6f,.45f),1f)
 check(repaired.layouts.getValue("Desk").first().physicalWidthM in .01f..10f)
 check(repaired.repairDesktopPlacement(repairViewer,floatArrayOf(.6f,.45f),1f)===repaired)
 var centered=repaired
 val scaledQuaternion=Pose(rotation=floatArrayOf(0f,.30f,0f,1.50f))
 repeat(100){centered=centered.seatOrigin(scaledQuaternion,1f,1f)}
 val repairedRotation=centered.layouts.getValue("Desk").first().pose.rotation
 check(abs(repairedRotation.sumOf{it.toDouble()*it}-1.0)<.00001)
 val overlapEye=floatArrayOf(0f,0f,0f)
 val overlapDesktop=Pose(floatArrayOf(0f,0f,-2f))
 val overlapSphere=MonitorMesh(16f,9f,floatArrayOf(0f,0f,2f),focus=floatArrayOf(0f,0f))
 val frontPane=MagnifiedWindow(42L,Pose(floatArrayOf(0f,0f,-1f)),.4f,.3f,800,600)
 check(desktopForegroundCutouts(overlapDesktop,overlapEye,emptyList(),overlapSphere).isEmpty())
 val frontMasks=desktopForegroundCutouts(overlapDesktop,overlapEye,listOf(frontPane),overlapSphere)
 check(frontMasks.size==1)
 check(desktopForegroundCutouts(overlapDesktop,overlapEye,listOf(frontPane.copy(pose=Pose(floatArrayOf(0f,0f,-4f)))),overlapSphere).isEmpty())
 val desktopInk=clippedVideoGeometry(16f,9f,overlapSphere,floatArrayOf(0f,0f,1f,1f),0f,frontMasks)
 check(desktopInk.indices.isNotEmpty())
 val registry=SubmittedSurfaces()
 val paneOwner=Any()
 val submission=SubmittedPane("magnifier",42L,null,1,frontPane)
 fun desktopMasks()=desktopForegroundCutouts(overlapDesktop,overlapEye,registry.cutoutGeometry(),overlapSphere)
 registry.update(paneOwner,submission,opaqueContentPresented=false)
 check(desktopMasks().isEmpty())
 registry.update(Any(),null,opaqueContentPresented=true)
 check(desktopMasks().isEmpty())
 registry.update(paneOwner,submission,opaqueContentPresented=true)
 check(desktopMasks().size==1)
 registry.withdraw(paneOwner)
 check(desktopMasks().isEmpty())

 val gridInk=SnapGridPresence(500)
 gridInk.update(100L,false)
 check(!gridInk.expired(599L))
 gridInk.update(590L,true)
 check(!gridInk.expired(1089L) && gridInk.expired(1090L))
 gridInk.clear()
 check(!gridInk.expired(2000L))
 val gridEye=floatArrayOf(0f,0f,0f)
 val grid=ToolbarStrip(Pose(floatArrayOf(.8f,.3f,-1f)),.5f,.7f,.06f,.01f,false)
 val curvedGridOwner=MagnifiedWindow(657,Pose(floatArrayOf(0f,0f,-.7f)),1f,1f,500,500,
     spherical=true,mesh=MonitorMesh(1f,1f,floatArrayOf(0f,0f,.7f)))
 val ownerGrid=grid.gridInFrontOf(Pose(gridEye),1.25f,curvedGridOwner,1f)
 val gridClearance=paneFrontRadius(curvedGridOwner,Pose(gridEye))
 checkCursorMap()
 checkOverlapMarks()
 val videoGlow=videoCursorGlow(.25f to .75f,FocusRect(.25f,.1f,.75f,.9f),1f,2f,2f)!!
 check(abs(videoGlow.u-.375f)<.0001f && abs(videoGlow.v-.70f)<.0001f)
 check(abs(videoGlow.radiusU-.018f)<.0001f && abs(videoGlow.radiusV-.0144f)<.0001f)
 check(videoCursorGlow(.25f to .75f,FocusRect(0f,0f,1f,1f),1f,2f,Float.NaN)==null)
 for(y in listOf(-.49f,0f,.49f))for(x in listOf(-.49f,0f,.49f)){
    val p=transformPoint(ownerGrid.pose,floatArrayOf(x*ownerGrid.width,y*ownerGrid.height,0f))
    check(distance(gridEye,p)<gridClearance)
    check(ownerGrid.contains(gridEye,subtract(p,gridEye)))
 }
 val markerStrip=toolbarStrip(Pose(floatArrayOf(.25f,.15f,-.82f)),.06f,true)
 val markerViewer=Pose(gridEye)
 val markerRadius=.87f
 val clearMarker=markerStrip.inFrontOfPanes(markerViewer,emptyList(),1f,markerRadius)
 check(distance(gridEye,clearMarker.pose.position)+clearMarker.cell*.41f<markerRadius)
 check(clearMarker.containsMarker(gridEye,markerStrip.pose.position))
 check(distance(normalize3(clearMarker.pose.position),normalize3(markerStrip.pose.position))<.0001f)
 check(abs(clearMarker.cell/distance(gridEye,clearMarker.pose.position)-
     markerStrip.cell/distance(gridEye,markerStrip.pose.position))<.0001f)
 for(curved in listOf(false,true)){
    val overlap=MagnifiedWindow(658,Pose(floatArrayOf(.52f,.20f,-.65f)),.32f,.36f,320,360,curved,
        if(curved)MonitorMesh(.32f,.36f,floatArrayOf(-.52f,-.20f,.65f)) else null)
    val clear=grid.inFrontOfPanes(Pose(gridEye),listOf(overlap),1f)
    for(y in listOf(-.5f,.5f))for(x in listOf(-.5f,.5f)){
        val original=transformPoint(grid.pose,floatArrayOf(x*grid.width,y*grid.height,0f))
        val corner=transformPoint(clear.pose,floatArrayOf(x*clear.width,y*clear.height,0f))
        check(distance(gridEye,corner)<paneFrontRadius(overlap,Pose(gridEye)))
        check(distance(normalize3(original),normalize3(corner))<.00001f)
    }
    val unrelated=overlap.copy(pose=Pose(floatArrayOf(-1.2f,.2f,-.65f)),mesh=null)
    check(grid.inFrontOfPanes(Pose(gridEye),listOf(unrelated),1f)===grid)
 }
 val insetGrid=grid.insideViewSphere(gridEye,1f,1f)
 for(x in listOf(-.5f,.5f))for(y in listOf(-.5f,.5f)){
    val near=transformPoint(insetGrid.pose,floatArrayOf(x*insetGrid.width,y*insetGrid.height,0f))
    val far=transformPoint(grid.pose,floatArrayOf(x*grid.width,y*grid.height,0f))
    check(distance(near,gridEye)<1f)
    check(distance(normalize3(near),normalize3(far))<1e-5f)
 }
 val savedOrigin=Pose(floatArrayOf(.4f,.2f,-2f))
 val curvedOrigin=layoutOriginGuide(savedOrigin,Pose(),.9f,1.2f,true)!!
 val flatOrigin=layoutOriginGuide(savedOrigin,Pose(),.9f,1.2f,false)!!
 check(abs(distance(curvedOrigin.near,FloatArray(3))-.9f)<.00001f)
 check(abs(distance(curvedOrigin.far,FloatArray(3))-1.2f)<.00001f)
 check(abs(flatOrigin.near[2]+.9f)<.00001f && abs(flatOrigin.far[2]+1.2f)<.00001f)
 check(abs(curvedOrigin.gripRadius/curvedOrigin.nearRange-flatOrigin.gripRadius/flatOrigin.nearRange)<.00001f)
 val foreground=curvedOrigin.foreground(.55f,1f)
 check(foreground.farRange<.55f)
 check(abs(foreground.gripRadius/foreground.nearRange-curvedOrigin.gripRadius/curvedOrigin.nearRange)<.00001f)
 check(WindowMenuLayout.buttonCenter(0,false,.1f)<WindowMenuLayout.buttonCenter(2,false,.1f))
 check(WindowMenuLayout.buttonCenter(3,true,.1f)-WindowMenuLayout.buttonCenter(2,true,.1f)>1.2f)

 for(curved in listOf(false,true)){
    val axes=worldAxisGeometry(curved)
    check(axes.positions.all(Float::isFinite) && axes.indices.isNotEmpty())
    for(v in axes.positions.indices step 3){
        val point=axes.positions.sliceArray(v..v+2)
        if(curved)check(abs(dot(point,point)-1f)<.0001f) else check(point[2]==0f)
        val center=if(curved)floatArrayOf(0f,0f,-1f)else FloatArray(3)
        check(distance(point,center)>.022f)
    }
 }
 val boxes=listOf(LayoutBox(floatArrayOf(0f,0f,0f),4f,2f),
    LayoutBox(floatArrayOf(0f,0f,1f),1f,1f),LayoutBox(floatArrayOf(8f,.1f,2f),2f,1f))
 val snapped=snapLayoutBoxes(boxes)
 check(snapped[0].contentEquals(boxes[0].center))
 for(i in snapped.indices){
    check(snapped[i][2]==boxes[i].center[2])
    for(j in 0 until i)check(abs(snapped[i][0]-snapped[j][0])+1e-4f>=(boxes[i].width+boxes[j].width)*.5f ||
        abs(snapped[i][1]-snapped[j][1])+1e-4f>=(boxes[i].height+boxes[j].height)*.5f)
 }
 val sequence=snapLayoutBoxes(listOf(
    LayoutBox(floatArrayOf(0f,0f,0f),4f,4f),
    LayoutBox(floatArrayOf(8f,0f,2f),2f,2f),
    LayoutBox(floatArrayOf(1.8f,0f,1f),2f,2f)))
 check(sequence[2].contentEquals(floatArrayOf(3f,0f,1f)))
 check(sequence[1].contentEquals(floatArrayOf(5f,0f,2f)))
 val vertical=snapLayoutBoxes(listOf(
    LayoutBox(floatArrayOf(0f,0f,0f),8f,2f),
    LayoutBox(floatArrayOf(.4f,.7f,1f),2f,2f)))
 check(vertical[1].contentEquals(floatArrayOf(.4f,2f,1f)))
 val diagonal=snapLayoutBoxes(listOf(
    LayoutBox(floatArrayOf(0f,0f,0f),4f,4f),
    LayoutBox(floatArrayOf(4f,4f,1f),2f,2f)))
 check(abs(diagonal[1][0]-3f)<.0001f && abs(diagonal[1][1]-3f)<.0001f)
 val sphereGeometry=layoutOriginSphereGeometry()
 for(i in sphereGeometry.positions.indices step 3){
    val r=sphereGeometry.positions.sliceArray(i..i+2)
    check(abs(dot(r,r)-1f)<.00001f)
 }
 for(i in sphereGeometry.indices.indices step 3){
    fun vertex(n:Int)=sphereGeometry.positions.sliceArray(sphereGeometry.indices[i+n]*3..sphereGeometry.indices[i+n]*3+2)
    val a=vertex(0);val b=vertex(1);val c=vertex(2)
    check(dot(cross3(subtract(b,a),subtract(c,a)),a)>0f)
 }
 val layoutBase=MonitorPlacement("main","desktop",Pose(floatArrayOf(0f,0f,-1.2f)),1.2f,.8f,0f,1200,800,60)
 val layoutPane=FixedMagnifierPlacement("pane",Pose(floatArrayOf(3f,.08f,.4f)),.5f,.25f)
 val packedFile=WorkspaceFile(sphericalWarp=false,layoutOrigin=layoutBase.pose,layouts=mutableMapOf("Desk" to mutableListOf(layoutBase)),
    fixedMagnifiers=listOf(layoutPane)).adjustLayout(LayoutAdjustment.SNAP,Pose(),1f)
 val packedPane=packedFile.fixedMagnifiers.single()
 val packedBounds=mapped(layoutBase,false,Pose(transformPoint(layoutBase.pose,packedPane.pose.position)),.5f,.25f)
 val baseBounds=mapped(layoutBase,false,layoutBase.pose,1.2f,.8f,layoutBase)
 fun touches(a:FocusRect,b:FocusRect)=abs(maxOf(a.left-b.right,b.left-a.right,a.top-b.bottom,b.top-a.bottom))<.0002f
 check(touches(packedBounds,baseBounds)){"snap left $packedBounds beside $baseBounds"}
 check(packedFile.layouts.getValue("Desk").single().pose.position.contentEquals(layoutBase.pose.position))
 // An object keeps its distance from the seat.
 check(abs(distance(transformPoint(layoutBase.pose,packedPane.pose.position),FloatArray(3))-
     distance(transformPoint(layoutBase.pose,layoutPane.pose.position),FloatArray(3)))<.0001f)
 val hidden=FixedMagnifierPlacement("disconnected-panel",Pose(floatArrayOf(.7f,0f,.3f)),4f,2f)
 val offCenter=Pose(floatArrayOf(.45f,.2f,.3f))
 val visibleLayout=WorkspaceFile(sphericalWarp=false,layoutOrigin=layoutBase.pose,layouts=mutableMapOf("Desk" to mutableListOf(layoutBase)),
    fixedMagnifiers=listOf(layoutPane),systemPanels=listOf(hidden))
 val adjusted=visibleLayout.adjustLayout(LayoutAdjustment.AUTO,offCenter,1f,visibleRecords=setOf("pane"))
 check(adjusted.systemPanels.single()===hidden && distance(adjusted.cursorMapReference!!.position,FloatArray(3))<.0001f)
 val alignBase=visibleLayout.copy(layoutOrigin=layoutBase.pose.copy(rotation=floatArrayOf(0f,0f,.38268343f,.92387953f)))
 val align=alignBase.adjustLayout(LayoutAdjustment.ALIGN,offCenter,1f,visibleRecords=setOf("pane"))
 val autoAlign=alignBase.adjustLayout(LayoutAdjustment.AUTO,offCenter,1f,visibleRecords=setOf("pane"))
 fun sameRotation(a:FloatArray,b:FloatArray)=a.indices.all{abs(a[it]-b[it])<.0001f}
 check(sameRotation(align.layouts.getValue("Desk").single().pose.rotation,autoAlign.layouts.getValue("Desk").single().pose.rotation))
 check(sameRotation(align.fixedMagnifiers.single().pose.rotation,autoAlign.fixedMagnifiers.single().pose.rotation))
 check(align.systemPanels.single()===hidden)
 val curvedLayout=visibleLayout.copy(sphericalWarp=true,
    fixedMagnifiers=listOf(layoutPane.copy(pose=Pose(floatArrayOf(0f,-.35f,.2f)))))
 val source=DesktopWindow(1,0,0,800,400)
 val originalMagnifier=fixedMagnifier(curvedLayout.fixedMagnifiers.single(),layoutBase,source,Pose(),1f,true)
 val movedOriginLayout=curvedLayout.rebaseLayoutOrigin(Pose(floatArrayOf(.65f,.23f,-1.0f)),1f)
 val angularFrame=movedOriginLayout.layoutOrigin!!.copy(rotation=quaternionBetween(
    layoutBase.pose.position,movedOriginLayout.layoutOrigin!!.position))
 val angularRebase=curvedLayout.rebaseLayoutOrigin(angularFrame,1f)
 val afterRebase=fixedMagnifier(angularRebase.fixedMagnifiers.single(),layoutBase.copy(pose=angularFrame),
    source,Pose(),1f,true)
 check(distance(afterRebase.pose.position,originalMagnifier.pose.position)<.0001f)
 check(sameRotation(afterRebase.pose.rotation,originalMagnifier.pose.rotation))
 val resetLayout=movedOriginLayout.resetDesktopAroundSeat(Pose(),1f)
 val relocatedMagnifier=fixedMagnifier(resetLayout.fixedMagnifiers.single(),layoutBase.copy(pose=resetLayout.layoutOrigin!!),
    source,Pose(),1f,true,previous=originalMagnifier,updateGeometry=false)
 val retainedMesh=checkNotNull(originalMagnifier.mesh)
 val relocatedPose=centerPaneSphere(relocatedMagnifier.pose,retainedMesh,Pose())
 check(distance(relocatedPose.position,originalMagnifier.pose.position)>.1f)
 check(distance(relocatedPose.position,relocatedMagnifier.pose.position)<.0001f)
 check(relocatedMagnifier.width==originalMagnifier.width && relocatedMagnifier.height==originalMagnifier.height)
 // Compare the same retained outline after undoing the angular sweep.
 val carry=originTransform(movedOriginLayout.layoutOrigin!!,resetLayout.layoutOrigin!!)
 for(point in retainedMesh.outline){
    val before=transformPoint(originalMagnifier.pose,point)
    val after=transformPoint(relocatedPose,point)
    check(distance(carry(Pose(before)).position,after)<.0001f)
 }
 val placedPane=adjusted.fixedMagnifiers.single()
 val paneWorld=Pose(transformPoint(layoutBase.pose,placedPane.pose.position),placedPane.pose.rotation)
 val turnedDesk=adjusted.layouts.getValue("Desk").first()
 check(touches(mapped(turnedDesk,false,paneWorld,.5f,.25f),mapped(turnedDesk,false,turnedDesk.pose,1.2f,.8f,turnedDesk)))

 val verticalPanel=FixedMagnifierPlacement("vertical",Pose(floatArrayOf(.83f,0f,.4f),
    floatArrayOf(0f,.38268343f,0f,.92387953f)),.05f,1.05f)
 val horizontalPanel=verticalPanel.copy(id="horizontal",pose=Pose(floatArrayOf(0f,.32f,.4f)),widthM=1.05f,heightM=.05f)
 for(curved in listOf(false,true))for(panel in listOf(verticalPanel,horizontalPanel)){
    val result=visibleLayout.copy(sphericalWarp=curved,fixedMagnifiers=emptyList(),systemPanels=listOf(panel))
        .adjustLayout(LayoutAdjustment.AUTO,Pose(),1f)
    val desktop=result.layouts.getValue("Desk").first()
    val pane=fixedMagnifier(result.systemPanels.single(),desktop.copy(pose=layoutBase.pose),DesktopWindow(1,0,0,(panel.widthM*1000).toInt(),(panel.heightM*1000).toInt()),Pose(),1f,curved)
    val d=mapped(desktop,curved,desktop.pose,desktop.physicalWidthM,desktop.physicalHeightM,desktop)
    val v=mapped(desktop,curved,pane.pose,pane.width,pane.height)
    val separation=maxOf(v.left-d.right,d.left-v.right,v.top-d.bottom,d.top-v.bottom)
    check(abs(separation)<.002f){"panel separation=$separation curved=$curved"}
 }
 val originGrab=LayoutOriginGrab()
 originGrab.begin("LEFT",0L,savedOrigin,Pose(),Pose(),floatArrayOf(0f,0f,-.4f),1f)
 val movedOrigin=originGrab.advance(mapOf("LEFT" to floatArrayOf(.1f,0f,-.4f)),setOf("LEFT"),150L)!!
 check(movedOrigin.position[0]>savedOrigin.position[0] && abs(distance(movedOrigin.position,FloatArray(3))-distance(savedOrigin.position,FloatArray(3)))<.00001f)
 check(sameRotation(movedOrigin.rotation,levelOriginRotation(movedOrigin.position,Pose())))
 val unchangedLayout=curvedLayout.rebaseLayoutOrigin(movedOrigin,1f)
 val priorSeat=checkNotNull(curvedLayout.workspaceSeat(1f))
 val rebasedSeat=checkNotNull(unchangedLayout.workspaceSeat(1f))
 check(distance(priorSeat.position,rebasedSeat.position)<.0001f && sameRotation(priorSeat.rotation,rebasedSeat.rotation))
 check(originGrab.advance(emptyMap(),emptySet(),160L)==null && !originGrab.active)
 // Pulling the hand toward the body must not carry the origin through the viewer.
 originGrab.begin("LEFT",0L,savedOrigin,Pose(),Pose(),floatArrayOf(0f,0f,-.4f),1f)
 for(pull in listOf(.1f,.3f,.6f)){
    val pulled=originGrab.advance(mapOf("LEFT" to floatArrayOf(0f,0f,-.4f+pull)),setOf("LEFT"),150L)
    check(pulled==null || dot(pulled.position,savedOrigin.position)>0f){"origin crossed the viewer pull=$pull"}
 }
 originGrab.clear()
 // Drags around a loop leave no roll, for a tilted seat and an origin that starts tilted.
 run {
    val seat=Pose(floatArrayOf(.1f,-.2f,.3f),normalize4(floatArrayOf(.2f,-.1f,.35f,.9f)))
    var turning=Pose(transformPoint(seat,floatArrayOf(-.8f,-.3f,-2f)),normalize4(floatArrayOf(.1f,.2f,.3f,.9f)))
    val hand=transformPoint(seat,floatArrayOf(0f,0f,-.4f))
    val seatRight=rotateVector(seat.rotation,1f,0f,0f)
    val seatUp=rotateVector(seat.rotation,0f,1f,0f)
    for((x,y) in listOf(.15f to 0f,0f to .15f,-.15f to 0f,0f to -.15f,.1f to .1f)){
        originGrab.begin("LEFT",0L,turning,seat,seat,hand,1f)
        turning=originGrab.advance(mapOf("LEFT" to FloatArray(3){hand[it]+seatRight[it]*x+seatUp[it]*y}),setOf("LEFT"),150L)!!
        originGrab.clear()
        val sight=normalize3(subtract(seat.position,turning.position))
        check(distance(rotateVector(turning.rotation,0f,0f,1f),sight)<.0001f){"origin does not face its seat"}
        check(abs(dot(rotateVector(turning.rotation,1f,0f,0f),seatUp))<.0001f){"origin rolled in a drag"}
        check(dot(rotateVector(turning.rotation,0f,1f,0f),seatUp)>0f){"origin upside down"}
    }
    // Reset origin levels a tilted frame, and Reset desktop then shows it level and straight ahead.
    val tilted=curvedLayout.rebaseLayoutOrigin(turning.copy(rotation=normalize4(floatArrayOf(.1f,.2f,.3f,.9f))),1f)
    val deskPose=tilted.layouts.getValue(tilted.activeLayout).first().pose
    val leveled=tilted.rebaseLayoutOrigin(checkNotNull(tilted.levelOriginAt(deskPose.position,1f)),1f)
    check(distance(leveled.layoutOrigin!!.position,deskPose.position)<.0001f)
    check(sameRotation(leveled.layouts.getValue(leveled.activeLayout).first().pose.rotation,deskPose.rotation))
    val head=Pose(floatArrayOf(.4f,.1f,-.2f),normalize4(floatArrayOf(-.1f,.3f,.2f,.9f)))
    for(position in listOf(deskPose.position,turning.position)){
        val placed=leveled.rebaseLayoutOrigin(checkNotNull(leveled.levelOriginAt(position,1f)),1f)
        val shown=placed.resetDesktopAroundSeat(head,1f).layoutOrigin!!
        check(sameRotation(shown.rotation,head.rotation)){"Reset desktop shows a tilted origin"}
        val ahead=viewerInMonitor(shown.position,head.position,head.rotation)
        check(abs(ahead[0])<.0005f && abs(ahead[1])<.0005f && ahead[2]<0f){"origin is not straight ahead"}
    }
 }
 run {
    val desk=MonitorPlacement("main","desktop",Pose(floatArrayOf(0f,0f,-ViewLayers.DesktopDistanceM)),1.6f,.9f,0f,1920,1080,60)
    val panel=FixedMagnifierPlacement("panel:eDP-1:bottom",Pose(floatArrayOf(1.3f,.1f,.2f)),1f,.05f)
    val side=FixedMagnifierPlacement("panel:eDP-1:right",Pose(floatArrayOf(.2f,0f,2.4f)),.05f,.8f)
    val magnifier=FixedMagnifierPlacement("magnifier",Pose(floatArrayOf(-.9f,-.5f,.3f)),.5f,.3f)
    val reference=FixedMagnifierPlacement("reference",Pose(floatArrayOf(0f,.9f,.3f)),.42f,.25f)
    for(curved in listOf(false,true)){
        val file=WorkspaceFile(sphericalWarp=curved,layoutOrigin=desk.pose,layouts=mutableMapOf("Desk" to mutableListOf(desk)),
            fixedMagnifiers=listOf(magnifier),systemPanels=listOf(panel,side),referencePlacement=reference,desktopReference=true)
        val shown=setOf(panel.id,side.id,magnifier.id,reference.id)
        val seats=file.supportSeats(shown,mapOf(magnifier.id to 1.6f,panel.id to 20f,side.id to 1f/16f))
        check(seats.map{it.id to it.side}==listOf(panel.id to SupportSide.BOTTOM,side.id to SupportSide.RIGHT,
            magnifier.id to SupportSide.BOTTOM,reference.id to SupportSide.LEFT))
        check(file.supportSeats(shown-magnifier.id).none{it.id==magnifier.id})
        fun bounds(result:WorkspaceFile,id:String):FocusRect{
            val record=(result.fixedMagnifiers+result.systemPanels+listOfNotNull(result.referencePlacement)).single{it.id==id}
            val pane=fixedMagnifier(record,desk,DesktopWindow(1,0,0,(record.widthM*1000).toInt(),(record.heightM*1000).toInt()),Pose(),1f,curved)
            return mapped(desk,curved,pane.pose,pane.width,pane.height)
        }
        val d=mapped(desk,curved,desk.pose,desk.physicalWidthM,desk.physicalHeightM,desk)
        // Reset: panels nearest on their edge, the magnifier stacked below the panel, the reference left, no projected gap.
        val hiddenFile=file.copy(desktopReference=false,magnifyWindow=false,magnifySystemPanels=false)
        val fromSavedSeat=hiddenFile.resetSupportObjects(1f)
        check(fromSavedSeat.layouts.getValue("Desk").single()===desk)
        check(fromSavedSeat.fixedMagnifiers.single().pose!==magnifier.pose)
        check(fromSavedSeat.systemPanels.zip(hiddenFile.systemPanels).all{(after,before)->after.pose!==before.pose})
        check(fromSavedSeat.referencePlacement!!.pose!==reference.pose)
        val otherMagnifier=magnifier.copy(id="other",widthM=.2f,heightM=.5f)
        val both=file.copy(fixedMagnifiers=listOf(magnifier,otherMagnifier))
        val presentedAspects=mapOf(magnifier.id to .55f,otherMagnifier.id to .55f)
        val bothReset=both.resetSupportObjects(1f,magnifierAspects=presentedAspects)
        val (firstReset,secondReset)=bothReset.fixedMagnifiers
        check(abs(firstReset.widthM-secondReset.widthM)<.00001f)
        check(abs(firstReset.heightM-secondReset.heightM)<.00001f)
        check(abs(firstReset.widthM/firstReset.heightM-.55f)<.00001f)
        val staleTop=panel.copy(id="panel:detached:top")
        val activeTop=panel.copy(id="panel:active:top")
        val compact=hiddenFile.copy(systemPanels=listOf(staleTop,activeTop)).resetSupportObjects(1f,setOf(activeTop.id))
        val only=hiddenFile.copy(systemPanels=listOf(activeTop)).resetSupportObjects(1f,setOf(activeTop.id))
        check(distance(compact.systemPanels.last().pose.position,only.systemPanels.single().pose.position)<.00001f)
        check(compact.systemPanels.first().pose!==staleTop.pose)
        val zoomedDesk=desk.copy(physicalWidthM=desk.physicalWidthM*7,viewCenterV=.75f)
        val zoomed=hiddenFile.copy(unfocusedDesktop=desk,layouts=mutableMapOf("Desk" to mutableListOf(zoomedDesk)))
            .resetSupportObjects(1f)
        check(zoomed.layouts.getValue("Desk").single()===zoomedDesk)
        check(zoomed.withoutDesktopFocus().toLayoutRecords().samePlacement(fromSavedSeat.toLayoutRecords()))
        val changedProjection=hiddenFile.copy(cursorMapReference=Pose(floatArrayOf(.5f,-.3f,.1f),
            floatArrayOf(.70710677f,0f,0f,.70710677f)))
        check(fromSavedSeat.toLayoutRecords().samePlacement(changedProjection.resetSupportObjects(1f).toLayoutRecords()))
        check(fromSavedSeat.resetSupportObjects(1f)===fromSavedSeat)
        val reset=file.seatSupportObjects(Pose(),1f,seats,resize=true)
        check(reset.layouts.getValue("Desk").single()===desk && reset.cursorMapReference!=null)
        val bottom=bounds(reset,panel.id);val right=bounds(reset,side.id);val below=bounds(reset,magnifier.id);val left=bounds(reset,reference.id)
        val tolerance=.003f
        check(abs(bottom.top-d.bottom)<tolerance){"bottom panel gap ${bottom.top-d.bottom} curved=$curved"}
        check(abs(right.left-d.right)<tolerance){"side panel gap ${right.left-d.right} curved=$curved"}
        check(abs(below.top-bottom.bottom)<tolerance){"magnifier gap ${below.top-bottom.bottom} curved=$curved"}
        check(abs(left.right-d.left)<tolerance){"reference gap ${left.right-d.left} curved=$curved"}
        // Apparent sizes follow the desktop: full height or width by aspect, panels across the matching desktop edge.
        fun angle(size:Float,range:Float)=if(curved)size/range else 2f*kotlin.math.atan(size*.5f/range)
        val deskW=angle(desk.physicalWidthM,ViewLayers.DesktopDistanceM);val deskH=angle(desk.physicalHeightM,ViewLayers.DesktopDistanceM)
        fun record(id:String)=(reset.fixedMagnifiers+reset.systemPanels+listOfNotNull(reset.referencePlacement)).single{it.id==id}
        check(abs(angle(record(side.id).heightM,ViewLayers.ShellDistanceM)-deskH)<.0001f)
        check(abs(angle(record(panel.id).widthM,ViewLayers.ShellDistanceM)-deskW)<.0001f)
        check(abs(angle(record(magnifier.id).heightM,MagnifierDistanceM)-deskH)<.0001f)
        check(abs(angle(record(reference.id).widthM,MagnifierDistanceM)-deskW)<.0001f)
        check(abs(record(magnifier.id).widthM/record(magnifier.id).heightM-1.6f)<.001f)
        check((reset.fixedMagnifiers+reset.systemPanels+listOfNotNull(reset.referencePlacement)).all{it.freePose})
        // Auto first seats an object behind the viewer, then packs it against the desktop.
        val behind=file.copy(desktopReference=false,systemPanels=listOf(side),fixedMagnifiers=emptyList())
        val sizes=mapOf(side.id to (side.widthM to side.heightM))
        val auto=behind.adjustLayout(LayoutAdjustment.AUTO,Pose(),1f,sizes,sizes.keys,behind.supportSeats(sizes.keys,mapOf(side.id to 1f/16f)))
        val seated=bounds(auto,side.id)
        check(abs(seated.left-d.right)<tolerance){"auto gap ${seated.left-d.right} curved=$curved"}
    }
 }

 run {
   val local=FixedMagnifierPlacement("pane",Pose(floatArrayOf(.3f,-.1f,.2f)),.45f,.3f,freePose=true)
   val old=Pose(floatArrayOf(0f,0f,-1.2f))
   val moved=Pose(floatArrayOf(.6f,.4f,-1.8f),floatArrayOf(0f,.70710677f,0f,.70710677f))
   val updated=rebaseSupportingPlacement(local,old,moved,1f)
   val expected=transformPoint(old,local.pose.position)
   val result=transformPoint(moved,updated.pose.position)
   check((0..2).all{abs(expected[it]-result[it])<.0001f} && updated.freePose)
   val free=MagnifiedWindow(1,Pose(floatArrayOf(0f,0f,-2f)),.45f,.3f,450,300,freePose=true)
   val displaced=floatArrayOf(1.2f,0f,-1.6f)
   val origin=Pose()
   val radial=distance(free.pose.position,origin.position)
   val angularResult=angularMagnifierPlacement(free,origin,1f,displaced,origin=origin)
   check(angularResult.freePose && abs(distance(angularResult.pose.position,origin.position)-radial)<.0001f)
   check(distance(normalize3(angularResult.pose.position),normalize3(displaced))<.0001f)
   val seat=Pose(floatArrayOf(.15f,-.05f,.2f))
   val seatRadial=distance(free.pose.position,seat.position)
   val fromSeat=angularMagnifierPlacement(free,Pose(floatArrayOf(.4f,.1f,.3f)),1f,displaced,origin=seat)
   check(abs(distance(fromSeat.pose.position,seat.position)-seatRadial)<.0001f)
   val offEye=Pose(floatArrayOf(.2f,.1f,.3f))
   check(abs(distance(oneHandLayerPosition(displaced,offEye,1.4f,2f),offEye.position)-2.8f)<.0001f)
   val curved=placePaneInsideDesktop(projectPaneAtPlacement(free.copy(spherical=true),free,Pose(),true),Pose(),1.2f)
   val copied=projectPaneAtPlacement(curved.copy(id=99),curved,Pose(),true)
   check(curved.mesh!=null && curved.mesh!!.radius<1.2f && copied.width==curved.width && copied.mesh!!.positions.contentEquals(curved.mesh!!.positions))
   val canvas=MonitorMesh(.9f,.9f,floatArrayOf(0f,0f,1.2f))
   check(retainedDesktopClearanceScale(curved,canvas,null)==1f)
   check(retainedDesktopClearanceScale(curved,canvas,2f)==1f)
   val scale=retainedDesktopClearanceScale(curved,canvas,.85f)
   check(scale in 0f..1f && canvas.geometryRadius*scale<.85f)
   val pose=aimRetainedPaneSphere(curved.pose,canvas,offEye)
   val fitted=canvas.uniformlyScaled(scale)
   val fittedPose=aimRetainedPaneSphere(curved.pose,fitted,offEye)
   val edge=canvas.project(floatArrayOf(.4f,.3f,0f),onTriangles=true)
   val fittedEdge=fitted.project(floatArrayOf(.4f*scale,.3f*scale,0f),onTriangles=true)
   val originalRay=normalize3(subtract(transformPoint(pose,edge),offEye.position))
   val fittedRay=normalize3(subtract(transformPoint(fittedPose,fittedEdge),offEye.position))
   check(distance(originalRay,fittedRay)<.0001f)
   val limited=placePaneInsideDesktop(curved,Pose(),.85f)
   val reframed=magnifierFrame(limited,limited,Pose(),1f,true)
   check(placePaneInsideDesktop(reframed,Pose(),.85f).width==limited.width)

   for(pane in listOf(free,free.copy(freePose=false))){
       val inside=placePaneInsideDesktop(pane,Pose(),1.2f)
       for(x in listOf(-inside.width*.5f,inside.width*.5f))for(y in listOf(-inside.height*.5f,inside.height*.5f)){
           val corner=transformPoint(inside.pose,floatArrayOf(x,y,0f))
           check(sqrt(corner.sumOf{(it*it).toDouble()})<1.2)
       }
   }
 }
 run {
   val retry=WindowCaptureRetry()
   check(List(7){retry.nextDelayMs()}==listOf(500L,1000L,2000L,4000L,5000L,5000L,5000L))
   retry.reset();check(retry.nextDelayMs()==500L)
   check(RenderPolicy.WindowFps==30 && RenderPolicy.WindowDimension==WindowCaptureFormat.MaxDimension && RenderPolicy.WindowPixels==WindowCaptureFormat.MaxPixels)
 }

 run {
   val source=DesktopWindow(77,100,100,200,200)
   val info=WorkspaceInfo(listOf(DesktopOutput("screen",1000,1000,0,0,false,true,3,emptyList())),0,emptyList(),8,1000000,60,"",false,windowFocus=true,windows=listOf(source))
   val drag=WindowGrabController{PinchThresholds.Default}
   fun step(at:Long,closed:Boolean,u:Float=.2f,v:Float=.2f,blocked:Boolean=false)=drag.update(at,true,blocked,
       mapOf("LEFT" to FingerPinch(if(closed).001f else .1f,.1f)),
       mapOf("LEFT" to info.hover(u,v)!!),info,u to v)
   step(0,false);check(step(1,true).raiseWindowId==null)
   val unconfirmedMotion=step(100,true,.25f,.25f)
   check(unconfirmedMotion.preview==null && unconfirmedMotion.raiseWindowId==null)
   val moving=step(210,true,.25f,.25f)
   check(moving.move==null && moving.preview==WindowMove(77,150,150) && moving.raiseWindowId==77L)
   check(step(215,true,.25f,.25f).raiseWindowId==null)
   check(step(220,false,.26f,.26f).move==WindowMove(77,150,150))
   check(!drag.engaged)
   step(300,true);check(step(1001,true)==WindowGrabUpdate());step(1101,false)
   val sized=DesktopWindow(77,500,0,500,500);val snapInfo=info.copy(windows=listOf(sized))
   check(currentSnapCell(sized,snapInfo)==SnapCell(2,2,1,0))
   check(currentSnapCell(sized.copy(x=510,width=490),snapInfo)==SnapCell(2,2,1,0))
   check(currentSnapCell(sized.copy(x=400,width=300),snapInfo)==null)
   check(currentSnapCell(DesktopWindow(77,0,0,1000,1000),snapInfo)==SnapCell(1,1,0,0))
   check(ToolbarTarget.Window(77,"menu:77:first")!=ToolbarTarget.Window(77,"menu:77:second"))
   val bar=HoverToolbarState(120,900,200,600);val win=ToolbarTarget.Window(77);val other=ToolbarTarget.Window(78);val pane=ToolbarTarget.Magnifier("floating")
   bar.update(0,win,null,false,false);check(bar.highlight==null);bar.update(120,win,null,false,false);check(bar.highlight==win && bar.open==null)
   bar.update(500,other,win,false,false);bar.update(699,other,win,false,false);check(bar.highlight==win && bar.open==null)
   bar.update(700,other,win,false,false);check(bar.open==win)
   bar.update(1000,null,null,true,false);check(bar.open==win)
   bar.update(1600,win,null,false,false);check(bar.open==win);bar.update(1601,win,null,false,false);check(bar.open==null && bar.highlight==win)
   bar.update(1700,pane,null,false,false);bar.update(1820,pane,null,false,false);check(bar.highlight==pane)
   bar.update(2721,null,null,false,false);check(bar.highlight==null)
   bar.update(3000,win,null,false,false);bar.update(3120,win,null,false,false);bar.update(3200,null,win,false,true);check(bar.highlight==null && bar.open==null)
   val strip=toolbarStrip(Pose(floatArrayOf(0f,1f,-1f)),.05f,false);val ratio=WindowMenuLayout.gapM/WindowMenuLayout.cellM
   check(abs(strip.width-WindowMenuLayout.toolbarWidth(false,ratio)*.05f)<1e-5f && abs(strip.height-WindowMenuLayout.toolbarHeight(ratio)*.05f)<1e-5f)
   check(strip.pose.position[1]>1f && strip.contains(floatArrayOf(.05f,strip.pose.position[1],0f),floatArrayOf(0f,0f,-1f)))
   check(!strip.contains(floatArrayOf(0f,.98f,0f),floatArrayOf(0f,0f,-1f)) && !strip.contains(floatArrayOf(.2f,strip.pose.position[1],0f),floatArrayOf(0f,0f,-1f)))
   check(toolbarStrip(Pose(),.05f,true).width>strip.width)
   val y=strip.pose.position[1];check(strip.containsMarker(floatArrayOf(.035f,y,0f),floatArrayOf(0f,0f,-1f)) && !strip.containsMarker(floatArrayOf(.06f,y,0f),floatArrayOf(0f,0f,-1f)) && strip.contains(floatArrayOf(.06f,y,0f),floatArrayOf(0f,0f,-1f)))
   val acrossGap=WindowGrabController{PinchThresholds.Default}
   val open=mapOf("LEFT" to FingerPinch(.1f,.1f))
   val pinch=mapOf("LEFT" to FingerPinch(.001f,.1f))
   val aim=mapOf("LEFT" to info.hover(.2f,.2f)!!)
   acrossGap.update(0,true,false,open,aim,info)
   acrossGap.update(1,true,false,pinch,aim,info)
   check(acrossGap.update(20,true,false,pinch,emptyMap(),info,.35f to .35f).suppressFocus)
   val gapPreview=acrossGap.update(130,true,false,pinch,emptyMap(),info,.35f to .35f)
   check(gapPreview.preview!=null && gapPreview.suppressFocus)
   val unrelatedHover=mapOf("LEFT" to info.hover(.95f,.95f)!!)
   val missing=acrossGap.update(135,true,false,pinch,unrelatedHover,info)
   check(missing.preview==gapPreview.preview && missing.suppressFocus)
   val drop=acrossGap.update(140,true,false,open,unrelatedHover,info)
   check(drop.move==gapPreview.preview && drop.suppressFocus)
   acrossGap.update(150,true,false,pinch,aim,info)
   check(!acrossGap.update(160,true,false,open,aim,info).suppressFocus)
   acrossGap.update(170,true,false,pinch,aim,info)
   acrossGap.update(180,true,false,pinch,emptyMap(),info,.35f to .35f)
   val unconfirmed=acrossGap.update(190,true,false,open,emptyMap(),info)
   check(unconfirmed.move==null && unconfirmed.suppressFocus)
   val delayed=WindowGrabController{PinchThresholds.Default}
   val opened=mapOf("LEFT" to FingerPinch(.1f,.1f));val pinched=mapOf("LEFT" to FingerPinch(.001f,.1f))
   delayed.update(0,true,false,opened,emptyMap(),info)
   delayed.update(1,true,false,pinched,emptyMap(),info)
   delayed.update(70,true,false,pinched,mapOf("LEFT" to info.hover(.2f,.2f)!!),info)
   check(delayed.engaged)
   delayed.update(80,true,true,pinched,emptyMap(),info);check(!delayed.engaged)
   check(snapWindowMove(source,2,104,info).x==0)
   check(snapWindowDrop(source,0,0,.01f,.01f,info)==WindowMove(77,0,0,500,500))
   check(snapWindowDrop(source,0,0,.2f,.2f,info)==WindowMove(77,0,0,500,500))
   check(snapWindowDrop(source,0,0,.99f,.5f,info)==WindowMove(77,500,0,500,1000))
 }

 run {
   val ray=WindowDragRay()
   val desktop=MonitorPlacement("d","desktop",Pose(floatArrayOf(0f,0f,-2f)),4f,4f,0f,1000,1000,30)
   val hand=HandAimPose(floatArrayOf(0f,0f,-.5f),floatArrayOf(0f,0f,0f,1f))
   ray.begin("LEFT",hand,PointerTarget(0,.5f,.5f,floatArrayOf(0f,0f,0f)),desktop,null,Pose(),DesktopWindow(42,250,250,500,500),intArrayOf(0,0,1000,1000),1f)
   val p=ray.point(mapOf("LEFT" to hand.copy(position=floatArrayOf(.02f,0f,-.5f))))!!.second
   check(abs(p.u-.52f)<.001f && abs(p.v-.5f)<.0001f)
   val rotated=ray.point(mapOf("LEFT" to hand.copy(rotation=floatArrayOf(.2f,.3f,.1f,.92f))))!!.second
   check(abs(rotated.u-.5f)<.0001f && abs(rotated.v-.5f)<.0001f)
   val frame=Pose(floatArrayOf(3f,1f,2f),floatArrayOf(0f,sin(.35f),0f,cos(.35f)))
   val movedDesk=desktop.copy(pose=Pose(transformPoint(frame,desktop.pose.position),multiplyQuaternion(frame.rotation,desktop.pose.rotation)))
   val other=WindowDragRay()
   val transformedHand=hand.copy(position=transformPoint(frame,hand.position))
   other.begin("RIGHT",transformedHand,PointerTarget(0,.5f,.5f,floatArrayOf(0f,0f,0f)),movedDesk,null,frame,DesktopWindow(42,250,250,500,500),intArrayOf(0,0,1000,1000),1f,"GAZE")
   val movedPoint=other.point(mapOf("RIGHT" to transformedHand.copy(position=transformPoint(frame,floatArrayOf(.02f,0f,-.5f)))))!!
   check(movedPoint.first=="GAZE" && abs(movedPoint.second.u-p.u)<.001f && abs(movedPoint.second.v-p.v)<.001f)
   for (mesh in listOf(null, MonitorMesh(4f,4f,floatArrayOf(0f,0f,2f)))) {
     val hit=PointerTarget(0,.76f,.23f,FloatArray(3),"reference")
     val contact=transformPoint(desktop.pose,pointerSurfacePoint(hit,4f,4f,mesh))
     val source=DesktopWindow(42,250,250,500,500)
     val ray=WindowDragRay()
     ray.begin("LEFT",hand,hit,desktop,mesh,Pose(),source,intArrayOf(0,0,1000,1000),1f)
     val initial=checkNotNull(ray.pane)
     val stationary=checkNotNull(ray.point(mapOf("LEFT" to hand))).second
     check(abs(stationary.u-hit.u)<.0001f && abs(stationary.v-hit.v)<.0001f)
     val nextHand=floatArrayOf(.02f,.01f,-.5f)
     val expected=MagnifierRayDrag()
     expected.begin(initial,Pose(),hand.position,subtract(contact,hand.position),contact,hand.position)
     ray.point(mapOf("LEFT" to hand.copy(position=nextHand)))
     check(distance(checkNotNull(ray.pane).pose.position,checkNotNull(expected.moveHand(Pose(),nextHand)))<.0001f)
   }
   ray.clear();check(ray.point(mapOf("LEFT" to hand))==null)
 }

 run {
   val start=magnifiedWindow(99,46,1600,Pose(),.6f,.5f,1f,false).copy(width=.4f,height=.6f)
   var fitted=magnifierFrame(start,start,Pose(),1f,true)
   check(abs(fitted.width/fitted.height-46f/1600)<.00001f)
   val width=fitted.width;val height=fitted.height
   repeat(100){fitted=magnifierFrame(fitted,fitted,Pose(),1f,false)}
   check(fitted.width==width && fitted.height==height)
   check(magnifierContentRect(fitted)==FocusRect(0f,0f,1f,1f))
 }

 // Curved panes keep a constant radius; flat panes stay exactly coplanar.
 // Both use the same native mesh representation across transitions.
 val layerViewer=Pose()
 for(curved in listOf(false,true))for(distance in listOf(ViewLayers.MagnifierDistanceM,ViewLayers.ShellDistanceM)) for(tilted in listOf(false,true)) {
  val original=magnifiedWindow(1,1200,800,layerViewer,.7f,.5f,1f,curved,layerDistanceM=distance)
  val request=original.copy(width=distance*4,height=distance*2.5f,fixed=tilted,pose=if(tilted)original.pose.copy(rotation=normalize4(floatArrayOf(.3f,.4f,.1f,.86f)))else original.pose)
  val pane=magnifierFrame(request,original,layerViewer,1f,true)
  val geometry=pane.mesh!!
  for(i in geometry.positions.indices step 3){
   val point=transformPoint(pane.pose,floatArrayOf(geometry.positions[i],geometry.positions[i+1],geometry.positions[i+2]))
   if(curved)check(abs(kotlin.math.sqrt(point.sumOf{(it*it).toDouble()}).toFloat()-distance)<.0001f)
   else check(abs(geometry.positions[i+2])<.000001f)
  }
  val source=DesktopWindow(1,100,100,1200,800)
  val popup=DesktopWindow(2,1250,700,300,240)
  val note=stickyMagnifier(pane,source,popup,layerViewer)
  val submittedParent=SubmittedPane("pane",source.id,null,1,pane,
    FocusRect(source.x.toFloat(),source.y.toFloat(),(source.x+source.width).toFloat(),(source.y+source.height).toFloat()))
  val angles=floatArrayOf(.45f,.35f)
  check(companionPanePlacement("pane",submittedParent,null,popup,0,layerViewer,angles,null)==null)
  val attached=companionPanePlacement("pane",submittedParent,submittedParent,popup,0,layerViewer,angles,null)!!
  check(!attached.far && attached.pane.id==popup.id)
  check(companionPanePlacement("pane",submittedParent,submittedParent,popup.copy(detached=true),0,layerViewer,angles,null)!!.far)
  check(!companionPanePlacement("system:pane",submittedParent,submittedParent,popup.copy(detached=true),0,layerViewer,angles,null)!!.far)

  check(note.sourceWidth==300 && note.sourceHeight==240 && note.layerDistanceM<pane.layerDistanceM)
  val single=stickyMagnifier(pane,source,popup,layerViewer,viewHalfAngles=floatArrayOf(.45f,.35f))
  val wide=stickyMagnifier(pane,source,popup.copy(width=1800),layerViewer,viewHalfAngles=floatArrayOf(.45f,.35f))
  check(single.layerDistanceM==wide.layerDistanceM && wide.spherical==curved)
  check(abs(wide.width/wide.height-1800f/240f)<.0001f)
  check(wide.width<stickyMagnifier(pane,source,popup.copy(width=1800),layerViewer).width)
  val paneCenter=transformPoint(pane.pose,pane.mesh?.project(floatArrayOf(0f,0f,0f)) ?: floatArrayOf(0f,0f,0f))
  val farChild=popup.copy(x=3000,y=1500)
  val centered=stickyMagnifier(pane,source,farChild,layerViewer,viewHalfAngles=floatArrayOf(.45f,.35f),center=pane)
  check(distance(normalize3(centered.pose.position),normalize3(paneCenter))<.001f && centered.layerDistanceM<pane.layerDistanceM)
  check(centered.sourceWidth==300 && abs(centered.width/centered.height-300f/240f)<.0001f)
  check(distance(normalize3(stickyMagnifier(pane,source,farChild,layerViewer).pose.position),normalize3(paneCenter))>.1f)
  val bar=DesktopWindow(3,0,950,1600,50,true)
  val anchor=640f to 975f
  val panel=pane.copy(sourceWidth=bar.width,sourceHeight=bar.height,width=1.6f,height=.05f,mesh=null)
  val one=stickyMagnifier(panel,bar,popup,layerViewer,viewHalfAngles=floatArrayOf(.45f,.35f),openedFrom=anchor)
  val group=stickyMagnifier(panel,bar,popup.copy(x=400,width=1800),layerViewer,viewHalfAngles=floatArrayOf(.45f,.35f),openedFrom=anchor)
  check(one.layerDistanceM==group.layerDistanceM && one.spherical==group.spherical)

  check(pane.sourceWidth==1200 && pane.width<=distance*4 && abs(pane.width/pane.height-1.5f)<.0001f)
  check(magnifierFrame(pane,pane,Pose(floatArrayOf(.02f,0f,0f)),1f,false).mesh===pane.mesh)
 }
 for(enabled in listOf(false,true))for(active in listOf(false,true))for(open in listOf(false,true)){
   check(magnifierSurfacesAllowed(enabled,active,open)==(enabled && active && !open))
 }
 val history=BoundedHistory<ByteArray>(4,10){it.size.toLong()}
 repeat(100){history.retain(ByteArray(4));check(history.bytes<=10 && history.size<=4)}
 val huge=ByteArray(30);history.retain(huge);check(history.size==1 && history.bytes==30L)
 history.retain(huge);check(history.size==1)
 val contacts=MagnifierContacts()
 val routeRegistry=SubmittedSurfaces()
 val routePane=frontPane.copy(id=43L)
 val shellSubmission=SubmittedPane("shell:43",43L,null,1,routePane,FocusRect(50f,25f,100f,75f))
 val routeOwner=Any()
 routeRegistry.update(routeOwner,shellSubmission,opaqueContentPresented=true)
 check(routeRegistry.pane(PaneKeys.submitted(PaneKeys.system(43),43))==shellSubmission)
 fun route(uv:Pair<Float,Float>,id:Long?,key:String)=
    magnifierPointerTarget(uv,id,key,routeRegistry,intArrayOf(0,0,200,100),spaced)
 contacts.update("system:43","LEFT",.5f to .5f,43)
 contacts.update("reference","RIGHT",.2f to .3f,-1)
 val routed=magnifierHandTargets(contacts,true,::route)
 check(routed.getValue("LEFT").spaceKey=="shell:43")
 check(routed.getValue("LEFT").sourcePoint==(.375f to .5f))
 check(routed.getValue("RIGHT").spaceKey=="reference")
 check(magnifierHandTargets(contacts,false,::route).keys==setOf("LEFT"))
 check(route(.5f to .5f,42L,"shell:43")==null)
 val childSubmission=SubmittedPane("menu:44:shell:43",42L,44L,1,routePane,FocusRect(75f,30f,125f,70f))
 routeRegistry.update(routeOwner,childSubmission,opaqueContentPresented=true)
 val childPointerTarget=route(.5f to .5f,43L,childSubmission.key)!!
 check(childPointerTarget.targetWindowId==44L && childPointerTarget.captureOwnerId==42L) { "child click route got ${childPointerTarget.targetWindowId}/${childPointerTarget.captureOwnerId}" }
 routeRegistry.withdraw(routeOwner)
 check(magnifierHandTargets(contacts,false,::route).isEmpty())
 contacts.clear()

 contacts.update("first","LEFT",.2f to .3f,42)
 val beamContact=floatArrayOf(.2f,.7f,-1.4f)
 contacts.update("second","LEFT",.6f to .7f,43,beamContact=beamContact)
 contacts.update("first","LEFT",null,null)
 check(contacts["LEFT"]==(.6f to .7f) && contacts.window("LEFT")==43L)
 check(contacts.beamContact("LEFT")===beamContact)
 contacts.update("second","LEFT",null,null)
 check(contacts.beamContact("LEFT")==null)
 contacts.update("second","LEFT",.6f to .7f,43,beamContact=beamContact)
 contacts.clear();check(contacts.isEmpty() && contacts.window("LEFT")==null && contacts.beamContact("LEFT")==null)
 for((width,height) in listOf(800 to 600,7680 to 4320,2048 to 2048,1 to 100000)){
   val size=WindowCaptureFormat.size(width,height)
   check(WindowCaptureFormat.valid(size.first,size.second) && size.first%16==0 && size.second%16==0)
   val canvas=WindowCaptureFormat.canvasSize(width,height)
   check(WindowCaptureFormat.valid(canvas.first,canvas.second) && minOf(canvas.first,canvas.second)>=1024)
   check(canvas.first.toLong()*canvas.second<=RenderPolicy.CanvasPixels && maxOf(size.first,size.second)<=RenderPolicy.WindowDimension)
 }
 val zoom=magnifiedWindow(42,1600,900,Pose(),.6f,.5f,1f,true)
 val sphere=zoom.mesh!!
 for(i in sphere.positions.indices step 3){val radius=sqrt((0..2).sumOf{val d=sphere.positions[i+it]-sphere.eye[it];(d*d).toDouble()}).toFloat();check(abs(radius-sphere.radius)<.00001f)}
 for(uv in listOf(.5f to .5f,.05f to .05f,.95f to .95f)){
   val contact=sphere.project(floatArrayOf((uv.first-.5f)*zoom.width,(.5f-uv.second)*zoom.height,0f))
   val point=transformPoint(zoom.pose,contact)
   val result=magnifierPoint(zoom,floatArrayOf(0f,0f,0f),point)!!
   check(abs(result.first-uv.first)<.002f && abs(result.second-uv.second)<.002f)
 }

 // A cold curved start and entering curved from flat use identical fitting and projection.
 fun sameGeometry(a:MagnifiedWindow,b:MagnifiedWindow){
   check(abs(a.width-b.width)<.00001f && abs(a.height-b.height)<.00001f)
   for(axis in 0..2)check(abs(a.pose.position[axis]-b.pose.position[axis])<.00001f)
   for(axis in 0..3)check(abs(a.pose.rotation[axis]-b.pose.rotation[axis])<.00001f)
   check((a.mesh==null)==(b.mesh==null))
   if(a.mesh!=null){
     check(a.mesh!!.positions.size==b.mesh!!.positions.size)
     a.mesh!!.positions.indices.forEach{check(abs(a.mesh!!.positions[it]-b.mesh!!.positions[it])<.00001f)}
   }
 }
 for(head in listOf(Pose(),Pose(floatArrayOf(.4f,-.2f,.3f),floatArrayOf(0f,sin(.3f),0f,cos(.3f)))))for(unit in listOf(.7f,1f,1.8f)){
   var floating=magnifiedWindow(42,1600,900,head,.6f,.5f,unit,false)
   repeat(10){
     floating=magnifiedWindow(42,1600,900,head,.6f,.5f,unit,true,previous=floating)
     sameGeometry(floating,magnifiedWindow(42,1600,900,head,.6f,.5f,unit,true))
     floating=magnifiedWindow(42,1600,900,head,.6f,.5f,unit,false,previous=floating)
     sameGeometry(floating,magnifiedWindow(42,1600,900,head,.6f,.5f,unit,false))
   }
   val resized=resizedMagnifier(floating,1.4f)
   val moved=magnifierGeometry(resized,head,unit,transformPoint(head,floatArrayOf(.2f*unit,.1f*unit,-.85f*unit)))
   val switched=magnifiedWindow(42,1600,900,head,.6f,.5f,unit,true,previous=moved)
   val cold=resizedMagnifier(magnifiedWindow(42,1600,900,head,.6f,.5f,unit,true),1.4f)
   sameGeometry(switched,magnifierGeometry(cold.copy(headOffset=moved.headOffset),head,unit))
   val desktop=MonitorPlacement("desktop","desktop",Pose(floatArrayOf(.2f,.1f,-1.2f)),1.2f,.7f,0f,1600,900,60)
   val saved=saveFixedMagnifier("fixed",moved,desktop,unit)
   val source=DesktopWindow(42,0,0,1600,900)
   var fixed=fixedMagnifier(saved,desktop,source,head,unit,false)
   val laterHead=head.copy(position=FloatArray(3){head.position[it]+floatArrayOf(.2f,-.1f,.15f)[it]*unit})
   val afterViewerChange=magnifierFrame(fixed.copy(spherical=true),fixed,laterHead,unit,true)
   sameGeometry(afterViewerChange,fixedMagnifier(saved,desktop,source,laterHead,unit,true))
   val relocated=desktop.copy(pose=desktop.pose.copy(position=FloatArray(3){desktop.pose.position[it]+floatArrayOf(.4f,.2f,-.3f)[it]*unit}))
   val pending=fixedMagnifier(saved,relocated,source,head,unit,false)
   sameGeometry(magnifierFrame(pending.copy(spherical=true),pending,laterHead,unit,true),fixedMagnifier(saved,relocated,source,laterHead,unit,true))
   repeat(10){
     fixed=fixedMagnifier(saved,desktop,source,head,unit,true,previous=fixed)
     sameGeometry(fixed,fixedMagnifier(saved,desktop,source,head,unit,true))
     fixed=fixedMagnifier(saved,desktop,source,head,unit,false,previous=fixed)
     sameGeometry(fixed,fixedMagnifier(saved,desktop,source,head,unit,false))
   }
 }
 // Switch live projection in both directions while the ordinary update budget is closed.
 for(fixed in listOf(false,true)){
   var rendered=magnifiedWindow(42,1600,900,Pose(),.6f,.5f,1f,false).copy(fixed=fixed)
   repeat(30){
     val curved=magnifierFrame(rendered.copy(spherical=true),rendered,Pose(),1f,false)
     check(curved.spherical && curved.mesh!=null)
     check(curved.id==rendered.id && curved.width==rendered.width && curved.height==rendered.height)
     val flat=magnifierFrame(curved.copy(spherical=false),curved,Pose(),1f,false)
     check(!flat.spherical && flat.mesh?.planar==true && flat.id==curved.id)
     rendered=flat
   }
 }
 // Magnifier uses precisely the desktop's central fit at its own distance.
 val base=deskLayout(listOf(Triple("Window",1600,900)))
 val desktopFit=fitDesktopInView(base,Pose(),.6f,.5f,1f,true,centralView=true).single()
 check(abs(zoom.width/desktopFit.physicalWidthM-MagnifierDistanceM/ViewLayers.DesktopDistanceM)<.00001f)
 val limits=focusViewHalfAngles(.6f,.5f)
 for(vertex in sphere.outline){val world=transformPoint(zoom.pose,vertex)
   check(abs(atan2(world[0],-world[2]))<=limits.first+.00001f)
   check(abs(atan2(world[1],-world[2]))<=limits.second+.00001f)
 }
 // Eye translation, head rotation, root scale and native depth changes cannot change radial distance.
 for(units in listOf(.56f,1f,2f)){
   val head=Pose(floatArrayOf(.15f,-.04f,.12f),floatArrayOf(0f,sin(.3f),0f,cos(.3f)))
   val moved=magnifierGeometry(zoom,head,units,floatArrayOf(.4f,.1f,-3f))
   val m=moved.mesh!!
   for(j in m.positions.indices step 3){val world=transformPoint(moved.pose,m.positions.copyOfRange(j,j+3))
     val r=sqrt((0..2).sumOf{val delta=world[it]-head.position[it];(delta*delta).toDouble()}).toFloat()
     check(abs(r-MagnifierDistanceM*units)<.00001f)
   }
   val face=rotateVector(moved.pose.rotation,0f,0f,1f)
   val distance=MagnifierDistanceM*units
   check((0..2).sumOf{(face[it]*(head.position[it]-moved.pose.position[it])/distance).toDouble()}>.9999)
   check(abs(moved.width/zoom.width-units)<.00001f)
 }
 // Head-relative pose and head-driven curvature reuse geometry through ordinary head motion.
 val anchored=magnifierGeometry(zoom,Pose(),1f,floatArrayOf(.3f,.1f,-.85f))
 val headMoved=Pose(floatArrayOf(.4f,.2f,.3f),floatArrayOf(0f,sin(.4f),0f,cos(.4f)))
 val followed=magnifierGeometry(anchored,headMoved,1f)
 check(followed.mesh===anchored.mesh)
 check(magnifierGeometry(anchored,headMoved,1.000001f).mesh===anchored.mesh)
 val offset=viewerInMonitor(followed.pose.position,headMoved.position,headMoved.rotation)
 for(axis in 0..2)check(abs(offset[axis]-anchored.headOffset[axis]*MagnifierDistanceM)<.00001f)
 val enlarged=magnifierGeometry(resizedMagnifier(zoom,1.5f),Pose(),1f)
 check(abs(enlarged.width/zoom.width-1.5f)<.00001f && enlarged.sizeScale==1.5f)
 check(magnifiedWindow(42,1600,900,Pose(),.6f,.5f,1f,true).sizeScale==1f)
 // Flat and curved rendering both submit mesh geometry, including the exterior padding.
 val flatPane=magnifiedWindow(42,1600,900,Pose(),.6f,.5f,1f,false)
 val flatGeometry=framedMagnifierGeometry(flatPane)
 check(flatPane.mesh?.planar==true)
 check(flatGeometry.positions.copyOfRange(0,flatPane.mesh!!.positions.size).contentEquals(flatPane.mesh!!.positions))
 check(flatGeometry.indices.size>6 && flatGeometry.texCoords.min()==0f && flatGeometry.texCoords.max()==1f)
 val eyeFlat=flatPane.mesh!!.eye
 for(i in flatPane.mesh!!.positions.indices step 3){
  val p=flatPane.mesh!!.positions.copyOfRange(i,i+3)
  val t=-eyeFlat[2]/(p[2]-eyeFlat[2])
  val x=eyeFlat[0]+(p[0]-eyeFlat[0])*t;val y=eyeFlat[1]+(p[1]-eyeFlat[1])*t
  val vertex=i/3
  check(abs(x-(flatPane.mesh!!.texCoords[vertex*2]-.5f)*flatPane.width)<.0001f)
  check(abs(y-(.5f-flatPane.mesh!!.texCoords[vertex*2+1])*flatPane.height)<.0001f)
 }
 // The exterior pin bezel must preserve every content vertex and triangle exactly.
 val framed=framedMagnifierGeometry(zoom)
 check(framed.positions.copyOfRange(0,sphere.positions.size).contentEquals(sphere.positions))
 check(framed.indices.copyOfRange(0,sphere.indices.size).contentEquals(sphere.indices))
 check(framed.positions.size>sphere.positions.size)
 val deskAnchor=MonitorPlacement("desk","desktop",Pose(floatArrayOf(.2f,.1f,-1.2f)),1.2f,.7f,0f,1600,900,60)
 val record=saveFixedMagnifier("pane",zoom,deskAnchor,1f)
 val restored=fixedMagnifier(record,deskAnchor,DesktopWindow(42,0,0,1600,900),Pose(),1f,true)
 for(axis in 0..2)check(abs(restored.pose.position[axis]-zoom.pose.position[axis])<.00001f)
 check(abs(restored.width-zoom.width)<.00001f)
 val shifted=fixedMagnifier(record,deskAnchor.copy(pose=Pose(floatArrayOf(.7f,.1f,-1.2f))),DesktopWindow(42,0,0,1600,900),Pose(),1f,true)
 check(shifted.pose.position[0]>restored.pose.position[0])
 val radius=sqrt(shifted.pose.position.sumOf{(it*it).toDouble()}).toFloat()
 check(abs(shifted.pose.position[0]-restored.pose.position[0]-.5f)<.00001f)
 val radial=fixedMagnifierGeometry(shifted,Pose(),FloatArray(3){shifted.pose.position[it]*4f})
 for(axis in 0..2)check(abs(radial.pose.position[axis]-shifted.pose.position[axis])<.00001f)
 val normal=rotateVector(shifted.pose.rotation,0f,0f,1f)
 val toEye=FloatArray(3){-shifted.pose.position[it]/radius}
 check((0..2).sumOf{(normal[it]*toEye[it]).toDouble()}>.99999)
 check(fixedMagnifierGeometry(shifted,Pose()).mesh===shifted.mesh)
 // Flat panes do not re-aim when the head translates; explicit movement does re-aim.
 val fixedFlat=fixedMagnifier(record,deskAnchor,DesktopWindow(42,0,0,1600,900),Pose(),1f,false)
 val sideHead=Pose(floatArrayOf(.3f,.1f,0f))
 val passiveFlat=fixedMagnifierGeometry(fixedFlat,sideHead)
 check(passiveFlat.pose.rotation.contentEquals(fixedFlat.pose.rotation))
 val movedFlat=fixedMagnifierGeometry(fixedFlat,sideHead,floatArrayOf(.2f,0f,-.8f))
 val movedNormal=rotateVector(movedFlat.pose.rotation,0f,0f,1f)
 val toHead=normalize3(FloatArray(3){sideHead.position[it]-movedFlat.pose.position[it]})
 check((0..2).sumOf{(movedNormal[it]*toHead[it]).toDouble()}>.99999)
 val floatFlat=magnifierGeometry(magnifiedWindow(42,1600,900,Pose(),.6f,.5f,1f,false),Pose(),1f,floatArrayOf(.3f,.1f,-.8f))
 val floatingSide=magnifierGeometry(floatFlat,sideHead,1f)
 check(floatingSide.pose.rotation.contentEquals(floatFlat.pose.rotation))
 // Flat input triangles are exactly coplanar and cover the same content rectangle.
 val flatPatches=interactionPatches(1.2f,.7f,null,6,4)
 check(flatPatches.size==48 && flatPatches.all{abs(it.center[2])<.000001f && it.scale.all{v->v.isFinite() && v>0f}})
 check(abs(flatPatches.minOf{it.center[0]}+.6f)<.00001f && abs(flatPatches.maxOf{it.center[1]}-.35f)<.00001f)
 // Native gaze/hand rays drag from any contact without a generated movement handle.
 val drag=MagnifierRayDrag()
 val origin=floatArrayOf(0f,0f,0f);val rayContact=floatArrayOf(0f,0f,-MagnifierDistanceM)
 drag.begin(zoom,Pose(),origin,floatArrayOf(0f,0f,-1f),rayContact)
 check(drag.move(Pose(),origin,floatArrayOf(0f,0f,-1f))==null)
 val movedByRay=drag.move(Pose(),origin,floatArrayOf(.3f,.2f,-1f))!!
 check(movedByRay[0]>0f && movedByRay[1]>0f)
 check(abs(sqrt(movedByRay.sumOf{(it*it).toDouble()}).toFloat()-MagnifierDistanceM)<.00001f)
 // Offset-reference regression: an unchanged MOVE must be identity even if the hit is above the ray.
 val offsetOrigin=floatArrayOf(.1f,-.2f,.15f)
 drag.begin(zoom,Pose(),offsetOrigin,floatArrayOf(0f,0f,-1f),floatArrayOf(0f,.25f,-.85f))
 repeat(5){check(drag.move(Pose(),offsetOrigin,floatArrayOf(0f,0f,-1f))==null)}
 check(drag.move(Pose(),offsetOrigin,floatArrayOf(.2f,0f,-1f))!=null)
 // Distance gain comes from the actual pinch anchor, for either hand and any scene scale.
 for(units in listOf(.5f,1f,2f))for(handX in listOf(-.1f,.1f)){
   val panel=zoom.copy(units=units,pose=Pose(floatArrayOf(0f,0f,-.85f*units)),width=zoom.width*units,height=zoom.height*units)
   val hand=floatArrayOf(handX*units,0f,-.35f*units)
   val pixel=floatArrayOf(0f,0f,-.85f*units)
   drag.begin(panel,Pose(),origin,floatArrayOf(0f,0f,-1f),pixel,hand)
   val handRange=sqrt(hand.sumOf{(it*it).toDouble()}).toFloat()
   check(abs(drag.gain-.85f*units/handRange)<.00001f)
   check(drag.moveHand(Pose(),hand)==null)
   check(drag.moveHand(Pose(),floatArrayOf(hand[0]+.002f*units,hand[1],hand[2]))==null)
   val result=drag.moveHand(Pose(),floatArrayOf(hand[0]+.05f*units,hand[1],hand[2]))!!
   check(abs(result[0]/-result[2]-(.05f*units/handRange))<.00001f)
   check(abs(sqrt(result.sumOf{(it*it).toDouble()}).toFloat()-.85f*units)<.00001f)
   // Hand motion toward the body is not amplified through the viewer.
   for(pull in listOf(.1f,.3f,.6f)){
      val pulled=drag.moveHand(Pose(),floatArrayOf(hand[0],hand[1],hand[2]+pull*units)) ?: continue
      check(pulled[2]<0f && abs(sqrt(pulled.sumOf{(it*it).toDouble()}).toFloat()-.85f*units)<.0001f){"pull=$pull units=$units"}
   }
 }
 val immediate=magnifierGeometry(zoom,Pose(),1f,floatArrayOf(.2f,0f,-.85f),updateMesh=false)
 check(immediate.pose.position[0]>0f && immediate.mesh===zoom.mesh)
 val level=facingMagnifierRotation(movedByRay,Pose(),floatArrayOf(0f,0f,0f,1f))
 check(abs(rotateVector(level,1f,0f,0f)[1])<.00001f)
 drag.clear();check(drag.move(Pose(),origin,floatArrayOf(.5f,0f,-1f))==null)
 drag.begin(zoom,Pose(),origin,floatArrayOf(0f,0f,-1f),rayContact)
 check(drag.move(Pose(),origin,floatArrayOf(0f,0f,-1f))==null)
 val held=WindowMagnification()
 held.update(1,true,false,42,false,false,retain=true)
 check(held.update(601,true,false,42,false,false,retain=true)==42L)
 check(held.update(1000,true,false,null,false,true,retain=true)==42L)
 check(held.update(5000,true,false,null,false,true,retain=true)==42L)
 val magnify=WindowMagnification()
 check(magnify.update(1,true,false,42,false,false)==null)
 check(magnify.update(601,true,false,42,false,false)==42L)
 check(magnify.update(1000,true,false,43,false,false)==42L)
 check(magnify.update(1200,true,false,43,false,true)==42L)
 check(magnify.update(2099,true,false,43,false,true)==42L)
 // A blink neither dismisses the image nor completes a pending dwell.
 check(magnify.update(2500,true,false,null,false,true,validGaze=false)==42L)
 check(magnify.update(3000,true,false,43,false,true)==42L)
 check(magnify.update(3600,true,false,43,false,true)==43L) // Direct switch, no intermediate close.
 check(magnify.update(3700,true,false,42,true,true)==43L)
 check(magnify.update(5500,true,false,42,false,true,hold=true)==43L) // A grab holds presentation.
 check(magnify.update(9100,true,false,null,false,true)==43L)
 check(magnify.update(9600,true,false,null,false,true,validGaze=false)==43L)
 check(magnify.update(10000,true,false,null,false,true)==43L)
 check(magnify.update(11000,true,false,null,false,true)==null) // One second of active distant gaze.
 check(magnify.update(11001,true,false,42,false,false)==null)
 check(magnify.update(11601,true,false,42,false,false)==42L) // Dwell alone, no cooldown.
 check(magnify.update(11602,true,true,42,true,true)==null)

 val routing=PointerControl();routing.hover(0,"GAZE",floatArrayOf(0f,0f,0f),floatArrayOf(0f,0f,0f),2f,2f,1)
 val eye=routing.systemGaze()!!
 check(routing.systemGazeEnabled)
 val recovery=PointerControl()
 recovery.hover(0,"GAZE",floatArrayOf(0f,0f,0f),floatArrayOf(0f,0f,0f),2f,2f,1)
 recovery.nativeManipulation(0,true)
 recovery.choose(true,null,emptyMap(),true,100)
 recovery.clear() // Scene recovery clears coordinates/gesture locks, not the observed OS aiming mode.
 check(recovery.systemGaze()==null && recovery.systemGazeEnabled && !recovery.nativeManipulating)
 val fine=PointerTarget(0,.3f,.4f,floatArrayOf())
 check(recovery.choose(recovery.systemGazeEnabled,fine,emptyMap(),false,101).target===fine)
 check(focusAimContacts(emptyMap(),if(recovery.systemGazeEnabled)fine else null)["GAZE"]===fine)
 recovery.clear(resetAiming=true) // A real lifecycle pause can change the OS input configuration.
 check(!recovery.systemGazeEnabled)

 check(routing.hands(emptySet(),2).isEmpty())
 check(routing.choose(false,eye,emptyMap(),false,2).mode==PointerMode.OFF) // System gaze cannot enable mouse mode.
 check(focusAimContacts(emptyMap(),eye).keys==setOf("GAZE"))
 val manual=mapOf("LEFT" to eye.copy(u=.2f))
 check(focusAimContacts(manual,eye)===manual)
 routing.hover(0,"LEFT",floatArrayOf(0f,0f,0f),floatArrayOf(-.3f,0f,0f),2f,2f,1)
 val retained=routing.hands(setOf("LEFT"),2)
 routing.hover(0,"GAZE",floatArrayOf(0f,0f,0f),floatArrayOf(0f,0f,0f),2f,2f,3)
 check(routing.focusHands(retained).isEmpty()) // A retained mouse beam must not suppress native gaze focus.
 check(routing.choose(false,null,retained,false,3).mode==PointerMode.HAND) // Mouse retains its original behavior.
 routing.hover(0,"LEFT",floatArrayOf(0f,0f,0f),floatArrayOf(-.3f,0f,0f),2f,2f,4)
 check(routing.focusHands(retained).keys==setOf("LEFT"))
 routing.hover(0,"GAZE",floatArrayOf(0f,0f,0f),floatArrayOf(0f,0f,0f),2f,2f,4)
 check(routing.focusHands(retained).isEmpty()) // Distinct events can share a millisecond.
 routing.hover(0,"LEFT",floatArrayOf(0f,0f,0f),floatArrayOf(-.3f,0f,0f),2f,2f,4)
 check(routing.focusHands(retained).keys==setOf("LEFT"))

 routing.hover(0,"GAZE",null,null,2f,2f,5);check(routing.systemGaze()==null)

 check(paneAwareFocusWindow(12L,11L,{true}){13L}==12L)
 check(paneAwareFocusWindow(null,12L,{true}){13L}==12L)
 check(paneAwareFocusWindow(null,12L,{false}){error("Pane gaze leaked to the desktop")}==null)
 check(paneAwareFocusWindow(null,null,{false}){13L}==13L)
 val auto=GazeWindowFocus()
 check(auto.update(0,true,false,42)==null)
 for(t in 50L..200L step 50)check(auto.update(t,true,false,42)==null)
 check(auto.update(250,true,false,42)==42L)
 for(t in 300L..500L step 50)check(auto.update(t,true,false,42)==null)
 check(auto.update(550,true,false,43)==null);check(auto.update(600,true,false,42)==null)
 for(t in 650L..800L step 50)check(auto.update(t,true,false,42)==null)
 check(auto.update(850,true,false,42)==null) // A brief glance elsewhere did not change focus.
 check(auto.update(900,true,true,43)==null)
 check(auto.update(950,true,false,43)==null)
 for(t in 1000L..1150L step 50)check(auto.update(t,true,false,43)==null)
 check(auto.update(1200,true,false,43)==43L)
 check(auto.update(1250,false,false,44)==null)
 check(auto.update(1300,true,false,44)==null)
 check(auto.update(2000,true,false,44)==null) // Tracking/pause gap starts a fresh dwell.
 for(t in 2050L..2200L step 50)check(auto.update(t,true,false,44)==null)
 check(auto.update(2250,true,false,44)==44L)
 check(auto.update(2300,true,false,null)==null)
 val screen=FocusTarget(FocusRect(0f,0f,.5f,1f),"screen")
 val window=FocusTarget(FocusRect(.1f,.2f,.3f,.5f),"screen",42)
 val hover=mapOf("LEFT" to FocusHover(screen,window));val input=FocusGestures()
 val gazeInput=FocusGestures();val gazeHover=mapOf("GAZE" to FocusHover(screen,window))
 gazeInput.update(true,false,mapOf("RIGHT" to FingerPinch(.05f,.05f)),gazeHover)
 gazeInput.update(true,false,mapOf("RIGHT" to FingerPinch(.001f,.05f)),gazeHover)
 check(gazeInput.update(true,false,mapOf("RIGHT" to FingerPinch(.05f,.05f)),gazeHover)==window)

 fun frame(index:Float,middle:Float,enabled:Boolean=true,blocked:Boolean=false)=input.update(enabled,blocked,mapOf("LEFT" to FingerPinch(index,middle)),hover)
 check(frame(.05f,.05f)==null)
 check(frame(.01f,.05f)==null);check(frame(.01f,.05f)==null);check(frame(.05f,.05f)==window)
 check(frame(.05f,.01f)==null);check(frame(.05f,.05f)==screen)
 // The shared aiming context reserves two rays for grabbing in either interaction mode.
 val pointer=PointerControl();val hit=PointerTarget(0,.5f,.5f,floatArrayOf(0f,0f,0f))
 val preview=pointer.choose(false,null,mapOf("LEFT" to hit,"RIGHT" to hit),false,0)
 check(preview.mode.reservesDesktop)
 val panel=hit.copy(spaceKey="shell:42")
 val paneChoice=pointer.choose(false,null,mapOf("LEFT" to panel,"RIGHT" to hit),false,0,
     previewHands=mapOf("RIGHT" to hit))
 check(paneChoice.mode==PointerMode.HAND && paneChoice.target?.spaceKey=="shell:42")
 check(frame(.01f,.05f,blocked=preview.mode.reservesDesktop)==null)
 check(frame(.05f,.05f,blocked=preview.mode.reservesDesktop)==null)
 val single=pointer.choose(false,null,mapOf("LEFT" to hit),false,1)
 check(!single.mode.reservesDesktop)
 check(frame(.01f,.05f,blocked=single.mode.reservesDesktop)==null)
 check(frame(.05f,.05f,blocked=single.mode.reservesDesktop)==window)
 check(pointer.choose(false,null,emptyMap(),true,2).mode.reservesDesktop)
 // A resting index contact does not veto a new middle pinch.
 check(frame(.01f,.05f,false)==null);check(frame(.01f,.01f)==null);check(frame(.01f,.05f)==screen)
 // Opens while blocked rearm normally; no extra wide opening after the block ends.
 check(frame(.05f,.05f,blocked=true)==null);check(frame(.01f,.05f)==null);check(frame(.05f,.05f)==window)
 // A second finger closing during the owned contact upgrades to desktop Reset.
 check(frame(.01f,.05f)==null);check(frame(.01f,.01f)==null);check(frame(.05f,.01f)?.resetDesktop==true)
 check(frame(.01f,.01f)==null);check(frame(.01f,.05f)==null) // Swapping held fingers cannot emit a trailing selection.
 frame(.05f,.05f)
 // Simultaneous contact and middle-first overlap both reset without a hold timer.
 check(frame(.01f,.01f)==null);check(frame(.05f,.05f)?.resetDesktop==true)
 check(frame(.05f,.01f)==null);check(frame(.01f,.01f)==null);check(frame(.01f,.05f)?.resetDesktop==true)
 check(frame(.05f,.05f)==null)
 check(frame(.01f,.01f,blocked=true)==null);check(frame(.05f,.05f)==null)
 val fallback=FocusGestures();fallback.update(true,false,mapOf("RIGHT" to FingerPinch(.05f,.05f)),mapOf("RIGHT" to FocusHover(screen)))
 check(fallback.update(true,false,mapOf("RIGHT" to FingerPinch(.01f,.05f)),mapOf("RIGHT" to FocusHover(screen)))==null)
 check(fallback.update(true,false,mapOf("RIGHT" to FingerPinch(.05f,.05f)),emptyMap())==screen)
 val cross=FocusGestures();cross.update(true,false,mapOf("RIGHT" to FingerPinch(.05f,.05f)),hover)
 check(cross.update(true,false,mapOf("RIGHT" to FingerPinch(.01f,.05f)),hover)==null)
 check(cross.update(true,false,mapOf("RIGHT" to FingerPinch(.05f,.05f)),hover)==window)
 val contactWindow=window.copy(contactU=.17f,contactV=.29f)
 val contact=FocusGestures()
 contact.update(true,false,mapOf("LEFT" to FingerPinch(.05f,.05f)),mapOf("LEFT" to FocusHover(screen,contactWindow)))
 contact.update(true,false,mapOf("LEFT" to FingerPinch(.01f,.05f)),mapOf("LEFT" to FocusHover(screen,contactWindow)))
 check(contact.update(true,false,mapOf("LEFT" to FingerPinch(.05f,.05f)),hover)==contactWindow)
 val profile=PinchThresholds(4f,5f,6f,7f)
 check(profile.valid() && !profile.copy(leftIndexMm=Float.NaN).valid())
 val configured=FocusGestures {profile}
 configured.update(true,false,mapOf("LEFT" to FingerPinch(.05f,.05f)),hover)
 check(configured.update(true,false,mapOf("LEFT" to FingerPinch(.009f,.05f)),hover)==null)
 check(configured.update(true,false,mapOf("LEFT" to FingerPinch(.05f,.05f)),hover)==null) // Default-only contact must not select.
 configured.update(true,false,mapOf("LEFT" to FingerPinch(.003f,.05f)),hover)
 check(configured.update(true,false,mapOf("LEFT" to FingerPinch(.005f,.05f)),hover)==window)
 val mouse=MouseGestures(thresholds={profile});val target=PointerTarget(0,.5f,.5f,floatArrayOf(0f,0f,0f))
 mouse.update(0,true,false,mapOf("LEFT" to FingerPinch(.05f,.05f)),target)
 check(mouse.update(1,true,false,mapOf("LEFT" to FingerPinch(.009f,.05f)),target).click==null)
 check(mouse.update(2,true,false,mapOf("LEFT" to FingerPinch(.05f,.05f)),target).click==null)
 mouse.update(3,true,false,mapOf("LEFT" to FingerPinch(.003f,.05f)),target)
 check(mouse.update(4,true,false,mapOf("LEFT" to FingerPinch(.005f,.05f)),target).click?.button==1)
 val surfacePose=Pose(floatArrayOf(0f,0f,-2f))
 val capturedRay=floatArrayOf(0f,0f,0f) to floatArrayOf(.2f,.05f,-2f)
 check(surfaceInputHit(capturedRay,surfacePose,1f,1f,null)!=null)
 val curvedCapture=MonitorMesh(1f,1f,floatArrayOf(0f,0f,2f))
 check(surfaceInputHit(capturedRay,surfacePose,1f,1f,curvedCapture)!=null)
 val simultaneous=WorkspaceFile(handMouse=true)
 check(simultaneous.focusMode && simultaneous.windowGrabMode && simultaneous.handMouseActive)
 val paused=simultaneous.copy(handsOff=true)
 check(!paused.focusMode && !paused.windowGrabMode && !paused.handMouseActive)
 check(paused.tapToFocus && paused.dragToMove && paused.handMouse)
 // Hands off suppresses both a new fist and an already held fist, but keeps explicit Follow.
 check(simultaneous.fistFollowAllowed(false) && simultaneous.followRequested(false,true,false))
 check(!paused.fistFollowAllowed(false) && !paused.followRequested(false,true,false))
 check(paused.followRequested(true,true,false))
 val reenabled=paused.copy(handsOff=false)
 check(!reenabled.fistFollowAllowed(true) && !reenabled.followRequested(false,true,true))
 check(reenabled.fistFollowAllowed(false) && reenabled.followRequested(false,true,false))
 val dragMouse=MouseGestures(thresholds={profile})
 fun dragAt(at:Long,x:Float,pinched:Boolean)=dragMouse.update(at,true,false,
    mapOf("LEFT" to FingerPinch(if(pinched).002f else .05f,.05f)),target.copy(u=x))
 dragAt(800,.5f,false);dragAt(810,.5f,true)
 check(dragAt(830,.55f,true).dragging)
 check(dragAt(840,.58f,true).target?.u==.58f)
 val otherSpace=target.copy(spaceKey="shell:other",u=.91f)
 val keep=dragMouse.update(845,true,false,mapOf("LEFT" to FingerPinch(.002f,.05f)),otherSpace)
 check(keep.dragging && keep.target?.u==.58f && keep.target?.spaceKey=="desktop")
 check(dragAt(846,.95f,true).target?.u==.95f)
 check(!dragAt(850,.58f,false).dragging)
 val scrollMouse=MouseGestures(thresholds={profile})
 fun scroll(at:Long,y:Float,closed:Boolean=true)=scrollMouse.update(at,true,false,
    mapOf("LEFT" to FingerPinch(.05f,if(closed).002f else .05f,floatArrayOf(0f,y,0f))),target)
 scroll(1000,0f,false);scroll(1010,0f)
 check(scroll(1020,.02f).scroll?.fingers==2)
 for(n in 1..35)scroll(1020L+n*10,.02f)
 val heldScrollY=scroll(1380,.02f).scroll!!.y
 for(n in 1..8)check(abs(scroll(1380L+n*10,.02f+if(n%2==0).00025f else -.00025f).scroll!!.y-heldScrollY)<.002f)
 check(scroll(1500,.02f,false).scroll?.fingers==0)
 val info=WorkspaceInfo(listOf(DesktopOutput("screen",1920,1080,0,0,false,true,3,emptyList()),DesktopOutput("virtual",1920,1080,1920,0,true,false,1,emptyList())),0,emptyList(),8,8000000,60,"",false,windowFocus=true,
  windows=listOf(DesktopWindow(42,100,100,400,400),DesktopWindow(43,0,0,1000,1000)))
 check(info.hover(.05f,.2f)!!.window!!.windowId==42L) // Topmost window wins.
 check(info.hover(.8f,.3f)!!.screen.screen=="virtual")
 check(info.copy(windowFocus=false).hover(.05f,.2f)!!.window==null)
 val focusFromToolbar=toolbarFocusTarget(info.windows.first(),info)!!
 check(focusFromToolbar.windowId==42L && abs(focusFromToolbar.rect.left-100f/3840f)<.00001f)
 check(toolbarFocusTarget(null,info)==null && toolbarFocusTarget(info.windows.first(),null)==null)
 val snapFromToolbar=toolbarSnapMove(42L,DesktopWindow(42L,2200,100,400,400),info,SnapCell(2,2,1,1))!!
 check(snapFromToolbar==WindowMove(42L,2880,540,960,540))
 val primarySnap=toolbarSnapMove(42L,null,info,SnapCell(2,2,0,0))!!
 check(primarySnap==WindowMove(42L,0,0,960,540))
 check(toolbarSnapMove(null,info.windows.first(),info,SnapCell(2,2,0,0))==null)

 checkWindowSelection(info)

 val viewer=Pose(floatArrayOf(2f,1f,3f),floatArrayOf(0f,.70710677f,0f,.70710677f))
 val original=MonitorPlacement("desk","desktop",Pose(),4f,2.5f,0f,3840,2400,60)
 for(spherical in listOf(false,true))for(rect in listOf(floatArrayOf(0f,0f,.5f,1f),floatArrayOf(.8f,.7f,.95f,.9f),floatArrayOf(0f,0f,1f,1f))) {
  val fitted=focusDesktopRegion(original,rect,viewer,.65f,.5f,1.785f,spherical)
  val center=floatArrayOf((fitted.viewCenterU-.5f)*fitted.physicalWidthM,(.5f-fitted.viewCenterV)*fitted.physicalHeightM,0f)
  val eye=viewerInMonitor(viewer.position,fitted.pose.position,fitted.pose.rotation)
  val mesh=if(spherical)MonitorMesh(fitted.physicalWidthM,fitted.physicalHeightM,eye,focus=center.copyOf(2),center=center) else null
  val p=mesh?.project(center) ?: center
  val goal=viewerInMonitor(viewer.position,fitted.pose.position,fitted.pose.rotation)
  check(abs(p[0]-goal[0])<.0001f && abs(p[1]-goal[1])<.0001f && abs(goal[2]-p[2]-ViewLayers.DesktopDistanceM*1.785f)<.0001f)
  if(mesh!=null) {
   val selected=sphericalViewFocus(mesh,floatArrayOf(0f,0f,-1f))!!
   check(abs(selected[0]-center[0])<.001f && abs(selected[1]-center[1])<.001f)
  }
  for(u in listOf(rect[0],rect[2]))for(v in listOf(rect[1],rect[3])) {
   val flat=floatArrayOf((u-.5f)*fitted.physicalWidthM,(.5f-v)*fitted.physicalHeightM,0f)
   val p=mesh?.project(flat) ?: flat;val depth=eye[2]-p[2]
   check(depth>0 && abs(atan2(p[0]-eye[0],depth))<=Math.toRadians(18.0).toFloat()+.003f && abs(atan2(p[1]-eye[1],depth))<=Math.toRadians(12.0).toFloat()+.003f)
  }
  check(fitted.pixelWidth==original.pixelWidth && fitted.pixelHeight==original.pixelHeight)
 }
 // The focused rectangle must stay inside the authored Reset footprint, even after repeated focus.
 val authored=original.copy(pose=Pose(floatArrayOf(0f,0f,-2f)),physicalWidthM=.8f,physicalHeightM=.5f)
 val smallRect=floatArrayOf(.2f,.3f,.6f,.7f)
 for(spherical in listOf(false,true)) {
  val first=focusDesktopRegion(authored,smallRect,Pose(),.65f,.5f,1f,spherical,authored.pose)
  val again=focusDesktopRegion(first,smallRect,Pose(),.65f,.5f,1f,spherical,authored.pose,authored)
  check(abs(first.physicalWidthM*.4f-authored.physicalWidthM)<.0001f)
  check(first.physicalHeightM*.4f<=authored.physicalHeightM+.0001f)
  check(abs(first.physicalWidthM-again.physicalWidthM)<.0001f && abs(first.physicalHeightM-again.physicalHeightM)<.0001f)
 }
 val deskOutput=DesktopOutput("panels",1920,1080,0,0,false,true,2,emptyList())
 val work=windowWorkArea(deskOutput,listOf(DesktopWindow(1,0,1030,1920,50,true),
    DesktopWindow(2,0,0,44,1030,true),DesktopWindow(3,200,200,800,280,false)))
 check(work.contentEquals(intArrayOf(44,0,1876,1030)))
 val retainedGrid=HoverToolbarState(highlightMs=0,openMs=0,closeMs=100)
 val gridOwner=ToolbarTarget.Window(99)
 retainedGrid.update(0,gridOwner,null,false,false)
 retainedGrid.update(1,gridOwner,gridOwner,false,false)
 check(retainedGrid.open==gridOwner)
 retainedGrid.update(500,null,null,true,true)
 check(retainedGrid.open==gridOwner)
 retainedGrid.update(700,null,null,false,false)
 check(retainedGrid.open==null)
 val span=windowGridCell(1,100,50,1001,701,3,2,1,0,2,1)
 check(span.x==433 && span.y==50 && span.width==668 && span.height==701)
 val home=Pose(floatArrayOf(1.1f,.4f,-1.6f))
 val atHome=focusDesktopRegion(original,floatArrayOf(.7f,.2f,.9f,.6f),Pose(),.65f,.5f,1f,false,home)
 val point=transformPoint(atHome.pose,floatArrayOf((atHome.viewCenterU-.5f)*atHome.physicalWidthM,
    (.5f-atHome.viewCenterV)*atHome.physicalHeightM,0f))
 check(distance(point,home.position)<.0001f && atHome.freePose)
 println("PASS shared pinch edges, window/screen selection, disabled/blocked behavior, topmost window, fallback, spacing and selected-region fitting in flat/spherical modes")
}
"""
)
run_check("FocusInteractionCheck", code)
