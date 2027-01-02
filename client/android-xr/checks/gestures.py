#!/usr/bin/env python3
"""Run the production gesture controller/math on the JVM without Android/Gradle.

Pass the Gradle lib directory containing kotlin-compiler-embeddable and kotlin-stdlib.
Only platform input/value types are substituted; gesture functions load from complete source files.
"""

from kotlin_harness import production, run_check

platform = """
internal class TestState<T>(var value: T) {
    operator fun getValue(owner: Any?, property: kotlin.reflect.KProperty<*>) = value
    operator fun setValue(owner: Any?, property: kotlin.reflect.KProperty<*>, next: T) { value = next }
}
internal fun <T> mutableStateOf(value: T) = TestState(value)
internal data class Pose(val position: FloatArray, val rotation: FloatArray = floatArrayOf(0f,0f,0f,1f))
internal data class MonitorPlacement(val pose: Pose, val physicalWidthM: Float = 0.8f, val physicalHeightM: Float = 0.45f)
internal data class WorkspaceFile(val activeLayout: String="Desk",val layouts: Map<String,List<MonitorPlacement>> = emptyMap())
internal data class Vector3(val x: Float, val y: Float, val z: Float)
internal data class VideoCutout(val planes: List<List<Float>>)
internal class MagnifiedWindow
internal class PixelDensity { fun convertPixelsToMeters(x: Float) = x / 1000f }
internal class InputEvent { enum class Action { DOWN, MOVE, UP, CANCEL }; enum class Source { HANDS, GAZE_AND_GESTURE } }
internal data class SpatialInputEvent(val pointerType: String, val action: InputEvent.Action, val hitPosition: Vector3?, val source: InputEvent.Source = InputEvent.Source.HANDS, val timestamp:Long=0L)
internal object Log { val entries=mutableListOf<String>();fun i(tag: String, message: String) {entries.add("$tag $message")} }
internal class ScreenPresentation
"""
sources = production(
    "MonitorMesh.kt",
    "MeshBlocks.kt",
    "MonitorRayHit.kt",
    "ViewProjection.kt",
    "ViewerGeometry.kt",
    "TrackingGuard.kt",
    "PinchPolicy.kt",
    "MouseGestures.kt",
    "PinchFrameBuffer.kt",
    "GrabGuide.kt",
    "PointerControl.kt",
    "PalmMenuLayout.kt",
    "PalmCustomLayout.kt",
    "PalmContact.kt",
    "FistGesture.kt",
    "PalmOpening.kt",
    "GrabTracking.kt",
    "HandRays.kt",
    "GrabPlacement.kt",
    "TwoHandState.kt",
    "SubmittedDesktop.kt",
    "DesktopSurfaceInteraction.kt",
    "NativeHitPosition.kt",
    "PoseMath.kt",
    "VectorMath.kt",
)
checks = """
private fun near(a: FloatArray, b: FloatArray) { check(distance(a,b) < 0.0001f) { "${a.contentToString()} != ${b.contentToString()}" } }
private fun point(m: MonitorPlacement, local: FloatArray, scale: Float = 1f) = transformPoint(m.pose, local, scale)
private fun checkPalmOpening() {
    val opening=PalmOpening()
    var looked=false
    var asked=0
    fun choose(now:Long,host:String?,vararg palms:String)=
        opening.choose(palms.associateWith{it},host,now){asked++;looked}
    check(choose(5,null,"LEFT")==null)
    check(choose(25,null,"LEFT")==null && asked==2) // A refused palm is asked again.
    looked=true
    check(choose(45,null,"LEFT")=="LEFT")
    opening.shown("LEFT",45)
    // The wearer now looks at the menu. The palm keeps it, and brings it back after a short gap.
    looked=false
    asked=0
    check(choose(65,"LEFT","RIGHT","LEFT")=="LEFT" && asked==0)
    check(choose(900,null,"LEFT")=="LEFT" && asked==0)
    check(choose(900,null,"RIGHT")==null && asked==1) // Another hand opens it anew.
    check(choose(1046,null,"LEFT")==null && asked==2)
    check(choose(1046,null)==null)
}
private fun checkPalmEditing() {
    val page = PalmPage.MAIN
    val layout = PalmCustomLayout.defaults(page)
    val reset = layout.buttons(page).first { it.action == PalmAction.RESET }
    fun drop(item: PalmDragItem, dx: Float, dy: Float, button: PalmButton? = null) =
        layout.dropped(page, item, button, dx, dy)
    // A dropped button snaps to the grid and stays on the page. An occupied place changes nothing.
    val corner = drop(PalmDragItem.Button(PalmAction.RESET), -1f, -1f, reset)!!
    check(corner.positions == mapOf(PalmAction.RESET to PalmGridPoint(1, 1)))
    val settings = layout.buttons(page).first { it.action == PalmAction.SETTINGS }
    val onto = drop(
        PalmDragItem.Button(PalmAction.RESET),
        (settings.x - reset.x) * PalmMenuLayout.widthM,
        (settings.y - reset.y) * PalmMenuLayout.heightM(page),
        reset,
    )
    check(onto == layout)
    val label = layout.labels[0]
    val moved = drop(PalmDragItem.Label(label.point), PalmGridM, 0f)!!
    check(moved.labels.count { it.text == label.text } == 1 &&
        PalmMenuLabel(PalmGridPoint(label.point.column + 1, label.point.row), label.text) in moved.labels)
    val other = layout.labels[1].point
    check(drop(PalmDragItem.Label(label.point), other.x - label.point.x, other.y - label.point.y) == null)
    // Free points run out without repeating one.
    var filled = layout
    val used = mutableSetOf<PalmGridPoint>()
    while (true) {
        val point = filled.freePoint(page) ?: break
        check(used.add(point) && layout.itemAt(page, point.x / PalmMenuLayout.widthM, point.y / PalmMenuLayout.heightM(page)) !is PalmDragItem.Button)
        filled = filled.label(point, "x")
    }
    check(used.isNotEmpty())
}

fun main() {
    checkPalmEditing()
    checkPalmOpening()
    for(page in PalmPage.entries){
        val buttons=PalmMenuLayout.buttons(page)
        check(buttons.count{it.action==PalmAction.RESET_SUPPORT}==1){"reset support on $page"}
        for(i in buttons.indices)for(j in 0 until i){
            val a=buttons[i];val b=buttons[j]
            check(a.x>=b.x+b.w || b.x>=a.x+a.w || a.y>=b.y+b.h || b.y>=a.y+a.h){"${a.action} overlaps ${b.action} on $page"}
        }
    }
    check(PalmAction.RESET_SUPPORT in PalmMenuLayout.sharedActions && PalmAction.RESET in PalmMenuLayout.sharedActions)
    check(PalmMenuLayout.buttons(PalmPage.MAIN).any{it.action==PalmAction.PANELS} && PalmAction.PANELS !in PalmMenuLayout.layoutActions)
    val custom=PalmCustomLayout(emptyMap(),emptyList())
    val movedButton=custom.move(PalmPage.MAIN,PalmAction.RESET,PalmGridPoint(1,7))
    check(movedButton.positions[PalmAction.RESET]==PalmGridPoint(1,7))
    check(movedButton.move(PalmPage.MAIN,PalmAction.SETTINGS,PalmGridPoint(1,7))===movedButton)
    val customized= movedButton.label(PalmGridPoint(2,3),"Navigation")
    check(customized.labels.single().point==PalmGridPoint(2,3))
    check(customized.label(PalmGridPoint(2,3),"").labels.isEmpty())
    val edited=PalmPanelState("LEFT",Pose(floatArrayOf(0f,0f,-1f)),customLayout=customized)
    val reset=edited.buttons.first{it.action==PalmAction.RESET}
    check(kotlin.math.abs((reset.x+reset.w/2)*edited.widthM-PalmMenuLayout.cellM/2)<.00001f)
    check(customized.itemAt(PalmPage.MAIN,reset.x+reset.w/2,reset.y+reset.h/2)==PalmDragItem.Button(PalmAction.RESET))
    val label=customized.labels.single()
    check(customized.itemAt(PalmPage.MAIN,label.point.x/edited.widthM,label.point.y/edited.heightM)==PalmDragItem.Label(label.point))
    check(customized.itemAt(PalmPage.MAIN,label.point.x/edited.widthM,(label.point.y+.8f*PalmMenuLayout.cellM)/edited.heightM)!=PalmDragItem.Label(label.point))
    val l = floatArrayOf(-0.21f,0.06f,0f); val r = floatArrayOf(0.19f,-0.04f,0f)
    val initial = MonitorPlacement(Pose(floatArrayOf(0.4f,0.2f,-1.3f), normalize4(floatArrayOf(0.2f,0.3f,0.1f,0.9f))))
    fun event(side: String, action: InputEvent.Action, hit: FloatArray? = null,timestamp:Long=0L) = SpatialInputEvent(side,action,hit?.let{Vector3(it[0]*1000,it[1]*1000,0f)},timestamp=timestamp)
    val tracking = GrabTracking().apply {
        points["HEAD"] = floatArrayOf(0f,0f,0f)
        points["LEFT"] = floatArrayOf(-0.1f,0f,-0.4f)
        points["RIGHT"] = floatArrayOf(0.1f,0f,-0.4f)
        pinched.addAll(listOf("LEFT","RIGHT"))
    }
    Log.entries.clear()
    val missedDown=TwoHandState()
    val unconfirmed=GrabTracking().apply {
        points["LEFT"]=floatArrayOf(-.1f,0f,-.4f);points["RIGHT"]=floatArrayOf(.1f,0f,-.4f)
        pinched.add("RIGHT");nowMs=9
    }
    missedDown.onEvent(event("LEFT",InputEvent.Action.DOWN,l,timestamp=1234L),initial,PixelDensity(),unconfirmed)
    check(Log.entries.any{it.contains("native down rejected reason=pinch-not-confirmed") && it.contains("eventTime=1234") && it.contains("sampleAt=9")})
    Log.entries.clear()
    val tracedGrab=TwoHandState()
    tracedGrab.traceAcquisition(0,10L,"ready=true","leftHoverAgeMs=3")
    tracedGrab.traceAcquisition(0,11L,"ready=true","leftHoverAgeMs=4")
    check(Log.entries.size==1 && Log.entries.single().contains("leftHoverAgeMs=3"))
    val timeoutTracking=GrabTracking().apply {
        points["HEAD"]=floatArrayOf(0f,0f,0f)
        points["LEFT"]=floatArrayOf(-.1f,0f,-.4f);points["RIGHT"]=floatArrayOf(.1f,0f,-.4f)
        pinched.addAll(listOf("LEFT","RIGHT"));nowMs=10
    }
    val timeoutGrab=TwoHandState()
    timeoutGrab.acquire("LEFT",l,initial,timeoutTracking,null)
    timeoutGrab.acquire("RIGHT",r,initial,timeoutTracking,null)
    check(timeoutGrab.engaged)
    timeoutTracking.points.remove("RIGHT");timeoutTracking.nowMs=130
    timeoutGrab.advance(timeoutTracking,initial)
    check(Log.entries.any{it.contains("pair cancelled reason=tracking-sample-timeout") && it.contains("heldSides=LEFT,RIGHT")})
    val startL = tracking.points.getValue("LEFT").copyOf(); val startR = tracking.points.getValue("RIGHT").copyOf()
    fun guides(grab: TwoHandState, monitor: MonitorPlacement) {
        val guide = grab.guide ?: error("Missing active guide")
        check(guide.corners.size == 4 && guide.contacts.size == 2 && guide.pinches.size == 2)
        for ((i, local) in listOf(l,r).withIndex()) {
            near(guide.pinches[i],tracking.points.getValue(if(i==0) "LEFT" else "RIGHT"))
            near(guide.contacts[i],point(monitor,local,monitor.physicalWidthM / initial.physicalWidthM))
            val u = local[0] / initial.physicalWidthM + 0.5f
            val v = 0.5f - local[1] / initial.physicalHeightM
            val top = subtract(guide.corners[1],guide.corners[0]).map{it*u}.toFloatArray()
            val down = subtract(guide.corners[3],guide.corners[0]).map{it*v}.toFloatArray()
            near(add(add(guide.corners[0],top),down),guide.pinches[i])
            check(kotlin.math.abs(screenLocal(monitor.pose,guide.contacts[i])[2]) < 0.00001f)
        }
    }
    fun lock(grab: TwoHandState, screen: MonitorPlacement = initial, localL: FloatArray = l, localR: FloatArray = r) {
        grab.onEvent(event("LEFT",InputEvent.Action.DOWN,localL),screen,PixelDensity(),tracking)
        grab.onEvent(event("RIGHT",InputEvent.Action.DOWN,localR),screen,PixelDensity(),tracking)
    }
    val owners=PointerControl()
    owners.nativeManipulation(0,true);owners.nativeManipulation(1,true)
    owners.nativeManipulation(0,false);check(owners.nativeManipulating)
    owners.clearMonitor(1);check(!owners.nativeManipulating)
    val control=PointerControl()
    val gaze=PointerTarget(0,.9f,.9f,floatArrayOf(.3f,-.1f,0f))
    check(control.choose(false,gaze,emptyMap(),false).mode == PointerMode.OFF)
    check(control.choose(true,gaze,emptyMap(),false).target === gaze)
    control.hover(0,"LEFT",l,l,.8f,.45f)
    val one=control.hands(setOf("LEFT","RIGHT"))
    check(control.choose(true,gaze,one,false).mode == PointerMode.HAND)
    check(control.choose(false,gaze,one,false).mode == PointerMode.HAND)
    check(control.choose(true,gaze,one,false).target!!.u != gaze.u)
    control.hover(0,"RIGHT",r,r,.8f,.45f)
    check(control.choose(true,gaze,mapOf("LEFT" to PointerTarget(0,.5f,.5f,l),"RIGHT" to PointerTarget(1,.5f,.5f,r)),false).mode==PointerMode.HAND)
    check(handPreviewMonitor(mapOf("LEFT" to PointerTarget(0,.5f,.5f,l),"RIGHT" to PointerTarget(1,.5f,.5f,r)))==null)
    check(!PinchThresholds.Default.indexClosed("LEFT",.04f) && !PinchThresholds.Default.indexClosed("RIGHT",.04f))
    check(PinchThresholds.Default.indexClosed("LEFT",PinchThresholds.Default.indexMetres("LEFT")) && PinchThresholds.Default.indexClosed("RIGHT",PinchThresholds.Default.indexMetres("RIGHT")))
    val two=control.hands(setOf("LEFT","RIGHT"))
    check(control.choose(true,gaze,two,false) == PointerChoice(PointerMode.PREVIEW))
    check(control.choose(true,gaze,one,true) == PointerChoice(PointerMode.GRAB))
    check(control.choose(true,gaze,one,false,10).target == null)
    check(control.choose(true,gaze,one,false,200).mode == PointerMode.HAND)
    control.hover(0,"LEFT",null,null,.8f,.45f,10)
    check(control.hands(setOf("LEFT","RIGHT"),50).size == 2)
    check(control.hands(setOf("LEFT","RIGHT"),100).size == 1)
    check(control.hands(setOf("RIGHT"),100).size == 1)
    control.hover(1,"RIGHT",r,r,.8f,.45f)
    control.hover(0,"RIGHT",null,null,.8f,.45f)
    check(control.hands(setOf("RIGHT")).getValue("RIGHT").monitor == 1)
    control.hover(1,"RIGHT",floatArrayOf(Float.NaN,0f,0f),floatArrayOf(Float.NaN,0f,0f),.8f,.45f)
    check(control.hands(setOf("RIGHT")).isEmpty())
    check(control.choose(true,null,emptyMap(),false).target == null)
    control.hover(0,"LEFT",l,l,.8f,.45f,200)
    check(control.hands(emptySet(),220).size == 1)
    check(control.hands(emptySet(),300).isEmpty())
    val still=HandAimPose(floatArrayOf(0f,0f,0f),floatArrayOf(0f,0f,0f,1f))
    val idle=PointerControl()
    idle.hands(setOf("LEFT"),0,mapOf("LEFT" to still))
    idle.hover(0,"LEFT",l,l,.8f,.45f,0)
    idle.hover(0,"LEFT",null,null,.8f,.45f,10)
    check(idle.hands(setOf("LEFT"),3_600_000,mapOf("LEFT" to still)).size==1)
    check(idle.hands(setOf("LEFT"),3_600_020,mapOf("LEFT" to still.copy(position=floatArrayOf(.03f,0f,0f)))).isEmpty())
    idle.hands(setOf("LEFT"),0,mapOf("LEFT" to still))
    idle.hover(0,"LEFT",l,l,.8f,.45f,0)
    idle.hover(0,"LEFT",null,null,.8f,.45f,10)
    check(idle.hands(setOf("LEFT"),100,mapOf("LEFT" to still.copy(rotation=floatArrayOf(0f,.1f,0f,.9949874f)))).isEmpty())
    val gazeOrigin=floatArrayOf(0f,0f,0f)
    val forward=floatArrayOf(0f,0f,-1f)
    val flat=SubmittedDesktop(Pose(floatArrayOf(0f,0f,-1f)),.8f,.45f,null)
    val sphere=MonitorMesh(flat.width,flat.height,floatArrayOf(0f,0f,1f))
    for(desktop in listOf(flat,flat.copy(mesh=sphere))){
        val gazeCenter=gazePointerTarget(gazeOrigin,forward,mapOf(0 to desktop))!!
        check(kotlin.math.abs(gazeCenter.u-.5f)<.00001f && kotlin.math.abs(gazeCenter.v-.5f)<.00001f)
        check(gazePointerTarget(gazeOrigin,floatArrayOf(1f,0f,-1f),mapOf(0 to desktop))==null)
    }
    check(gazePointerTarget(gazeOrigin,forward,emptyMap())==null)
    val firstEye=PointerTarget(0,.25f,.125f,floatArrayOf(0f,0f,0f))
    val otherEye=firstEye.copy(u=.75f,v=.375f)
    val otherMonitor=firstEye.copy(monitor=1,u=1f,v=1f)
    check(binocularDesktopTarget(listOf(firstEye,otherMonitor,otherEye))==firstEye.copy(u=.5f,v=.25f))
    check(binocularDesktopTarget(listOf(otherMonitor))==otherMonitor)
    check(binocularDesktopTarget(emptyList())==null)
    check(desktopGazeDepth(gazeOrigin,firstEye,flat)==1f)
    near(flat.pointerWorldPoint(firstEye),floatArrayOf(-.2f,.16875f,-1f))
    val curvedDesktop=flat.copy(mesh=sphere)
    val curvedPoint=curvedDesktop.pointerWorldPoint(firstEye)
    near(curvedPoint,transformPoint(flat.pose,sphere.project(floatArrayOf(-.2f,.16875f,0f),onTriangles=true)))


    val preview=previewGrabGuide(initial,l,r,tracking,null)!!
    near(preview.pinches[0],startL); near(preview.pinches[1],startR)
    for(desktop in listOf(flat,flat.copy(mesh=sphere))){
        val left=PointerTarget(0,.25f,.5f,l)
        val right=PointerTarget(0,.75f,.5f,r)
        val guide=previewGrabGuide(initial.copy(physicalWidthM=.01f),desktop,left,right,tracking)!!
        for((i,local) in listOf(floatArrayOf(-.2f,0f,0f),floatArrayOf(.2f,0f,0f)).withIndex()){
            near(guide.contacts[i],transformPoint(desktop.pose,desktop.mesh?.project(local,onTriangles=true) ?: local))
        }
    }
    val huge=initial.copy(physicalWidthM=20f,physicalHeightM=12.5f)
    check(grabContactsSeparated(huge,l,r,tracking,null))
    check(!grabContactsSeparated(huge,l,l,tracking,null))
    val delayed=TwoHandState();lock(delayed)
    tracking.nowMs=250
    check(delayed.advance(tracking,initial)!=null && delayed.engaged) // A busy UI tick is not lost tracking.
    tracking.nowMs=0
    val unpinched=TwoHandState();tracking.pinched.clear();lock(unpinched);check(!unpinched.busy)
    tracking.pinched.addAll(listOf("LEFT","RIGHT"))
    val recovered=TwoHandState()
    recovered.onEvent(event("LEFT",InputEvent.Action.DOWN,l),huge,PixelDensity(),tracking)
    check(!recovered.engaged)
    recovered.acquire("LEFT",l,huge,tracking,null)
    recovered.acquire("RIGHT",r,huge,tracking,null)
    check(recovered.engaged && recovered.advance(tracking,huge)!=null)
    check(previewGrabGuide(huge,l,r,tracking,null)!=null)
    val grab = TwoHandState(); lock(grab); check(grab.engaged)
    for(i in preview.corners.indices) near(preview.corners[i],grab.guide!!.corners[i])
    check(previewGrabGuide(initial,l,l,tracking,null) == null)
    val locked = grab.advance(tracking,initial)!!
    near(locked.pose.position,initial.pose.position)
    near(point(locked,l),point(initial,l)); near(point(locked,r),point(initial,r))
    guides(grab,locked)
    val dynamicGrabMesh=MonitorMesh(locked.physicalWidthM,locked.physicalHeightM,floatArrayOf(.3f,.1f,1.2f),focus=floatArrayOf(.2f,.1f))
    val projectedGuide=grab.displayGuide(locked,dynamicGrabMesh)!!
    near(projectedGuide.contacts[0],transformPoint(locked.pose,dynamicGrabMesh.project(l,onTriangles=true)))
    near(projectedGuide.contacts[1],transformPoint(locked.pose,dynamicGrabMesh.project(r,onTriangles=true)))
    near(grab.guide!!.contacts[0],point(locked,l)) // Predicted display does not alter the rigid control state.
    val gain = distance(l,r) / distance(startL,startR)
    val align = quaternionBetween(subtract(startR,startL),subtract(point(initial,r),point(initial,l)))
    val delta = floatArrayOf(0.05f,-0.04f,-0.08f)
    tracking.points["LEFT"] = add(startL,delta); tracking.points["RIGHT"] = add(startR,delta)
    tracking.nowMs = 60
    val moved = grab.advance(tracking,locked)!!
    val expectedDelta = rotateVector(align,delta[0]*gain,delta[1]*gain,delta[2]*gain)
    near(moved.pose.position,add(initial.pose.position,expectedDelta))
    guides(grab,moved)
    check(distance(moved.pose.position,initial.pose.position) > distance(delta,floatArrayOf(0f,0f,0f))*1.9f)
    // Independent depth on either hand maps both corresponding pixels exactly, not just the center.
    val dl = floatArrayOf(-0.03f,0.04f,-0.1f); val dr = floatArrayOf(0.04f,-0.02f,0.08f)
    tracking.points["LEFT"] = add(startL,dl); tracking.points["RIGHT"] = add(startR,dr)
    tracking.nowMs = 120
    val tilted = grab.advance(tracking,moved)!!
    val scale = tilted.physicalWidthM / initial.physicalWidthM
    guides(grab,tilted)
    near(point(tilted,l,scale),add(point(initial,l),rotateVector(align,dl[0]*gain,dl[1]*gain,dl[2]*gain)))
    near(point(tilted,r,scale),add(point(initial,r),rotateVector(align,dr[0]*gain,dr[1]*gain,dr[2]*gain)))
    // DEFAULT UP must release too; MOVE while raised cannot resurrect a grab.
    // Native UP waits for the 120 ms two-hand pinch grace before the pair ends.
    tracking.pinched.clear()
    grab.onEvent(event("DEFAULT",InputEvent.Action.UP),tilted,PixelDensity(),tracking)
    check(grab.engaged)
    tracking.nowMs = 240
    check(grab.advance(tracking,tilted) == null); check(!grab.engaged); check(!grab.busy); check(grab.guide == null)
    grab.onEvent(event("LEFT",InputEvent.Action.MOVE,l),initial,PixelDensity(),tracking)
    check(!grab.engaged)
    tracking.points["LEFT"] = startL; tracking.points["RIGHT"] = startR
    tracking.nowMs = 0
    tracking.pinched.addAll(listOf("LEFT","RIGHT"))
    lock(grab); check(grab.engaged)
    // Missing raw joints freezes immediately and permanently cancels after 120ms.
    tracking.points.remove("LEFT"); tracking.nowMs = 80
    check(grab.advance(tracking,initial) == null); check(grab.engaged)
    tracking.nowMs = 121
    check(grab.advance(tracking,initial) == null); check(!grab.engaged); check(!grab.blocksNative); check(grab.guide == null)
    grab.onEvent(event("LEFT",InputEvent.Action.MOVE,l),initial,PixelDensity(),tracking); check(!grab.engaged)
    tracking.points["LEFT"] = startL
    // Both hands must open, followed by a new pair of DOWNs, to rearm after lost tracking.
    tracking.pinched.clear(); grab.advance(tracking,initial); check(!grab.blocksNative)
    tracking.pinched.addAll(listOf("LEFT","RIGHT")); lock(grab); check(grab.engaged)
    // A physical release must end it even if UP was lost.
    tracking.nowMs = 221; tracking.pinched.remove("LEFT"); check(grab.advance(tracking,initial) == null)
    tracking.nowMs = 341; check(grab.advance(tracking,initial) == null); check(!grab.engaged)
    // Contacts too close or physical hands too close never enter the transform.
    val close = TwoHandState()
    tracking.nowMs = 300; tracking.pinched.addAll(listOf("LEFT","RIGHT"))
    lock(close,initial,floatArrayOf(0f,0f,0f),floatArrayOf(0.03f,0f,0f))
    check(!close.engaged); check(!close.blocksNative); check(close.guide == null)
    close.onEvent(event("RIGHT",InputEvent.Action.MOVE,r),initial,PixelDensity(),tracking)
    check(!close.engaged)
    val closeHands = TwoHandState(); tracking.points["RIGHT"] = add(startL,floatArrayOf(0.03f,0f,0f))
    lock(closeHands); check(!closeHands.engaged)
    // Do not accept a single stale held hand after a pair ends; both must release.
    tracking.points["RIGHT"] = startR
    val fresh = TwoHandState(); lock(fresh); check(fresh.engaged)
    tracking.pinched.remove("LEFT")
    fresh.onEvent(event("LEFT",InputEvent.Action.UP),initial,PixelDensity(),tracking)
    check(fresh.engaged)
    tracking.nowMs += 120
    check(fresh.advance(tracking,initial) == null); check(!fresh.engaged)
    fresh.onEvent(event("LEFT",InputEvent.Action.DOWN,l),initial,PixelDensity(),tracking)
    check(!fresh.engaged)
    tracking.pinched.remove("RIGHT")
    fresh.onEvent(event("RIGHT",InputEvent.Action.UP),initial,PixelDensity(),tracking)
    tracking.pinched.addAll(listOf("LEFT","RIGHT"))
    lock(fresh); check(fresh.engaged)
    // A large tracking discontinuity must cancel rather than fling the monitor.
    tracking.points["LEFT"] = add(startL,floatArrayOf(1f,0f,0f))
    check(fresh.advance(tracking,initial) == null); check(!fresh.engaged)
    // Carry the span continuously through a full 360-degree turn in depth.
    val a = floatArrayOf(-0.2f,0f,0f); val b = floatArrayOf(0.2f,0f,0f)
    var monitor = MonitorPlacement(Pose(floatArrayOf(0f,0f,-1f)))
    for (degrees in 0..360 step 5) {
        val rad = Math.toRadians(degrees.toDouble()); val end = floatArrayOf((0.4*kotlin.math.cos(rad)).toFloat(),0f,(0.4*kotlin.math.sin(rad)).toFloat())
        val t1 = floatArrayOf(-end[0]/2,0f,-1-end[2]/2); val t2 = floatArrayOf(end[0]/2,0f,-1+end[2]/2)
        val next = placeGrabbed(a,b,t1,t2,monitor.pose.rotation,0.8f,0.45f,monitor)!!
        near(point(next,a),t1); near(point(next,b),t2)
        val oldUp = rotateVector(monitor.pose.rotation,0f,1f,0f); val newUp = rotateVector(next.pose.rotation,0f,1f,0f)
        check(distance(oldUp,newUp) < 0.1f); monitor = next
    }
    // A scaled/rotated Compose root must not gear down physical hand displacement.
    for (rootScale in listOf(0.2f, 0.5f, 2f)) {
        val rootRotation = normalize4(floatArrayOf(0.1f,-0.3f,0.2f,0.9f))
        val rootPose = Pose(floatArrayOf(0.8f,-0.5f,1.2f),rootRotation)
        val physicalDelta = floatArrayOf(0.11f,-0.07f,-0.21f)
        val rootDelta = screenLocal(Pose(floatArrayOf(0f,0f,0f),rootRotation),physicalDelta).map { it / rootScale }.toFloatArray()
        val start = MonitorPlacement(Pose(floatArrayOf(0f,0f,-1.2f)))
        val tl = add(point(start,a), rootDelta); val tr = add(point(start,b),rootDelta)
        val moved = placeGrabbed(a,b,tl,tr,start.pose.rotation,start.physicalWidthM,start.physicalHeightM,start)!!
        near(subtract(transformPoint(rootPose,moved.pose.position,rootScale), transformPoint(rootPose,start.pose.position,rootScale)),physicalDelta)
    }
    // No size cap may prevent a held pixel following its target.
    val large = MonitorPlacement(Pose(floatArrayOf(0f,0f,-1f)))
    val bigLeft = floatArrayOf(-1.2f,0.4f,-1.5f); val bigRight = floatArrayOf(1.2f,0.4f,-1.5f)
    val expanded = placeGrabbed(a,b,bigLeft,bigRight,large.pose.rotation,large.physicalWidthM,large.physicalHeightM,large)!!
    near(point(expanded,a,expanded.physicalWidthM / large.physicalWidthM),bigLeft)
    near(point(expanded,b,expanded.physicalWidthM / large.physicalWidthM),bigRight)
    // A biased runtime joint orientation must not tilt a flat anatomical palm plane.
    val flatNormal = palmNormal(floatArrayOf(0f,0f,0f),floatArrayOf(0f,0.09f,0f),floatArrayOf(-0.04f,0.08f,0f),floatArrayOf(0.04f,0.07f,0f),floatArrayOf(-0.2f,0f,0.98f))
    near(flatNormal,floatArrayOf(0f,0f,1f))
    val wrist = floatArrayOf(0f,0f,0f); val palm = floatArrayOf(0f,0.05f,0f)
    check(!firmFist(wrist,palm,List(4){floatArrayOf(0f,0.115f,0.025f)},0.1f))
    check(openPalm(wrist,List(4){floatArrayOf(0f,0.145f,0.025f)},0.1f))
    check(!openPalm(wrist,List(4){floatArrayOf(0f,0.07f,0.02f)},0.1f))
    check(firmFist(wrist,palm,List(4){floatArrayOf(0f,0.07f,0.02f)},0.1f))
    check(!firmFist(wrist,palm,List(3){floatArrayOf(0f,0.07f,0.02f)} + listOf(floatArrayOf(0f,0.15f,0f)),0.1f))
    val eye = floatArrayOf(0.2f,0.1f,0f)
    val contact = floatArrayOf(0.8f,-0.3f,-2f)
    val visible = visibleGrabContact(contact,eye,0.5f)
    check(kotlin.math.abs(distance(contact,visible) - 0.004f) < 0.000001f)
    near(normalize3(subtract(visible,eye)),normalize3(subtract(contact,eye)))
    check(distance(visible,eye) < distance(contact,eye))
    near(visibleGrabContact(contact,null,1f),contact)
    val foreground=foregroundGuidePoint(contact,eye,1f,1f)
    check(distance(foreground,eye)<1f)
    near(normalize3(subtract(foreground,eye)),normalize3(subtract(contact,eye)))
    near(visiblePaneBeamContact(contact,eye,.5f,null),visible)
    near(visiblePaneBeamContact(contact,eye,.5f,3f),visible)
    val clearedOverlap=visiblePaneBeamContact(contact,eye,.5f,1f)
    check(abs(distance(clearedOverlap,eye)-.996f)<.00001f)
    near(normalize3(subtract(clearedOverlap,eye)),normalize3(subtract(contact,eye)))

    // Every sampled point is on a viewer-centered sphere; image pixels remain invertible.
    for (eye in listOf(floatArrayOf(0f,0f,1.2f), floatArrayOf(.4f,-.3f,.8f), floatArrayOf(-.7f,.2f,2.4f))) {
        val mesh = MonitorMesh(1.8f,1.1f,eye)
        for (i in mesh.positions.indices step 3) {
            val p = mesh.positions.copyOfRange(i,i+3)
            check(kotlin.math.abs(distance(p,eye) - mesh.radius) < .00001f)
            val flat = mesh.unproject(p)!!
            near(flat,floatArrayOf((mesh.texCoords[i/3*2]-.5f)*mesh.width,(.5f-mesh.texCoords[i/3*2+1])*mesh.height,0f))
        }
        val videoUV = mesh.videoTexCoords
        check(videoUV[0] == 0f && videoUV[1] == 1f) // video top-left
        check(videoUV[videoUV.size-2] == 1f && videoUV.last() == 0f) // video bottom-right
        check(mesh.texCoords[1] == 0f && mesh.texCoords.last() == 1f) // PNG orientation unchanged
        near(mesh.project(floatArrayOf(0f,0f,0f)),floatArrayOf(0f,0f,0f))
        check(mesh.indices.all { it in 0 until mesh.positions.size/3 })
        check(mesh.outline.size == 2*(mesh.columns+mesh.rows)/4)
    }
    // Curved contact depth survives capture and obeys the same endpoint constraints.
    tracking.points["LEFT"] = startL.copyOf(); tracking.points["RIGHT"] = startR.copyOf()
    tracking.pinched.addAll(listOf("LEFT","RIGHT")); tracking.nowMs = 5000
    val curved = MonitorMesh(initial.physicalWidthM,initial.physicalHeightM,floatArrayOf(0f,0f,.6f))
    val curvedL = curved.project(l); val curvedR = curved.project(r)
    fun curvedEvent(side: String, hit: FloatArray) = SpatialInputEvent(side, InputEvent.Action.DOWN,Vector3(hit[0]*1000,hit[1]*1000,hit[2]*1000))
    val planarGrab = TwoHandState()
    tracking.pinched.addAll(listOf("LEFT","RIGHT"))
    planarGrab.onEvent(event("LEFT",InputEvent.Action.DOWN,l),initial,PixelDensity(),tracking,curved,planarInput=true)
    planarGrab.onEvent(event("RIGHT",InputEvent.Action.DOWN,r),initial,PixelDensity(),tracking,curved,planarInput=true)
    check(planarGrab.engaged)
    near(planarGrab.guide!!.contacts[0],point(initial,curvedL))
    near(planarGrab.guide!!.contacts[1],point(initial,curvedR))
    tracking.pinched.remove("LEFT")
    planarGrab.onEvent(event("LEFT",InputEvent.Action.UP),initial,PixelDensity(),tracking,curved,planarInput=true)
    check(planarGrab.engaged)
    tracking.nowMs += 120
    check(planarGrab.advance(tracking,initial) == null); check(!planarGrab.engaged && planarGrab.guide == null)
    tracking.pinched.remove("RIGHT")
    planarGrab.onEvent(event("RIGHT",InputEvent.Action.UP),initial,PixelDensity(),tracking,curved,planarInput=true)
    tracking.pinched.addAll(listOf("LEFT","RIGHT"))
    planarGrab.onEvent(event("LEFT",InputEvent.Action.DOWN,l),initial,PixelDensity(),tracking,curved,planarInput=true)
    planarGrab.onEvent(event("RIGHT",InputEvent.Action.DOWN,r),initial,PixelDensity(),tracking,curved,planarInput=true)
    check(planarGrab.engaged)
    planarGrab.cancel()
    val curvedGrab = TwoHandState()
    curvedGrab.onEvent(curvedEvent("LEFT",curvedL),initial,PixelDensity(),tracking,curved)
    curvedGrab.onEvent(curvedEvent("RIGHT",curvedR),initial,PixelDensity(),tracking,curved)
    check(curvedGrab.engaged && curvedGrab.frozenMesh === curved)
    val curvedGuide = curvedGrab.guide!!
    near(curvedGuide.contacts[0],point(initial,curvedL)); near(curvedGuide.contacts[1],point(initial,curvedR))
    check(curvedGuide.outline.size > 4)
    val shift = floatArrayOf(.02f,.01f,-.04f)
    tracking.points["LEFT"] = add(startL,shift); tracking.points["RIGHT"] = add(startR,shift)
    tracking.nowMs += 20
    val curvedMoved = curvedGrab.advance(tracking,initial)!!
    check(curvedMoved.pose.position[2] != initial.pose.position[2])
    near(curvedGrab.guide!!.contacts[0],point(curvedMoved,curvedL,curvedMoved.physicalWidthM/initial.physicalWidthM))
    curvedGrab.cancel(); check(curvedGrab.frozenMesh == null)
    // Ray contacts ignore incorrect SDK-localized coordinates and stay on actual visible bounds.
    near(monitorRayHit(floatArrayOf(0f,0f,1f),floatArrayOf(.1f,0f,-1f),.8f,.45f,null)!!,floatArrayOf(.1f,0f,0f))
    check(monitorRayHit(floatArrayOf(0f,0f,1f),floatArrayOf(1f,0f,-1f),.8f,.45f,null) == null)
    val desired = curved.project(l)
    val rayOrigin = floatArrayOf(.1f,.02f,.5f)
    near(monitorRayHit(rayOrigin,subtract(desired,rayOrigin),curved.width,curved.height,curved)!!,desired)
    val badSdkHit = event("LEFT",InputEvent.Action.DOWN,floatArrayOf(10f,10f,-5f))
    val fromRay = TwoHandState()
    fromRay.onEvent(badSdkHit,initial,PixelDensity(),tracking,curved,selectedHit=curvedL)
    fromRay.onEvent(event("RIGHT",InputEvent.Action.DOWN,r),initial,PixelDensity(),tracking,curved,selectedHit=curvedR)
    check(fromRay.engaged)
    val guard = TrackingGuard()
    val orientation = floatArrayOf(0f,0f,0f,1f)
    check(!guard.update(0,startL,orientation,1f))
    for (t in 20L..280L step 20) check(!guard.update(t,startL,orientation,1f))
    check(guard.update(300,startL,orientation,1f))
    check(!guard.update(320,null,null,1f))
    check(!guard.update(340,startL,orientation,1f))
    for (t in 360L..640L step 20) guard.update(t,startL,orientation,1f)
    check(guard.update(660,startL,orientation,1f))
    check(!guard.update(680,add(startL,floatArrayOf(1f,0f,0f)),orientation,1f))
    // Measure actual central angles between neighboring rays, not just longitude increments.
    for (angularEye in listOf(floatArrayOf(0f,0f,1.2f),floatArrayOf(.4f,-.3f,.8f))) {
        val angularMesh = MonitorMesh(1.8f,1.1f,angularEye)
        fun pointAt(row: Int,col: Int)=angularMesh.positions.copyOfRange((row*(angularMesh.columns+1)+col)*3,(row*(angularMesh.columns+1)+col)*3+3)
        val chordX=2f*angularMesh.radius*kotlin.math.sin(angularMesh.width*angularMesh.radiansPerMeter/angularMesh.columns/2f)
        val chordY=2f*angularMesh.radius*kotlin.math.sin(angularMesh.height*angularMesh.radiansPerMeter/angularMesh.rows/2f)
        for(row in 0..angularMesh.rows) for(col in 0..angularMesh.columns) {
            val p=pointAt(row,col)
            if(col<angularMesh.columns) check(kotlin.math.abs(distance(p,pointAt(row,col+1))-chordX)<.000002f)
            if(row<angularMesh.rows) check(kotlin.math.abs(distance(p,pointAt(row+1,col))-chordY)<.000002f)
        }
    }
    val wide = MonitorMesh(20f,12.5f,floatArrayOf(0f,0f,.2f))
    check(kotlin.math.abs((wide.width*wide.radiansPerMeter)/(wide.height*wide.radiansPerMeter)-1.6f) < .000001f)
    // Actual pixel-sized ray steps remain uniform within finite tessellation/float precision.
    val pixelMesh = MonitorMesh(1.8f,1.125f,floatArrayOf(0f,0f,1.2f))
    val pixelStep = pixelMesh.width/2560f
    val pixelChord = 2f*pixelMesh.radius*kotlin.math.sin(pixelStep*pixelMesh.radiansPerMeter/2f)
    for(y in listOf(-.53f,-.27f,.001f,.263f,.531f)) for(x in listOf(-.87f,-.453f,.002f,.447f,.861f)) {
        val pixel = pixelMesh.project(floatArrayOf(x,y,0f))
        val adjacentX = pixelMesh.project(floatArrayOf(x+pixelStep,y,0f))
        val adjacentY = pixelMesh.project(floatArrayOf(x,y+pixelStep,0f))
        check(kotlin.math.abs(distance(pixel,adjacentX)/pixelChord-1f)<.003f)
        check(kotlin.math.abs(distance(pixel,adjacentY)/pixelChord-1f)<.003f)
    }
    val collisionMatrix = floatArrayOf(2f,0f,0f,0f, 0f,3f,0f,0f, 0f,0f,4f,0f, 10f,-7f,5f,1f)
    val collisionInverse = floatArrayOf(.5f,0f,0f,0f, 0f,1f/3f,0f,0f, 0f,0f,.25f,0f, -5f,7f/3f,-1.25f,1f)
    near(eventMatrixHit(floatArrayOf(10.2f,-6.94f,5f),collisionInverse,.8f,.45f,null)!!,floatArrayOf(.1f,.02f,0f))
    near(eventMatrixHit(floatArrayOf(10.2f,-6.94f,5f),collisionInverse,.8f,.45f,null)!!,floatArrayOf(.1f,.02f,0f))
    near(eventMatrixHit(floatArrayOf(10.2f*1.785f,-6.94f*1.785f,5f*1.785f),collisionInverse,.8f,.45f,null,1.785f)!!,floatArrayOf(.1f,.02f,0f))
    // Recorded headset sample: missing root-scale conversion left the hit far off the plane.
    val recorded = floatArrayOf(.9988924f,.045443997f,-.012190729f,0f, -.046424866f,.99406743f,-.09835988f,0f, .0076485127f,.09881693f,.9950761f,0f, -.044733673f,.05198337f,-.10078907f,1f)
    val recordedHit = eventMatrixHit(floatArrayOf(-.13956094f,-.11049867f,.16816789f),recorded,.8f,.45f,null,1.7850144f)!!
    check(kotlin.math.abs(recordedHit[2]) < .0002f)
    // The actual render center must be the binocular viewer, in the same desk units as monitor size.
    val viewerRotation=normalize4(floatArrayOf(.2f,-.3f,.1f,.9f))
    val viewerPosition=floatArrayOf(.4f,-.2f,-1.3f)
    val expectedEye=floatArrayOf(.1f,.15f,1.4f)
    val eyeInDesk=add(viewerPosition,rotateVector(viewerRotation,expectedEye[0],expectedEye[1],expectedEye[2]))
    near(viewerInMonitor(eyeInDesk,viewerPosition,viewerRotation),expectedEye)
    val verifiedSphere=MonitorMesh(.8f,.5f,viewerInMonitor(eyeInDesk,viewerPosition,viewerRotation))
    val centerR=distance(eyeInDesk,viewerPosition)
    for(i in verifiedSphere.positions.indices step 3) {
        val local=verifiedSphere.positions.copyOfRange(i,i+3)
        val displayed=add(viewerPosition,rotateVector(viewerRotation,local[0],local[1],local[2]))
        check(kotlin.math.abs(distance(displayed,eyeInDesk)-centerR)<.00001f)
    }
    val centeredSphere=MonitorMesh(.8f,.5f,floatArrayOf(0f,0f,1.4f))
    check(distance(centeredSphere.project(floatArrayOf(.4f,0f,0f)),floatArrayOf(.4f,0f,0f)) > .01f)
    check(distance(centeredSphere.project(floatArrayOf(0f,.25f,0f)),floatArrayOf(0f,.25f,0f)) > .01f)
    val panel = PalmPanelState("LEFT",Pose(floatArrayOf(0f,0f,0f)))
    // Quarter points map to the same normalized coordinates for any menu aspect.
    val qx=-PalmMenuLayout.widthM/4; val qy=PalmMenuLayout.heightM(PalmPage.MAIN)/4
    val panelRay=palmRayPoint(panel,floatArrayOf(qx,qy,1f),floatArrayOf(0f,0f,-1f))!!
    check(kotlin.math.abs(panelRay[0]-.25f)<.00001f && kotlin.math.abs(panelRay[1]-.25f)<.00001f)
    check(palmRayPoint(panel,floatArrayOf(0f,0f,-1f),floatArrayOf(0f,0f,1f))==null)
    val scaledRay=palmRayPoint(panel.copy(unitsPerMeter=5f),floatArrayOf(qx*5,qy*5,1f),floatArrayOf(0f,0f,-1f))!!
    check(kotlin.math.abs(scaledRay[0]-.25f)<.00001f)
    val poke = PalmPoke()
    for(page in PalmPage.entries){
        val state=panel.copy(page=page)
        val buttons=state.buttons
        check(buttons.map{it.action}.distinct().size==buttons.size)
        for(button in buttons)for(units in listOf(1f,5f)){
            val scaled=state.copy(unitsPerMeter=units)
            val x=(button.x+button.w/2-.5f)*state.widthM*units
            val y=(.5f-button.y-button.h/2)*state.heightM*units
            poke.clear()
            check(poke.update(scaled,floatArrayOf(x,y,.04f*units))==null)
            check(poke.update(scaled,floatArrayOf(x,y,-.02f*units))==button.action)
        }
    }
    println("Passed: mouse priority/off/tracking loss, gaze hit bounds, observational grab preview, mouse palm toggle, equal actual neighboring-ray angles and angular aspect, video/PNG orientation separation, planar-input curved grabbing and regrab, action labels, spherical radius/inverse projection, curved grab/guide geometry, spherical palm button, virtual-copy gain, 3D endpoints, depth, close-contact and close-hand rejection, DEFAULT release, physical release without UP, tracking-loss cancellation, rearm, discontinuity rejection, miniature wireframe and endpoint alignment, guide cleanup, view-ray visibility offset, rotation, palm and fist")
}
"""
run_check("GesturesCheck", platform + sources + checks)
