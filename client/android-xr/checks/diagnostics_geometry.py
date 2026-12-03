#!/usr/bin/env python3
"""Diagnostics geometry and screen-spacing inversion without Android dependencies."""
from pathlib import Path
import subprocess,sys,tempfile
root=Path(__file__).parents[1]/'app/src/main/java/dev/floatdesk/client'
def body(name):return '\n'.join(l for l in (root/name).read_text().splitlines() if not l.startswith(('package ','import ')))
focus=body('FocusInteraction.kt').split('internal class FocusGestures')[0]
code='import kotlin.math.*\n'+body('MonitorMesh.kt')+body('VideoGeometry.kt')+focus+body('PointerControl.kt')+body('GazeStabilizer.kt')+body('VideoOutputSize.kt')+body('DiagnosticsGeometry.kt')+body('media/ScreenPresentation.kt')+r'''
fun main(){
 for(h in listOf(.25f,.4f,.7f))for(v in listOf(.2f,.4f,.6f))for(d in listOf(.35f,.55f)){
  val focused=focusViewHalfAngles(h,v);val innerY=tan(focused.second)*d
  val boxes=peripheralHudPanels(h,v,d)
  check(boxes.size==4)
  check(boxes[0].x+boxes[0].width*.5f<boxes[1].x-boxes[1].width*.5f)
  for(box in boxes){
   check(box.width>0 && box.height>0 && abs(box.width/box.height-2f)<.0001f)
   check(atan((abs(box.x)+box.width*.5f)/d)<h && atan((abs(box.y)+box.height*.5f)/d)<v)
   check(abs(box.y)-box.height*.5f>innerY) // Center has no panel or text, even transparently.
  }
 }

 // Gaze is blocked only on rendered HUD footprints, never in the central content area.
 val hitRegions=HudGazeRegions(.24f)
 for((index,patch) in hudForegroundPatches(.6f,.5f,.24f).withIndex()){
   check(hudPatchHit(floatArrayOf(0f,0f,0f),patch.position,patch))
   check(hitRegions.hit(floatArrayOf(0f,0f,0f),patch.position,.6f,.5f,true,true))
   check(hitRegions.hit(floatArrayOf(0f,0f,0f),patch.position,.6f,.5f,false,true)==(index>=2))
   check(!hitRegions.hit(floatArrayOf(0f,0f,0f),patch.position,.6f,.5f,true,false))
 }
 check(!hitRegions.hit(floatArrayOf(0f,0f,0f),floatArrayOf(0f,0f,-1f),.6f,.5f,true,true))
 // Flat mode must agree between HUD rendering and gaze interception.
 for(patch in hudForegroundPatches(.6f,.5f,.24f,false)){
   check(abs(patch.position[2]+.24f)<.00001f)
   check(patch.normal.contentEquals(floatArrayOf(0f,0f,1f)))
   check(hitRegions.hit(floatArrayOf(0f,0f,0f),patch.position,.6f,.5f,true,true,false))
 }
 // Every glyph region is one mesh in a single head-relative sphere, with no center collider.
 val layout=hudSurfaceLayout(.6f,.5f,.35f)
 check(layout.pixelWidth<=2048 && layout.pixelHeight<=2048)
 check(layout==hudSurfaceLayout(.60001f,.50001f,.35f))
 check(layout.regions.size==4 && layout.regions.none{it.contains(.5f,.5f)})
 val hudMesh=MonitorMesh(layout.width,layout.height,floatArrayOf(0f,0f,.35f),focus=floatArrayOf(0f,0f))
 val hudGeometry=clippedVideoGeometry(layout.width,layout.height,hudMesh,layout.regions.flatMap{listOf(it.left,it.top,it.right,it.bottom)}.toFloatArray(),0f)
 check(hudGeometry.positions.isNotEmpty())
 for(i in hudGeometry.texCoords.indices step 2)check(layout.regions.any{hudGeometry.texCoords[i]>=it.left-.00001f && hudGeometry.texCoords[i]<=it.right+.00001f && 1f-hudGeometry.texCoords[i+1]>=it.top-.00001f && 1f-hudGeometry.texCoords[i+1]<=it.bottom+.00001f})
 for(i in hudMesh.positions.indices step 3){
  val x=hudMesh.positions[i];val y=hudMesh.positions[i+1];val z=hudMesh.positions[i+2]-.35f
  check(abs(sqrt(x*x+y*y+z*z)-.35f)<.00001f)
 }
 // Large spheres must not contain giant chord triangles reaching the HUD radius.
 for(extent in listOf(30f,100f,500f,2000f)){
  val large=MonitorMesh(extent,extent*.6f,floatArrayOf(0f,0f,1.2f),focus=floatArrayOf(0f,0f))
  var minimum=1.2f
  for(i in large.indices.indices step 3){
   val center=FloatArray(3){axis->(0..2).sumOf{large.positions[large.indices[i+it]*3+axis].toDouble()}.toFloat()/3f-large.eye[axis]}
   val length=sqrt(center.sumOf{(it*it).toDouble()}).toFloat()
   // Every convex point in this triangle lies beyond the vertex-dot lower bound.
   for(j in 0..2){val vertex=large.indices[i+j]*3
    val bound=(0..2).sumOf{((large.positions[vertex+it]-large.eye[it])*center[it]/length).toDouble()}.toFloat()
    minimum=minOf(minimum,bound)
   }
  }
  check(minimum>1f){"Desktop triangles enter foreground: extent=$extent min=$minimum"}
  for(u in listOf(.49f,.5f,.51f)){
   val source=floatArrayOf((u-.5f)*extent,0f,0f)
   val hit=large.project(source,onTriangles=true);val restored=large.unproject(hit)!!
   check(abs(restored[0]-source[0])<extent*.0001f)
  }
 }
 for(eye in listOf(floatArrayOf(1.2f,0f,.001f),floatArrayOf(0f,0f,-1.2f),floatArrayOf(.001f,0f,-1.2f),floatArrayOf(.000001f,.000001f,-1.2f),floatArrayOf(.2f,.3f,-1.1f))){
  val side=MonitorMesh(20f,12f,eye,focus=floatArrayOf(0f,0f))
  check(side.positions.all{it.isFinite()} && side.tangentX.all{it.isFinite()} && side.tangentY.all{it.isFinite()})
  for(i in side.positions.indices step 3){
   val length=sqrt((0..2).sumOf{val d=side.positions[i+it]-eye[it];(d*d).toDouble()}).toFloat()
   check(abs(length-side.radius)<.00001f)
  }
 }
 val foreground=hudForegroundPatches(.6f,.5f,.35f)
 check(foreground.size==4)
 for(p in foreground){
  check(p.width>0f && p.height>0f && p.position.all{it.isFinite()} && p.vertices.all{it.isFinite()})
  for(i in p.vertices.indices step 2){check(p.vertices[i] in -.01f..800.01f && p.vertices[i+1] in -.01f..400.01f)}
  check(abs(p.position[1])>tan(focusViewHalfAngles(.6f,.5f).second)*.35f)
 }
 check(qualityOutputSize(5120,3200)==(5120 to 3200))
 val capped=qualityOutputSize(32000,18000);check(capped.first<=8192 && capped.second<=8192 && capped.first.toLong()*capped.second<=16777216)
 val spaced=ScreenPresentation(floatArrayOf(0f,0f,.4f,1f,.6f,0f,1f,1f),.1f)
 check(spaced.desktopBounds(FocusRect(.45f,0f,.55f,1f))==null)
 val source=spaced.desktopBounds(FocusRect(.02f,.05f,.38f,.95f))!!
 check(spaced.extendedDesktopPoint(1.05f,.5f)!!.first>1f)
 for(point in listOf(.1f to .2f,.9f to .8f,1.05f to .5f)){
  val display=spaced.extendedDisplayPoint(point.first,point.second)!!
  val restored=spaced.extendedDesktopPoint(display.first,display.second)!!
  check(abs(restored.first-point.first)<.0001f && abs(restored.second-point.second)<.0001f)
 }
 check(abs(source.left)<.0001f && abs(source.right-.4f)<.0001f && abs(source.top)<.0001f && abs(source.bottom-1f)<.0001f)
 val presented=ScreenPresentation.from(listOf(800 to 600,400 to 500),listOf(-800 to 0,0 to 100),.1f)
 val regions=presented.sourceRegions()
 check(regions.map{it.first}==listOf(FocusRect(-800f,0f,0f,600f),FocusRect(0f,100f,400f,600f)))
 for((_,displayed) in regions)check(presented.desktopPoint(displayed.centerU,displayed.centerV)!=null)
 check(presented.desktopPoint((regions[0].second.right+regions[1].second.left)*.5f,.5f)==null)
 println("PASS diagnostics geometry, output limits, and desktop spacing")
}
'''
# The prefix contains only focus value types, so no gesture-controller stubs are needed.
lib=Path(sys.argv[1]);stdlib=next(lib.glob('kotlin-stdlib-*.jar'))
with tempfile.TemporaryDirectory(prefix='floatdesk-detail-check-') as temp:
 p=Path(temp)/'ViewedCheck.kt';p.write_text(code.replace('dev.floatdesk.client.FocusRect','FocusRect'))
 subprocess.run(['java','-Xmx512m','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(stdlib),'-d',temp,str(p)],check=True)
 subprocess.run(['java','-Xmx128m','-cp',temp+':'+str(stdlib),'ViewedCheckKt'],check=True)
