#!/usr/bin/env python3
"""Verify opaque geometry holes and viewer-relative restart persistence math."""

from kotlin_harness import production, run_check


code = (
    production(
        "MonitorMesh.kt",
        "MeshBlocks.kt",
        "ViewProjection.kt",
        "ViewerGeometry.kt",
        "VideoGeometry.kt",
        "PinchPolicy.kt",
        "ViewGestureSettings.kt",
        "WorkspaceModel.kt",
        "DeskLayout.kt",
        "WorkspacePlacement.kt",
        "ViewLayers.kt",
        "OriginTransforms.kt",
        "LayoutRecords.kt",
        "PoseMath.kt",
        "VectorMath.kt",
        "TrackingGuard.kt",
        "WorkspaceTrackingPlacement.kt",
        "RoomPlacement.kt",
        "WorkspaceEdits.kt",
    )
    + """
internal object Log { fun i(tag:String,message:String){};fun w(tag:String,message:String){} }
internal class WorkspaceStore {
 var viewerReference:Pose?=null
 var viewerUnitsPerMeter=1f
 var saved:WorkspaceFile?=null
 val reasons=mutableListOf<String>()
 fun save(workspace:WorkspaceFile){saved=workspace}
 fun recordLayout(workspace:WorkspaceFile,reason:String){reasons.add(reason)}
 fun hasLayoutHistory()=reasons.isNotEmpty()
 var room:RoomPlacement?=null
 var roomSaves=0
 fun loadRoomPlacement()=room
 fun saveRoomPlacement(place:RoomPlacement){room=place;roomSaves++}
}
/** One run of the app after another in the same room, with a new desk space in each. */
private fun checkRoom(layout:WorkspaceFile) {
 val units=2f
 fun turn(x:Float,y:Float)=Pose(floatArrayOf(0f,0f,0f),floatArrayOf(x,y,0f,kotlin.math.sqrt(1-x*x-y*y)))
 // The seat that showed the fault: it looks 7.7 degrees above the origin.
 val tilted=layout.copy(layoutSeat=LayoutSeat(listOf(0f,0f,1f),listOf(.06720233f,0f,0f,.99773937f)),
    referenceUnitsPerMeter=units)
 class Run(val store:WorkspaceStore,val desk:Pose,val elapsed:Long,bootedAt:Long=0L,trigger:String="launch") {
    var at=0L
    var workspace=tilted
    var pending:String?=trigger
    var inFront:Boolean?=null
    val placement=WorkspaceTrackingPlacement(store){RoomClock(elapsed+at,bootedAt)}
    /** The head stays where it is in the [room] for a while. */
    fun look(room:Pose):Run {
        val head=originTransform(Pose(),desk,units)(room)
        repeat(80){at+=20;placement.update(at,head,room,true,units,{floatArrayOf(.65f,.5f)},{workspace},{pending},
            {workspace=it},{error("repair")},{inFront=it;pending=null})}
        return this
    }
    fun origin(room:Pose)=RoomView(originTransform(Pose(),desk,units)(room),room,units).toRoom(workspace.layoutOrigin!!)
 }
 val store=WorkspaceStore()
 val head=Pose(floatArrayOf(.04f,-.06f,.13f),turn(.26f,.08f).rotation)
 val first=Run(store,turn(0f,.3f),1000).look(head)
 check(first.inFront==true)
 // In front means the same as a reset, not below it.
 val desk=originTransform(Pose(),first.desk,units)(head)
 val reset=first.workspace.resetDesktopAroundSeat(desk,units)
 check(first.workspace.layoutOrigin!!.nearlyAt(reset.layoutOrigin!!))
 // Follow has moved it upward. The app closes, and opens while the head is still.
 first.workspace=first.workspace.moveLayoutOrigin(originTransform(desk,originTransform(Pose(),desk)(turn(.1f,0f)))(first.workspace.layoutOrigin!!))
 val placed=first.look(head).origin(head)
 check(!placed.nearlyAt(RoomView(desk,head,units).toRoom(reset.layoutOrigin!!)))
 val saves=store.roomSaves
 first.look(head).look(head);check(store.roomSaves==saves) // Nothing has changed.
 val kept=store.room!!
 val again=Run(store,turn(.1f,-.4f),20_000).look(head)
 check(again.inFront==false && again.origin(head).nearlyAt(placed))
 // The head has turned a little meanwhile. The layout stays in the room.
 store.room=kept
 val aside=Pose(head.position,turn(.2f,.2f).rotation)
 check(Run(store,turn(.1f,-.4f),20_000).look(aside).run{inFront==false && origin(aside).nearlyAt(placed)})
 store.room=kept
 check(Run(store,turn(.1f,-.4f),20_000,trigger="wake").look(head).inFront==false)
 // A long break, another start of the device, another seat, or the layout out of view: in front.
 fun afresh(elapsed:Long=20_000,bootedAt:Long=0,room:Pose=head):Boolean {
    store.room=kept
    return Run(store,turn(.1f,-.4f),elapsed,bootedAt).look(room).inFront==true
 }
 check(!afresh() && afresh(elapsed=400_000) && afresh(elapsed=500) && afresh(bootedAt=3_600_000))
 check(afresh(room=Pose(floatArrayOf(.7f,-.06f,.13f),head.rotation)) && afresh(room=Pose(head.position,turn(0f,.7071f).rotation)))
 store.room=null
 check(Run(store,turn(.1f,-.4f),20_000).look(head).inFront==true)
}
fun main() {
 val seat=LayoutSeat()
 fun near(a:Float,b:Float)=kotlin.math.abs(a-b)<.00001f
 for(layer in listOf(0f,.25f,.5f,.75f,1f)){
    val original=LocalLayoutPlacement(Pose(floatArrayOf(.35f,-.18f,.09f)),.8f,.45f)
    val record=original.record("pane",layer,seat,.9f,1.2f)
    val restored=record.resolve(seat,.9f,1.2f)
    check(restored.pose.position.indices.all{near(restored.pose.position[it],original.pose.position[it])})
    check(restored.pose.rotation.contentEquals(original.pose.rotation))
    check(near(restored.widthM,original.widthM) && near(restored.heightM,original.heightM))
    for((nearest,farthest) in listOf(.6f to 1.2f,.9f to 2f,1.35f to 1.8f)){
        val next=record.resolve(seat,nearest,farthest)
        val oldEye=seat.position(1.2f)
        val newEye=seat.position(farthest)
        val scale=next.widthM/original.widthM
        check(near(next.heightM/original.heightM,scale))
        check((0..2).all{near(next.pose.position[it]-newEye[it],(original.pose.position[it]-oldEye[it])*scale)})
    }
 }
 val migrationOrigin=Pose(floatArrayOf(5f,-3f,4f),floatArrayOf(0f,0f,.70710677f,.70710677f))
 val legacyScreen=MonitorPlacement("screen","source",
    Pose(floatArrayOf(5f,-1f,4f),migrationOrigin.rotation),2f,1f,0f,1920,1080,60)
 val legacySupport=FixedMagnifierPlacement("pane",Pose(floatArrayOf(.2f,-.3f,.1f)),.6f,.4f)
 val migrationInput=WorkspaceFile(layoutOrigin=migrationOrigin,referenceUnitsPerMeter=2f,
    layouts=mutableMapOf("Desk" to mutableListOf(legacyScreen)),
    fixedMagnifiers=listOf(legacySupport))
 // Verify the runtime coordinator waits for stable tracking and seats on explicit launch/wake.
 val trackingStore=WorkspaceStore()
 checkRoom(migrationInput)
 val trackingPlacement=WorkspaceTrackingPlacement(trackingStore){RoomClock(0,0)}
 var trackedWorkspace=migrationInput
 var pendingSeat:String?="launch"
 var seatCount=0
 val rolledHead=Pose(floatArrayOf(.2f,.4f,1f),floatArrayOf(0f,0f,.70710677f,.70710677f))
 fun track(at:Long,head:Pose?)=trackingPlacement.update(at,head,null,head!=null,2f,{floatArrayOf(.65f,.5f)},
    {trackedWorkspace},{pendingSeat},{trackedWorkspace=it},{error("Valid desktop must not be repaired")},
    {seatCount++;pendingSeat=null})
 for(at in 100L..300L step 100)check(!track(at,rolledHead))
 check(seatCount==0 && track(400,rolledHead) && seatCount==1)
 check(trackedWorkspace.workspaceSeat(2f)!!.rotation.indices.all{near(trackedWorkspace.workspaceSeat(2f)!!.rotation[it],rolledHead.rotation[it])})
 val launchOrigin=trackedWorkspace.layoutOrigin!!
 check(track(500,rolledHead) && trackedWorkspace.layoutOrigin===launchOrigin)
 check(!track(600,null))
 val upwardHead=Pose(floatArrayOf(.2f,.4f,1f),floatArrayOf(.70710677f,0f,0f,.70710677f))
 for(at in 700L..1000L step 100)track(at,upwardHead)
 check(seatCount==2 && trackingStore.viewerReference!!.rotation.contentEquals(upwardHead.rotation))
 trackingPlacement.reacquire();pendingSeat="wake"
 for(at in 1100L..1400L step 100)track(at,rolledHead)
 check(seatCount==3 && pendingSeat==null && trackingStore.reasons==listOf("restore layout"))
 // When the system moves its origin by a little, the layout stays where it was in the view.
 val seenBefore=viewerInMonitor(trackedWorkspace.layoutOrigin!!.position,rolledHead.position,rolledHead.rotation)
 val movedHead=Pose(floatArrayOf(.3f,.5f,1.1f),floatArrayOf(-.18301f,.18301f,.68301f,.68301f))
 check(track(1420,rolledHead));pendingSeat="xr_origin_change"
 check(track(1440,rolledHead) && seatCount==4 && pendingSeat==null)
 val unmoved=viewerInMonitor(trackedWorkspace.layoutOrigin!!.position,rolledHead.position,rolledHead.rotation)
 check((0..2).all{near(unmoved[it],seenBefore[it])})
 // The same while the wearer looks aside. A new seat would put the layout in front of them.
 val aside=Pose(rolledHead.position,floatArrayOf(-.12279f,.12279f,.69636f,.69636f))
 for(at in 1500L..1900L step 100)track(at,aside)
 val sideView=viewerInMonitor(trackedWorkspace.layoutOrigin!!.position,aside.position,aside.rotation)
 pendingSeat="xr_origin_change"
 for(at in 2000L..2400L step 100)track(at,movedHead)
 val kept=viewerInMonitor(trackedWorkspace.layoutOrigin!!.position,movedHead.position,movedHead.rotation)
 check(pendingSeat==null && (0..2).all{kotlin.math.abs(kept[it]-sideView[it])<.001f}){"${kept.toList()} ${sideView.toList()}"}
 check(!near(sideView[0],seenBefore[0]))
 trackingPlacement.reacquire();pendingSeat="wake"
 for(at in 3000L..3400L step 100)track(at,rolledHead)
 check(trackedWorkspace.workspaceSeat(2f)!!.rotation.indices.all{near(trackedWorkspace.workspaceSeat(2f)!!.rotation[it],rolledHead.rotation[it])})
 val migrated=migrationInput.toLayoutRecords()
 val migratedScreen=migrated.desktops.getValue("Desk").single().resolve(migrated.seat,.9f,1.2f)
 check((0..2).all{near(migratedScreen.pose.position[it],floatArrayOf(1f,0f,0f)[it])})
 check(near(migratedScreen.widthM,1f) && near(migratedScreen.heightM,.5f))
 val migratedSupport=migrated.magnifiers.single().resolve(migrated.seat,.9f,1.2f)
 check((0..2).all{near(migratedSupport.pose.position[it],legacySupport.pose.position[it])})
 check(near(migratedSupport.widthM,legacySupport.widthM))
 val restoredLegacy=migrationInput.withLayoutRecords(migrated)
 val restoredScreen=restoredLegacy.layouts.getValue("Desk").single()
 check((0..2).all{near(restoredScreen.pose.position[it],legacyScreen.pose.position[it])})
 check(near(restoredScreen.physicalWidthM,legacyScreen.physicalWidthM))
 check((0..2).all{near(restoredLegacy.control.pose.position[it],migrationInput.control.pose.position[it])})
 check(near(restoredLegacy.control.widthM,migrationInput.control.widthM))
 check(ViewLayers.PalmMenuDistanceM==.4f)
 check(ViewLayers.DiagnosticsDistanceM<ViewLayers.ControlsDistanceM && ViewLayers.ControlsDistanceM<ViewLayers.DesktopDistanceM)
 val eye=floatArrayOf(0f,0f,.35f)
 val enlarged=MonitorMesh(24f,14f,eye,columns=32,rows=20,focus=floatArrayOf(0f,0f),minimumGeometryRadius=1.5f)
 val originalSphere=MonitorMesh(24f,14f,eye,columns=32,rows=20,focus=floatArrayOf(0f,0f))
 check(enlarged.innerRadius>=1.5f-.00001f)
 check(enlarged.texCoords.contentEquals(originalSphere.texCoords))
 for(i in enlarged.positions.indices step 3){
    val scale=enlarged.geometryRadius/originalSphere.radius
    for(axis in 0..2)check(kotlin.math.abs((enlarged.positions[i+axis]-eye[axis])/scale-
        (originalSphere.positions[i+axis]-eye[axis]))<.00001f)
 }
 val opening=foregroundCutout(floatArrayOf(0f,0f,2f),listOf(
    floatArrayOf(-.25f,-.25f,1f),floatArrayOf(.25f,-.25f,1f),
    floatArrayOf(.25f,.25f,1f),floatArrayOf(-.25f,.25f,1f)))!!
 val remaining=clippedVideoGeometry(2f,2f,null,floatArrayOf(0f,0f,1f,1f),0f,listOf(opening))
 var remainingArea=0f
 for(i in remaining.indices.indices step 3){
    val a=remaining.indices[i]*3;val b=remaining.indices[i+1]*3;val c=remaining.indices[i+2]*3
    val p=remaining.positions
    remainingArea+=kotlin.math.abs((p[b]-p[a])*(p[c+1]-p[a+1])-(p[b+1]-p[a+1])*(p[c]-p[a]))*.5f
 }
 check(kotlin.math.abs(remainingArea-3f)<.001f)
 val viewer0=Pose()
 val depthBase=MonitorPlacement("depth","existing-0",Pose(floatArrayOf(.3f,.2f,-2.4f)),2f,1f,0f,5120,2560,60)
 val locked=fixedDesktopDepth(depthBase,viewer0,1f)
 fun radius(p:FloatArray)=kotlin.math.sqrt(p.sumOf{(it*it).toDouble()}).toFloat()
 check(kotlin.math.abs(radius(locked.pose.position)-ViewLayers.DesktopDistanceM)<.00001f)
 check(kotlin.math.abs(locked.pose.position[0]/-locked.pose.position[2]-.3f/2.4f)<.00001f)
 check(kotlin.math.abs(locked.physicalWidthM/-locked.pose.position[2]-2f/2.4f)<.00001f)
 check(fixedDesktopDepth(locked,viewer0,1f)===locked)
 val farther=depthBase.copy(pose=Pose(floatArrayOf(.3f,.2f,-4.8f)))
 check(fixedDesktopDepth(farther,viewer0,1f).physicalWidthM<locked.physicalWidthM)
 val tilted=depthBase.copy(pose=Pose(floatArrayOf(0f,0f,-1.2f),floatArrayOf(0f,.5f,0f,.8660254f)),physicalWidthM=100f,physicalHeightM=60f)
 val flatDepth=fixedDesktopDepth(tilted,viewer0,1f,false)
 val n=floatArrayOf(.8660254f,0f,.5f)
 check(kotlin.math.abs((0..2).sumOf{(flatDepth.pose.position[it]*n[it]).toDouble()}.toFloat())>=ViewLayers.DesktopDistanceM-.0001f)
 check(kotlin.math.abs(flatDepth.physicalWidthM/-flatDepth.pose.position[2]-tilted.physicalWidthM/1.2f)<.001f)
 val focused=depthBase.copy(viewCenterU=.9f,viewCenterV=.2f)
 val f=fixedDesktopDepth(focused,viewer0,1f)
 val focus=floatArrayOf(f.pose.position[0]+(.9f-.5f)*f.physicalWidthM,f.pose.position[1]+(.5f-.2f)*f.physicalHeightM,f.pose.position[2])
 check(kotlin.math.abs(radius(focus)-ViewLayers.DesktopDistanceM)<.00001f)
 val rotated=depthBase.copy(pose=Pose(floatArrayOf(.3f,.2f,-2.4f),floatArrayOf(0f,.70710677f,0f,.70710677f)),viewCenterU=.9f,viewCenterV=.5f)
 val r=fixedDesktopDepth(rotated,viewer0,1f)
 check(kotlin.math.abs(radius(floatArrayOf(r.pose.position[0],r.pose.position[1],r.pose.position[2]-.4f*r.physicalWidthM))-ViewLayers.DesktopDistanceM)<.00001f)
 check(fixedDesktopDepth(depthBase.copy(pose=Pose()),viewer0,1f).pose.position.all{it.isFinite()})
 val rooted=fixedDesktopDepth(depthBase,Pose(floatArrayOf(1f,0f,0f)),1.785f)
 check(kotlin.math.abs(radius(FloatArray(3){rooted.pose.position[it]-(if(it==0)1f else 0f)})-ViewLayers.DesktopDistanceM*1.785f)<.00001f)
 val rigid=fixedDesktopDepth(focused,viewer0,1f,preserveAngularSize=false)
 check(rigid.physicalWidthM==focused.physicalWidthM && rigid.physicalHeightM==focused.physicalHeightM)
 check(kotlin.math.abs(radius(floatArrayOf(rigid.pose.position[0]+.4f*rigid.physicalWidthM,rigid.pose.position[1]+.3f*rigid.physicalHeightM,rigid.pose.position[2]))-ViewLayers.DesktopDistanceM)<.00001f)
 val stepped=fixedDesktopDepth(rigid,Pose(floatArrayOf(.2f,0f,0f)),1f,preserveAngularSize=false)
 check(stepped.physicalWidthM==rigid.physicalWidthM && kotlin.math.abs(radius(floatArrayOf(stepped.pose.position[0]+.4f*stepped.physicalWidthM-.2f,stepped.pose.position[1]+.3f*stepped.physicalHeightM,stepped.pose.position[2]))-ViewLayers.DesktopDistanceM)<.00001f)
 val flatRigid=fixedDesktopDepth(tilted,viewer0,1f,false,preserveAngularSize=false)
 check(flatRigid.physicalWidthM==tilted.physicalWidthM && kotlin.math.abs(kotlin.math.abs((0..2).sumOf{(flatRigid.pose.position[it]*n[it]).toDouble()}.toFloat())-ViewLayers.DesktopDistanceM)<.0001f)
 check(kotlin.math.abs(ViewLayers.DiagnosticsDistanceM-.9f)<.00001f && kotlin.math.abs(ViewLayers.DesktopDistanceM-1.2f)<.00001f)
 val layers=listOf(ViewLayers.DiagnosticsDistanceM,ViewLayers.ControlsDistanceM,ViewLayers.ShellDistanceM,ViewLayers.MagnifierDistanceM,ViewLayers.DesktopDistanceM)
 val gaps=layers.zipWithNext().map{(a,b)->1f/a-1f/b}
 check(gaps.all{it>0f && kotlin.math.abs(it-gaps[0])<.0001f})
 ViewLayers.configure(.2f,9f)
 check(ViewLayers.nearestM==.6f && ViewLayers.farthestM==5f)
 ViewLayers.configure(4.9f,4.9f)
 check(ViewLayers.nearestM==4.7f && ViewLayers.farthestM==5f)
 ViewLayers.configure(1f,1.1f)
 check(kotlin.math.abs(ViewLayers.farthestM-1.3f)<.00001f && ViewLayers.sizeScale(0)>1f && ViewLayers.PalmMenuDistanceM<ViewLayers.DiagnosticsDistanceM)
 ViewLayers.configure(ViewLayers.DefaultNearestM,ViewLayers.DefaultFarthestM)
 check(kotlin.math.abs(ViewLayers.sizeScale(4)-1f)<.00001f)

 val full=floatArrayOf(0f,0f,.5f,1f,.5f,0f,1f,1f)
 check(videoCoverageIsFull(full,0f))
 check(!videoCoverageIsFull(full,.1f))
 val l=floatArrayOf(0f,0f,.5f,1f,.5f,.5f,1f,1f)
 check(!videoCoverageIsFull(l,0f))
 for(sphere in listOf<MonitorMesh?>(null,MonitorMesh(2f,2f,floatArrayOf(0f,0f,2f)))) {
  val geometry=clippedVideoGeometry(2f,2f,sphere,l,0f)
  var area=0f
  for(i in geometry.indices.indices step 3) {
   val a=geometry.indices[i]*2;val b=geometry.indices[i+1]*2;val c=geometry.indices[i+2]*2;val uv=geometry.texCoords
   val u=(uv[a]+uv[b]+uv[c])/3;val v=1-(uv[a+1]+uv[b+1]+uv[c+1])/3
   check(u<=.50001f || v>=.49999f)
   area+=kotlin.math.abs((uv[b]-uv[a])*(uv[c+1]-uv[a+1])-(uv[c]-uv[a])*(uv[b+1]-uv[a+1]))*.5f
  }
  check(kotlin.math.abs(area-.75f)<.0001f)
  if(sphere!=null) check(clippedVideoGeometry(2f,2f,sphere,full,0f).positions===sphere.positions)
 }
 for(spherical in listOf(false,true)) for(aspect in listOf(.25f,1.6f,8f)) for(units in listOf(1f,1.785f)) {
  val source=MonitorPlacement("fit","existing-0",Pose(floatArrayOf(5f,-3f,-9f)),20f,20f/aspect,0f,8000,(8000/aspect).toInt(),60)
  val viewer=Pose(floatArrayOf(10f,2f,-4f),floatArrayOf(0f,.70710677f,0f,.70710677f))
  val h=.65f;val v=.5f
  val fitted=fitDesktopInView(listOf(source),viewer,h,v,units,spherical).single()
  val center=viewerInMonitor(fitted.pose.position,viewer.position,viewer.rotation)
  check(kotlin.math.abs(center[0])<.00001f && kotlin.math.abs(center[1])<.00001f && kotlin.math.abs(center[2]+ViewLayers.DesktopDistanceM*units)<.00001f)
  check(kotlin.math.abs(fitted.physicalWidthM/fitted.physicalHeightM-aspect)<.00001f)
  check(fitted.pixelWidth==source.pixelWidth && fitted.pixelHeight==source.pixelHeight)
  val eye=viewerInMonitor(viewer.position,fitted.pose.position,fitted.pose.rotation)
  val mesh=if(spherical)MonitorMesh(fitted.physicalWidthM,fitted.physicalHeightM,eye,focus=floatArrayOf(0f,0f)) else null
  for(x in listOf(-.5f,0f,.5f))for(y in listOf(-.5f,0f,.5f)) {
   val point=floatArrayOf(x*fitted.physicalWidthM,y*fitted.physicalHeightM,0f)
   val p=mesh?.project(point) ?: point
   val depth=eye[2]-p[2]
   check(depth>0f && kotlin.math.abs(kotlin.math.atan2(p[0]-eye[0],depth))<=h*.85f+.0001f)
   check(kotlin.math.abs(kotlin.math.atan2(p[1]-eye[1],depth))<=v*.85f+.0001f)
  }
 }
 check(fitDesktopInView(emptyList(),Pose(),0f,0f,1f,false).isEmpty())
 val fallback=MonitorPlacement("fallback","existing-0",Pose(),1f,1f,0f,1000,1000,60)
 check(fitDesktopInView(listOf(fallback),Pose(),Float.NaN,0f,Float.NaN,true).single().physicalWidthM.isFinite())
 val original=MonitorPlacement("a","existing-0",Pose(floatArrayOf(1f,0f,-2f)),1.2f,.8f,0f,1920,1080,60)
 val layoutOpen=WorkspaceFile(handMouse=true,layoutMode=true)
 check(layoutOpen.layoutModeActive && !layoutOpen.handMouseActive && !layoutOpen.focusMode && !layoutOpen.windowGrabMode)
 check(layoutOpen.copy(layoutMode=false).handMouseActive)
 check(layoutOpen.copy(layoutMode=false,handMouse=false).focusMode)

 val old=WorkspaceFile(layoutOrigin=original.pose,layouts=mutableMapOf("Desk" to mutableListOf(original)))
 val explicitlyScaled=original.copy(physicalWidthM=2.4f,physicalHeightM=1.6f)
 val editStore=WorkspaceStore()
 val edited=old.copy(layoutMode=true).monitorPlaced(0,explicitlyScaled,editStore,true)
 check(editStore.saved===edited && edited.desktopHome===explicitlyScaled.pose)
 val reloadedSize=edited.copy(layouts=mutableMapOf("Desk" to mutableListOf(original))).withLayoutRecords(edited.toLayoutRecords())
 check(near(reloadedSize.layouts.getValue("Desk").single().physicalWidthM,explicitlyScaled.physicalWidthM))
 check(near(reloadedSize.layouts.getValue("Desk").single().physicalHeightM,explicitlyScaled.physicalHeightM))
 val localOld=old.copy(referenceUnitsPerMeter=2f).inOriginFrame()
 check(localOld.layoutOrigin!!.position.contentEquals(floatArrayOf(0f,0f,0f)))
 check(localOld.layouts.getValue("Desk").single().pose.position.contentEquals(floatArrayOf(0f,0f,0f)))
 check(localOld.layouts.getValue("Desk").single().physicalWidthM==original.physicalWidthM*.5f)
 check(localOld.referenceUnitsPerMeter==1f)
 val spread=FixedMagnifierPlacement("offscreen",Pose(floatArrayOf(8f,-7f,-2f)),3f,2f,true)
 val placed=old.copy(fixedMagnifiers=listOf(spread),systemPanels=listOf(spread),referencePlacement=spread,
     layoutOrigin=Pose(floatArrayOf(0f,0f,-2f)))
 val target=Pose(floatArrayOf(0f,0f,-1.2f),floatArrayOf(0f,.70710677f,0f,.70710677f))
 val reset=placed.moveLayoutOrigin(target)
 check(reset.layoutOrigin===target)
 val movedDesk=reset.layouts["Desk"]!!.single()
 val offset=viewerInMonitor(movedDesk.pose.position,target.position,target.rotation)
 check(kotlin.math.abs(offset[0]-1f)<.00001f && kotlin.math.abs(offset[2])<.00001f)
 check(movedDesk.physicalWidthM==original.physicalWidthM)
 val resized=reset.restoreDefaultDesktopSize(target,listOf(original.copy(physicalWidthM=.7f,physicalHeightM=.4f)))
 val resetDesk=resized.layouts["Desk"]!!.single()
 check(resetDesk.pose===movedDesk.pose && resetDesk.physicalWidthM==.7f && resetDesk.physicalHeightM==.4f)
 val home=Pose(floatArrayOf(-.6f,.15f,-2f))
 val zoomed=placed.copy(desktopHome=home,layouts=mutableMapOf("Desk" to mutableListOf(original.copy(viewCenterU=.9f))))
 val centered=zoomed.moveLayoutOrigin(target)
 val resetHome=centered.restoreDefaultDesktopSize(target,listOf(original)).layouts.getValue("Desk").single()
 check(resetHome.pose===centered.desktopHome && resetHome.viewCenterU==.5f)
 check(!resetHome.pose.position.contentEquals(centered.layouts.getValue("Desk").single().pose.position))


 check(reset.fixedMagnifiers==placed.fixedMagnifiers && reset.systemPanels==placed.systemPanels && reset.referencePlacement==spread)
 val rebased=placed.rebaseLayoutOrigin(target,1f)
 check(rebased.layoutOrigin===target && rebased.layouts===placed.layouts && rebased.control===placed.control)
 val roundTrip=rebased.rebaseLayoutOrigin(placed.layoutOrigin!!,1f).fixedMagnifiers.single()
 check((0..2).all{kotlin.math.abs(roundTrip.pose.position[it]-spread.pose.position[it])<.00001f})
 check(roundTrip.widthM==spread.widthM && roundTrip.heightM==spread.heightM)

 val second=original.copy(logicalMonitorUuid="other",pose=Pose(floatArrayOf(-.4f,.3f,-2.2f)))
 val scaledOriginWorkspace=placed.copy(referenceUnitsPerMeter=2f,desktopHome=home,cursorMapReference=viewer0,
     layouts=mutableMapOf("Desk" to mutableListOf(original,second),"Alternate" to mutableListOf(second)))
 val movedOrigin=scaledOriginWorkspace.rebaseLayoutOrigin(target,2f)
 val beforeRecords=scaledOriginWorkspace.toLayoutRecords()
 val afterRecords=movedOrigin.toLayoutRecords()
 fun checkFixedInWorld(before:LayoutRecord,after:LayoutRecord){
    fun world(origin:Pose,records:LayoutRecords,record:LayoutRecord):Pose {
        val local=record.resolve(records.seat,.9f,1.2f).pose
        return originTransform(Pose(),origin)(local.copy(position=FloatArray(3){local.position[it]*2f}))
    }
    val oldWorld=world(placed.layoutOrigin!!,beforeRecords,before)
    val newWorld=world(target,afterRecords,after)
    check((0..2).all{near(oldWorld.position[it],newWorld.position[it])})
    check((0..3).all{near(oldWorld.rotation[it],newWorld.rotation[it])})
    check(near(before.width,after.width) && near(before.height,after.height))
 }
 for((name,screens) in beforeRecords.desktops){
    val rebasedScreens=afterRecords.desktops.getValue(name)
    check(screens.size==rebasedScreens.size)
    screens.zip(rebasedScreens).forEach{(before,after)->checkFixedInWorld(before,after)}
 }
 check(movedOrigin.desktopHome===home && movedOrigin.cursorMapReference===viewer0)
 checkFixedInWorld(beforeRecords.control,afterRecords.control)
 checkFixedInWorld(beforeRecords.magnifiers.single(),afterRecords.magnifiers.single())
 checkFixedInWorld(beforeRecords.panels.single(),afterRecords.panels.single())
 checkFixedInWorld(beforeRecords.reference!!,afterRecords.reference!!)
 val oldSeat=originTransform(Pose(),placed.layoutOrigin!!)(Pose(floatArrayOf(0f,0f,2.4f)))
 val newSeat=originTransform(Pose(),target)(Pose(FloatArray(3){afterRecords.seat.position(1.2f)[it]*2f},afterRecords.seat.rotation.toFloatArray()))
 check((0..2).all{near(oldSeat.position[it],newSeat.position[it])})
 check((0..3).all{near(oldSeat.rotation[it],newSeat.rotation[it])})
 check(movedOrigin.withLayoutRecords(afterRecords).layoutSeat==afterRecords.seat)

 val angularStart=scaledOriginWorkspace.rebaseLayoutOrigin(Pose(floatArrayOf(.8f,.4f,-1.8f)),2f)
 val startOrigin=checkNotNull(angularStart.layoutOrigin)
 for(headRotation in listOf(Pose().rotation,floatArrayOf(.5f,0f,0f,.8660254f),
     floatArrayOf(0f,0f,.70710677f,.70710677f),floatArrayOf(.70710677f,0f,0f,.70710677f))){
    val head=Pose(floatArrayOf(.1f,-.2f,.3f),headRotation)
    val previousViewer=Pose(floatArrayOf(-.3f,.6f,.2f),floatArrayOf(0f,0f,.70710677f,.70710677f))
    val recovered=angularStart.recoverOrigin(previousViewer,head,3f,2f)
    val priorRelative=originTransform(previousViewer,Pose(),.5f)(startOrigin)
    val nextRelative=originTransform(head,Pose(),1f/3f)(recovered.layoutOrigin!!)
    check(priorRelative.position.indices.all{near(priorRelative.position[it],nextRelative.position[it])})
    check(priorRelative.rotation.indices.all{near(priorRelative.rotation[it],nextRelative.rotation[it])})
    check(recovered.toLayoutRecords().samePlacement(angularStart.toLayoutRecords()))
    val seated=angularStart.seatOrigin(head,3f,2f)
    val seatedEye=checkNotNull(seated.workspaceSeat(3f))
    check(head.position.indices.all{near(head.position[it],seatedEye.position[it])})
    check(head.rotation.indices.all{near(head.rotation[it],seatedEye.rotation[it])})
    check(seated.layoutSeat==angularStart.layoutSeat)
    val originalRecords=angularStart.toLayoutRecords()
    val seatedRecords=seated.toLayoutRecords()
    check(originalRecords.samePlacement(seatedRecords))
    check(!originalRecords.samePlacement(seatedRecords.copy(control=seatedRecords.control.copy(width=seatedRecords.control.width+.01f))))
    fun checkSameRecord(before:LayoutRecord,after:LayoutRecord){
        check(before.id==after.id && before.depthFraction==after.depthFraction)
        check(before.eyeOffset.indices.all{near(before.eyeOffset[it],after.eyeOffset[it])})
        check(before.rotation.indices.all{near(before.rotation[it],after.rotation[it])})
        check(near(before.width,after.width) && near(before.height,after.height))
    }
    for((name,screens) in originalRecords.desktops){
        screens.zip(seatedRecords.desktops.getValue(name)).forEach{(before,after)->checkSameRecord(before,after)}
    }
    checkSameRecord(originalRecords.control,seatedRecords.control)
    check(originalRecords.magnifiers==seatedRecords.magnifiers && originalRecords.panels==seatedRecords.panels)
    check(originalRecords.reference==seatedRecords.reference)
    val unchanged=seated.seatOrigin(head,3f,3f)
    check(unchanged.layoutOrigin!!.position.indices.all{near(unchanged.layoutOrigin.position[it],seated.layoutOrigin!!.position[it])})
    val relocated=angularStart.resetDesktopAroundSeat(head,2f)
    val angularEnd=checkNotNull(relocated.layoutOrigin)
    val front=viewerInMonitor(angularEnd.position,head.position,head.rotation)
    check(near(front[0],0f) && near(front[1],0f) && front[2]<0f)
    check(relocated.fixedMagnifiers==angularStart.fixedMagnifiers)
    check(relocated.systemPanels==angularStart.systemPanels && relocated.referencePlacement==angularStart.referencePlacement)
    val carry=originTransform(startOrigin,angularEnd)
    val startEye=originTransform(Pose(),startOrigin)(Pose(FloatArray(3){angularStart.layoutSeat.position(1.2f)[it]*2f}))
    val endEye=carry(startEye)
    check(endEye.position.indices.all{near(endEye.position[it],head.position[it])})
    fun checkTransport(before:Pose,after:Pose){
        val startLocal=viewerInMonitor(before.position,startEye.position,startEye.rotation)
        val endLocal=viewerInMonitor(after.position,endEye.position,endEye.rotation)
        check(startLocal.indices.all{near(startLocal[it],endLocal[it])})
        val expected=carry(before)
        check(expected.rotation.indices.all{near(expected.rotation[it],after.rotation[it])})
    }
    for((name,screens) in angularStart.layouts){
        screens.zip(relocated.layouts.getValue(name)).forEach{(before,after)->
            checkTransport(before.pose,after.pose)
            check(before.physicalWidthM==after.physicalWidthM && before.physicalHeightM==after.physicalHeightM)
        }
    }
    checkTransport(angularStart.control.pose,relocated.control.pose)
    for(record in angularStart.fixedMagnifiers+angularStart.systemPanels+listOfNotNull(angularStart.referencePlacement)){
        val local=record.pose.copy(position=FloatArray(3){record.pose.position[it]*2f})
        checkTransport(originTransform(Pose(),startOrigin)(local),originTransform(Pose(),angularEnd)(local))
    }
 }

 val authoredScreen=old.layouts.getValue("Desk").single()
 val focusScreen=authoredScreen.copy(physicalWidthM=authoredScreen.physicalWidthM*8,
     pose=Pose(floatArrayOf(-2f,-2f,-2f)),viewCenterU=.75f)
 val transientFocus=old.copy(unfocusedDesktop=authoredScreen,layouts=mutableMapOf("Desk" to mutableListOf(focusScreen)))
 val clear=transientFocus.withoutDesktopFocus()
 val resetSources=listOf(Triple("desktop",1920,1080))
 val resetViewer=Pose(floatArrayOf(.2f,-.3f,.1f),floatArrayOf(0f,0f,.70710677f,.70710677f))
 val resetAngles=floatArrayOf(.65f,.4f)
 val resetModern=transientFocus.resetDesktopForViewer(resetSources,resetViewer,resetAngles,1f)
 check(resetModern.toLayoutRecords().samePlacement(clear.resetDesktopAroundSeat(resetViewer,1f).toLayoutRecords()))
 val resizedFocus=transientFocus.copy(unfocusedDesktop=explicitlyScaled)
 val resetResized=resizedFocus.resetDesktopForViewer(resetSources,resetViewer,resetAngles,1f)
 check(near(resetResized.layouts.getValue("Desk").single().physicalWidthM,explicitlyScaled.physicalWidthM))
 check(near(resetResized.layouts.getValue("Desk").single().physicalHeightM,explicitlyScaled.physicalHeightM))
 val focusRect=floatArrayOf(.45f,.45f,.55f,.55f)
 val cappedFocus=focusDesktopRegion(original,focusRect,resetViewer,.65f,.4f,1f,true,original.pose,original)
 val expandedFocus=focusDesktopRegion(original,focusRect,resetViewer,.65f,.4f,1f,true,original.pose,explicitlyScaled)
 check(expandedFocus.physicalWidthM>cappedFocus.physicalWidthM)
 check(expandedFocus.physicalWidthM*(focusRect[2]-focusRect[0])<=explicitlyScaled.physicalWidthM+.00001f)
 check(expandedFocus.physicalHeightM*(focusRect[3]-focusRect[1])<=explicitlyScaled.physicalHeightM+.00001f)
 val legacyFocused=transientFocus.copy(unfocusedDesktop=null)
 val resetLegacy=legacyFocused.resetDesktopForViewer(resetSources,resetViewer,resetAngles,1f)
 val legacyDesktop=resetLegacy.layouts.getValue(resetLegacy.activeLayout).first()
 check(legacyDesktop.viewCenterU==.5f && legacyDesktop.viewCenterV==.5f)
 check(resetLegacy.fixedMagnifiers==transientFocus.fixedMagnifiers)

 check(clear.layouts.getValue("Desk").single()===authoredScreen && clear.unfocusedDesktop==null)
 val focusedReSeated=transientFocus.seatOrigin(Pose(floatArrayOf(1f,2f,3f)),2f,1f).withoutDesktopFocus()
 check(focusedReSeated.toLayoutRecords().samePlacement(old.toLayoutRecords()))
 check(transientFocus.withDesktopFrom(old).layouts.getValue("Desk").single().physicalWidthM==authoredScreen.physicalWidthM)

 val recordsBeforeUndo=old.toLayoutRecords()
 val farControl=recordsBeforeUndo.control.copy(eyeOffset=listOf(22851.2f,-11756.261f,15282.831f))
 val farSnapshot=recordsBeforeUndo.copy(control=farControl)
 check(farSnapshot.samePlacement(farSnapshot.copy(control=farControl.copy(eyeOffset=listOf(22851.2f,-11756.259f,15282.832f)))))
 check(!farSnapshot.samePlacement(farSnapshot.copy(control=farControl.copy(width=farControl.width+.01f))))

 val large=MonitorMesh(32f,18f,floatArrayOf(0f,0f,1.2f),columns=32,rows=20,focus=floatArrayOf(0f,0f))
 check(large.innerRadius in 0f..large.radius)
 for(i in large.indices.indices step 3){
     val center=FloatArray(3){axis->(0..2).sumOf{large.positions[large.indices[i+it]*3+axis].toDouble()}.toFloat()/3f}
     check(radius(FloatArray(3){center[it]-large.eye[it]})>=large.innerRadius-.00001f)
 }
 val rangeFixture=scaledOriginWorkspace.copy(control=PanelPlacement(Pose(floatArrayOf(.3f,.4f,-1.4f)),.8f,.48f))
 val rangeRecords=rangeFixture.toLayoutRecords()
 val rangeEye=checkNotNull(rangeFixture.workspaceSeat(2f))
 for((nearest,farthest) in listOf(.6f to 1.2f,.9f to 2f,1.35f to 1.8f)){
    val next=rangeFixture.withViewingDistances(nearest,farthest)
    check(next.toLayoutRecords().samePlacement(rangeRecords))
    val newEye=checkNotNull(next.workspaceSeat(2f))
    check(rangeEye.position.indices.all{near(rangeEye.position[it],newEye.position[it])})
    check(rangeEye.rotation.indices.all{near(rangeEye.rotation[it],newEye.rotation[it])})
    check(next.cursorMapReference===rangeFixture.cursorMapReference)
    check(next.withViewingDistances(.9f,1.2f).toLayoutRecords().samePlacement(rangeRecords))
    val refocused=transientFocus.withViewingDistances(nearest,farthest)
    check(refocused.unfocusedDesktop!=null)
    check(refocused.withoutDesktopFocus().toLayoutRecords().samePlacement(old.toLayoutRecords()))
 }
 val legacyDesk=MonitorPlacement("legacy","existing-0",Pose(floatArrayOf(0f,0f,-1.5f)),.6f,.375f,0f,3456,2160,60)
 val record=FixedMagnifierPlacement("m",Pose(floatArrayOf(.1f,.05f,.2f)),.3f,.2f)
 val legacy=WorkspaceFile(layouts=mutableMapOf("Desk" to mutableListOf(legacyDesk)),fixedMagnifiers=listOf(record),systemPanels=listOf(record),nearestDistanceM=.9f,farthestDistanceM=1.5f)
 val relayered=legacy.withViewingDistances(.9f,1.2f)
 val desk=relayered.layouts["Desk"]!!.single()
 check(kotlin.math.abs(desk.pose.position[2]+1.2f)<.00001f && kotlin.math.abs(desk.physicalWidthM-.48f)<.00001f)
 val magnifierRatio=ViewLayers.layer(3,.9f,1.2f)/ViewLayers.layer(3,.9f,1.5f)
 val moved=relayered.fixedMagnifiers.single()
 check(kotlin.math.abs(moved.widthM-.3f*magnifierRatio)<.00001f && kotlin.math.abs(moved.pose.position[0]-.1f*magnifierRatio)<.00001f)
 check(kotlin.math.abs(relayered.systemPanels.single().widthM-.3f*ViewLayers.layer(2,.9f,1.2f)/ViewLayers.layer(2,.9f,1.5f))<.00001f)
 check(relayered.nearestDistanceM==.9f && relayered.farthestDistanceM==1.2f)
 val back=relayered.withViewingDistances(.9f,1.5f)
 check(kotlin.math.abs(back.layouts["Desk"]!!.single().physicalWidthM-.6f)<.0001f && kotlin.math.abs(back.fixedMagnifiers.single().widthM-.3f)<.0001f)
}
"""
)
run_check("WorkspaceRegressionsCheck", code)
print(
    "PASS opaque video coverage, exact flat/curved mesh holes, full-coverage fast path, viewer-relative restart rotation/translation and retained dimensions"
)
