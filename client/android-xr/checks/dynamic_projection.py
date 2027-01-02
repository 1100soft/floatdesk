#!/usr/bin/env python3
"""Sphere/tangent geometry, inverse input and tracking recovery without XR dependencies."""

from kotlin_harness import production, run_check


code = (
    production(
        "MonitorMesh.kt",
        "MeshBlocks.kt",
        "InteractionPatches.kt",
        "MonitorRayHit.kt",
        "VectorMath.kt",
        "ViewProjection.kt",
        "ViewerGeometry.kt",
        "TrackingGuard.kt",
        "HeadSettling.kt",
    )
    + """
fun main() {
 fun length(a:FloatArray)=kotlin.math.sqrt(a.sumOf {(it*it).toDouble()}).toFloat()
 fun minus(a:FloatArray,b:FloatArray)=FloatArray(3){a[it]-b[it]}
 fun near(a:FloatArray,b:FloatArray,tolerance:Float=.0002f) {check(length(minus(a,b))<tolerance){"${a.contentToString()} != ${b.contentToString()}"}}
 fun dot(a:FloatArray,b:FloatArray)=(0..2).sumOf {(a[it]*b[it]).toDouble()}.toFloat()
 for(eye in listOf(floatArrayOf(0f,0f,1.2f),floatArrayOf(.4f,-.3f,.8f))) {
  var previous:FloatArray?=null
  for(focus in listOf(floatArrayOf(-.9f,0f),floatArrayOf(0f,0f),floatArrayOf(.9f,0f),floatArrayOf(.6f,.4f),floatArrayOf(0f,.55f),floatArrayOf(0f,-.55f))) {
   val mesh=MonitorMesh(1.8f,1.1f,eye,focus=focus)
   check(previous==null || !previous.contentEquals(mesh.positions));previous=mesh.positions.copyOf()
   near(mesh.project(floatArrayOf(0f,0f,0f)),floatArrayOf(0f,0f,0f)) // The desktop center does not drift while looking around.
   for(i in mesh.positions.indices step 3) check(kotlin.math.abs(length(minus(mesh.positions.copyOfRange(i,i+3),eye))-mesh.radius)<.00001f)
   // The viewed axes become straight great circles, while peripheral edges retain curvature.
   fun camera(p:FloatArray):FloatArray {val ray=minus(p,eye);val z=-dot(ray,mesh.frameNormal);return floatArrayOf(dot(ray,mesh.frameTangentX)/z,dot(ray,mesh.frameTangentY)/z)}
   for(axis in 0..1) {
    val points=(0..20).map {i->val t=i/20f;val x=if(axis==0) focus[0] else -.9f+1.8f*t;val y=if(axis==1) focus[1] else -.55f+1.1f*t;camera(mesh.project(floatArrayOf(x,y,0f)))}
    for(p in points) check(kotlin.math.abs(p[axis])<.002f) // All visible points lie on the focused axis.
   }
   if(focus[0]==0f && focus[1]==0f) {
    val top=camera(mesh.project(floatArrayOf(.9f,.5f,0f)))
    val mid=camera(mesh.project(floatArrayOf(.9f,0f,0f)))
    check(kotlin.math.abs(top[0]-mid[0])>.01f) // A full planar-looking gnomonic map must fail this test.
   }
   val patches=interactionPatches(mesh);check(patches.size==192)
   fun rotate(v:FloatArray,q:FloatArray):FloatArray {
    val t=floatArrayOf(2*(q[1]*v[2]-q[2]*v[1]),2*(q[2]*v[0]-q[0]*v[2]),2*(q[0]*v[1]-q[1]*v[0]))
    return floatArrayOf(v[0]+q[3]*t[0]+q[1]*t[2]-q[2]*t[1],v[1]+q[3]*t[1]+q[2]*t[0]-q[0]*t[2],v[2]+q[3]*t[2]+q[0]*t[1]-q[1]*t[0])
   }
   for(row in 0 until 8) for(col in 0 until 12) for(part in 0..1) {
    fun p(x:Int,y:Int)=mesh.project(floatArrayOf(((col+x)/12f-.5f)*mesh.width,(.5f-(row+y)/8f)*mesh.height,0f))
    val expected=if(part==0) listOf(p(0,0),p(0,1),p(1,0)) else listOf(p(1,0),p(0,1),p(1,1))
    val patch=patches[(row*12+col)*2+part]
    for((index,v) in listOf(floatArrayOf(0f,0f,0f),floatArrayOf(1f,0f,0f),floatArrayOf(0f,1f,0f)).withIndex()) {
     val child=rotate(v,patch.childRotation);val scaled=FloatArray(3){child[it]*patch.scale[it]};val parent=rotate(scaled,patch.rotation)
     near(FloatArray(3){patch.center[it]+parent[it]},expected[index])
    }
   }
   val identity=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
   for(x in listOf(-.89f,-.45f,0f,.45f,.89f)) for(y in listOf(-.54f,0f,.54f)) {
    val pixel=floatArrayOf(x,y,0f);val hit=mesh.project(pixel);near(mesh.unproject(hit)!!,pixel)
    // A coarse patch hit on the same hand ray must resolve the exact visible contact.
    val origin=floatArrayOf(.15f,-.1f,eye[2]-.1f);val direction=minus(hit,origin)
    val patchHit=FloatArray(3){hit[it]-.005f*direction[it]}
    near(eventMatrixHit(patchHit,identity,mesh.width,mesh.height,mesh,rayDirection=direction,rayOrigin=origin)!!,meshRayHit(mesh,origin,direction)!!)
   }
  }
 }
 // A ray meets every part of every mesh, also where the grid does not divide into whole blocks.
 val grid=MonitorMesh(1.6f,1f,floatArrayOf(.1f,.2f,1.1f),columns=22,rows=14)
 for(mesh in listOf(grid,grid.forSphericalAperture(.9f,.5f),grid.uniformlyScaled(1.6f),MonitorMesh(1.6f,1f,floatArrayOf(0f,0f,1f),planar=true),
   MonitorMesh(24f,14f,floatArrayOf(0f,0f,.6f),focus=floatArrayOf(2f,-1f),minimumGeometryRadius=1.5f))) {
  val covered=IntArray(mesh.columns*mesh.rows)
  for(b in 0 until mesh.blocks.count) for(row in mesh.blocks.firstRow(b)..mesh.blocks.lastRow(b)) for(col in mesh.blocks.firstColumn(b)..mesh.blocks.lastColumn(b)) covered[row*mesh.columns+col]++
  check(covered.all{it==1})
  for(row in 0 until mesh.rows) for(col in 0 until mesh.columns) for(corner in 0..1) {
   val first=(row*mesh.columns+col)*6+corner*3
   val middle=FloatArray(3){axis->(0..2).sumOf{mesh.positions[mesh.indices[first+it]*3+axis].toDouble()}.toFloat()/3f}
   for(length in listOf(.3f,1f,7f)) {
    val hit=meshRayHit(mesh,mesh.eye,FloatArray(3){(middle[it]-mesh.eye[it])*length})
    check(hit!=null && length(minus(hit,mesh.eye))<=length(minus(middle,mesh.eye))*1.0001f){"$row $col ${hit?.toList()}"}
   }
  }
  check(meshRayHit(mesh,mesh.eye,floatArrayOf(0f,0f,1f))==null || mesh.width>20f)
  check(meshRayHit(grid,grid.eye,FloatArray(3){grid.eye[it]-grid.positions[it]})==null) // Behind the ray.
 }
 val focusReference=MonitorMesh(1.8f,1.1f,floatArrayOf(0f,0f,1.2f),focus=floatArrayOf(0f,0f))
 for(x in listOf(-.9f,0f,.9f)) {
  val direction=minus(focusReference.project(floatArrayOf(x,0f,0f)),focusReference.eye)
  val selected=sphericalViewFocus(focusReference,direction)!!
  check(kotlin.math.abs(selected[0]-x)<.00002f && kotlin.math.abs(selected[1])<.00002f)
 }
 val outward=sphericalViewFocus(focusReference,floatArrayOf(1f,0f,-.5f))!!
 check(outward[0]==.9f) // Looking past the old boundary still focuses the visible edge.
 val centerMesh=MonitorMesh(1.8f,1.1f,floatArrayOf(0f,0f,1.2f),focus=floatArrayOf(0f,0f))
 val edgeMesh=MonitorMesh(1.8f,1.1f,floatArrayOf(0f,0f,1.2f),focus=floatArrayOf(.9f,0f))
 fun topChord(m:MonitorMesh)=length(minus(m.project(floatArrayOf(-.9f,.55f,0f)),m.project(floatArrayOf(.9f,.55f,0f))))
 check(kotlin.math.abs(topChord(centerMesh)-topChord(edgeMesh))>.0005f) // Real deformation, not a rigid panel rotation.
 for(w in listOf(20f,60f)) for(sx in listOf(-1f,1f)) for(sy in listOf(-1f,1f)) {
  val m=MonitorMesh(w,w*.625f,floatArrayOf(0f,0f,.2f),focus=floatArrayOf(sx*w*.5f,sy*w*.625f*.5f))
  for(i in m.positions.indices step 3) {
   val ray=FloatArray(3){m.positions[i+it]-m.eye[it]}
   val f=m.focus!!
   val x=(m.texCoords[i/3*2]-.5f)*m.width-f[0]
   val y=(.5f-m.texCoords[i/3*2+1])*m.height-f[1]
   check(length(ray).isFinite() && kotlin.math.abs(length(ray)-m.radius)<.0001f)
   check(-dot(ray,m.frameNormal)/m.radius > kotlin.math.cos(Math.PI-.009).toFloat()) // Before the antipodal overlap.
   check(m.focus!!.contentEquals(floatArrayOf(sx*w*.5f,sy*w*.625f*.5f)))
  }
 }
 val formerlyLimited=MonitorMesh(3.8809047f,2.4255652f,floatArrayOf(0f,0f,1.9066529f),focus=floatArrayOf(0f,0f))
 check(kotlin.math.abs(formerlyLimited.radiansPerMeter*formerlyLimited.radius-1f)<.00001f) // Recorded release crossed the obsolete 2.2-radian bound.
 val nearWrap=MonitorMesh(5f,3.125f,floatArrayOf(0f,0f,1f),focus=floatArrayOf(0f,0f))
 check(kotlin.math.abs(nearWrap.radiansPerMeter-1f)<.00001f) // Beyond the old hemisphere cap, still before overlap.
 val atLimit=MonitorMesh(50f,31.25f,floatArrayOf(0f,0f,1f),focus=floatArrayOf(25f,15.625f))
 check(atLimit.radiansPerMeter==1f && atLimit.focus!!.contentEquals(floatArrayOf(25f,15.625f))) // No gaze clamp or global scale collapse.
 val verticalRecovery=TrackingRecovery()
 val origin=floatArrayOf(0f,0f,0f);val orientation=floatArrayOf(0f,0f,0f,1f)
 verticalRecovery.update(0,true,origin,orientation,1f)
 verticalRecovery.update(10,false,null,null,1f)
 check(verticalRecovery.update(400,true,floatArrayOf(0f,-12f,0f),orientation,1f)!=null) // Restore app content after a floor-origin jump.
 val recovery=TrackingRecovery();val p=floatArrayOf(0f,0f,0f);val q=floatArrayOf(0f,0f,0f,1f)
 check(recovery.update(0,true,p,q,1f)==null)
 check(recovery.update(20,false,null,null,1f)==null)
 check(recovery.update(100,true,p,q,1f)==null) // A short gap is harmless.
 recovery.update(120,false,null,null,1f)
 check(recovery.update(500,true,floatArrayOf(.01f,0f,0f),q,1f)==null) // Small drift stays world locked.
 recovery.update(520,false,null,null,1f)
 val restored=recovery.update(900,true,floatArrayOf(2f,0f,0f),q,1f)!!
 near(restored.first,floatArrayOf(.01f,0f,0f))
 check(recovery.update(920,true,floatArrayOf(2f,0f,0f),q,1f)==null)
 recovery.update(940,false,null,null,1f)
 check(recovery.update(1300,true,floatArrayOf(2f,0f,0f),floatArrayOf(0f,.70710677f,0f,.70710677f),1f)!=null)
 // A pause between two frames of the app is no tracking loss: a turn meanwhile is the wearer's own.
 val turnedHead=floatArrayOf(0f,.34202f,0f,.93969f)
 fun afterGap(gap:(TrackingGuard)->Unit,at:Long,position:FloatArray):Boolean {
  val guard=TrackingGuard();val recovering=TrackingRecovery();var rebased=false
  fun frame(now:Long,pose:FloatArray,rotation:FloatArray) {
   val reliable=guard.update(now,pose,rotation,1f)
   if(!reliable)recovering.update(now,false,null,null,1f)
   else if(recovering.update(now,true,pose,rotation,1f,guard.onlyPaused)!=null)rebased=true
  }
  for(now in 0L..400L step 20)frame(now,p,q)
  gap(guard);recovering.update(420,false,null,null,1f)
  for(now in at..at+400 step 20)frame(now,position,turnedHead)
  return rebased
 }
 check(!afterGap({},900,p)) // 40 degrees in a pause of half a second.
 check(afterGap({},900,floatArrayOf(.5f,0f,0f))) // Nobody moves that far meanwhile.
 check(afterGap({it.update(420,null,null,1f)},900,p)) // The system lost the head.
 check(afterGap({},420,p)) // The same turn within one frame is a jump.
 // After a start or wake the layout goes along until the head rests.
 val settling=HeadSettling()
 check(!settling.active && settling.update(0,p,q,1f)==null)
 settling.begin(0)
 fun nod(angle:Double)=floatArrayOf(kotlin.math.sin(angle/2).toFloat(),0f,0f,kotlin.math.cos(angle/2).toFloat())
 for(now in 0L..1000L step 20)check(settling.update(now,p,nod(now*.0006),1f)==null) // Still looking up.
 var settledAt=0L
 for(now in 1020L..2000L step 20)if(settledAt==0L && settling.update(now,p,nod(.6+.01*(now%40)/20),1f)=="rest")settledAt=now
 check(settledAt in 1400L..1560L && !settling.active){"settled at $settledAt"}
 settling.begin(5000)
 for(now in 5000L..7480L step 20)check(settling.update(now,p,nod(now*.001),1f)==null)
 check(settling.update(7500,null,null,1f)=="limit" && !settling.active)
 println("PASS changing sphere vertices, straight viewed axes with curved peripheral edges, constant eye radius, reusable interaction patches and exact hand-ray resolution, tracking gap/jump recovery, own pauses, and a head that settles after a wake")
}
"""
)
run_check("DynamicProjectionCheck", code)
