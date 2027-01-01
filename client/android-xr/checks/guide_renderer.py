#!/usr/bin/env python3
"""Run the production grab guides and layout axes against recording SceneCore substitutes."""

import json
import struct
from pathlib import Path

from kotlin_harness import production, run_check

platform = """
import kotlinx.coroutines.*
internal object Native {
    val lines=mutableListOf<String>()
    val calls=mutableListOf<String>()
    private var used=0
    var strict=true
    /** A native call. Unless it only moves something, a journal line of its own must precede it. */
    fun call(what:String,operation:String?=null) {
        calls.add(what)
        if(operation==null || !strict)return
        check(lines.size>used && lines.last().contains("op=$operation ")){"$what without its journal line; last: ${lines.lastOrNull()}"}
        used=lines.size
    }
}
internal object SystemClock { var now=1000L;fun uptimeMillis()=now }
internal data class IntSize2d(val width:Int,val height:Int)
internal data class FloatSize2d(val width:Float,val height:Float)
internal data class Vector3(val x:Float,val y:Float,val z:Float) {
    val length get()=kotlin.math.sqrt(x*x+y*y+z*z)
    operator fun plus(o:Vector3)=Vector3(x+o.x,y+o.y,z+o.z)
    operator fun minus(o:Vector3)=Vector3(x-o.x,y-o.y,z-o.z)
    operator fun times(s:Float)=Vector3(x*s,y*s,z*s)
    fun toNormalized()=this*(1f/length)
    companion object { val Right=Vector3(1f,0f,0f) }
}
internal data class Quaternion(val x:Float,val y:Float,val z:Float,val w:Float) {
    companion object {
        fun fromRotation(from:Vector3,to:Vector3)=quaternionBetween(floatArrayOf(from.x,from.y,from.z),floatArrayOf(to.x,to.y,to.z)).let{Quaternion(it[0],it[1],it[2],it[3])}
        fun fromLookTowards(forward:Vector3,up:Vector3)=fromRotation(Vector3(0f,0f,1f),forward)
    }
}
internal data class ScenePose(val translation:Vector3,val rotation:Quaternion=Quaternion(0f,0f,0f,1f))
internal data class Pose(val position:FloatArray,val rotation:FloatArray=floatArrayOf(0f,0f,0f,1f))
internal class Lifecycle { enum class State {DESTROYED,RESUMED};var currentState=State.RESUMED }
internal class LifecycleOwner {
    val lifecycle=Lifecycle()
    val lifecycleScope=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
}
internal object Log { fun e(tag:String,text:String,failure:Throwable)=0 }
internal class Session { val lifecycleOwner=LifecycleOwner() }
internal class InputEvent
internal class InteractableComponent
internal object NativeMonitorInput { fun create(session:Session,listener:(InputEvent)->Unit)=InteractableComponent() }
internal object SurfaceInput { var works=true;fun disableCollider(surface:SurfaceEntity):Boolean{Native.call("collider-disable","collider-disable");return works} }
internal open class Entity(val name:String="") {
    var isDisposed=false
    @JvmField var enabled=true
    var parent:Entity?=null
        set(value){check(!isDisposed);Native.call("parent $name ${value!=null}","parent");field=value}
    fun setEnabled(value:Boolean){check(!isDisposed);Native.call("enabled $name $value","enabled");enabled=value}
    fun setPose(value:ScenePose){Native.call("pose $name $value")}
    fun setScale(value:Float){Native.call("scale $name $value")}
    fun setScale(value:Vector3){Native.call("scale $name $value")}
    fun setAlpha(value:Float){Native.call("alpha $name $value")}
    fun addComponent(value:InteractableComponent):Boolean{Native.call("collider $name","collider-attach");return true}
    fun dispose(){check(!isDisposed);Native.call("dispose $name","dispose");isDisposed=true}
    companion object { fun create(session:Session,name:String):Entity{Native.call("create $name","create");return Entity(name)} }
}
internal class GltfModel(val asset:String) {
    var instances=0
    fun close(){check(GltfModelEntity.all.none{it.model===this && !it.isDisposed}){"Released before its instance"};Native.call("release $asset");closed.add(asset)}
    companion object {
        val closed=mutableListOf<String>()
        var loads=0
        var waiting:kotlinx.coroutines.CompletableDeferred<Unit>?=null
        suspend fun create(session:Session,path:java.nio.file.Path):GltfModel{Native.call("load $path","gltf-load");loads++;waiting?.await();return GltfModel(path.toString())}
    }
}
internal class GltfModelEntity(val model:GltfModel,name:String):Entity(name) {
    class Node {
        var localPose=ScenePose(Vector3(0f,0f,0f));set(value){Native.call("node pose");field=value}
        var localScale=Vector3(1f,1f,1f);set(value){Native.call("node scale");field=value}
    }
    init {check(++model.instances==1){"A second instance copies the material"}}
    val nodes=List(28){Node()}
    companion object { val all=mutableListOf<GltfModelEntity>();fun create(session:Session,model:GltfModel,parent:Entity):GltfModelEntity{Native.call("create outline","create");return GltfModelEntity(model,"outline${all.size}").also{all.add(it)}} }
}
internal class Paint { var shader:Any?=null }
internal class LinearGradient { constructor(a:Float,b:Float,c:Float,d:Float,colors:IntArray,stops:FloatArray,mode:Any);constructor(a:Float,b:Float,c:Float,d:Float,from:Int,to:Int,mode:Any) }
internal class Shader { enum class TileMode {CLAMP} }
internal class PorterDuff { enum class Mode {SRC} }
internal object Color { fun rgb(r:Int,g:Int,b:Int)=r*65536+g*256+b }
internal class Canvas { val width=8;val height=8;fun drawPaint(paint:Paint){};fun drawColor(color:Int){};fun drawColor(color:Int,mode:Any){} }
internal class Surface { fun lockCanvas(area:Any?)=Canvas();fun unlockCanvasAndPost(canvas:Canvas){Native.call("draw")} }
internal class SurfaceEntity(name:String):Entity(name) {
    fun getSurface()=Surface()
    fun setSurfacePixelDimensions(size:IntSize2d){Native.call("pixels $size","texture-size")}
    enum class SuperSampling { NONE }
    enum class MediaBlendingMode { TRANSPARENT,OPAQUE }
    interface Shape {
        class Quad(val extents:FloatSize2d):Shape
        class TriangleMesh(val positions:java.nio.FloatBuffer,val texCoords:java.nio.FloatBuffer,val indices:java.nio.IntBuffer?=null)
        class CustomMesh(val leftEye:TriangleMesh,val rightEye:TriangleMesh?=null):Shape
    }
    companion object {
        val all=mutableListOf<SurfaceEntity>()
        fun create(session:Session,shape:Shape,parent:Entity?,superSampling:SuperSampling,mediaBlendingMode:MediaBlendingMode):SurfaceEntity{Native.call("create surface","create");return SurfaceEntity("surface${all.size}").also{all.add(it)}}
    }
}
"""
guides = production(
    "GrabGuideRenderer.kt",
    "GrabOutlines.kt",
    "GuideBeams.kt",
    "LayoutOriginMarker.kt",
    "WorldLayoutAxes.kt",
    "NativeNodeState.kt",
)
for namespace in (
    "androidx.xr.runtime.math.",
    "androidx.xr.scenecore.",
    "androidx.lifecycle.",
    "android.graphics.",
    "android.os.",
    "android.util.",
):
    guides = guides.replace(namespace, "")
# These files use SceneCore's Pose; the others use the workspace's.
guides = guides.replace("Pose(", "ScenePose(").replace("Pose?", "ScenePose?")
guides = guides.replace("<Pose>", "<ScenePose>")
guides = guides.replace("value: Pose)", "value: ScenePose)").replace(
    "setScenePose(", "setPose("
)
sources = guides + production(
    "LayoutGuideInk.kt",
    "GrabGuide.kt",
    "LayoutOrigin.kt",
    "VectorMath.kt",
    "PoseMath.kt",
    "VideoGeometry.kt",
    "MonitorMesh.kt",
    "MeshBlocks.kt",
    "ViewProjection.kt",
    "BoundedHistory.kt",
    "NativeSurfaceResources.kt",
    "NativeJournal.kt",
    "VideoSurfaceTransactions.kt",
)
checks = """
internal fun facingMagnifierRotation(center:FloatArray,viewer:Pose,horizontal:FloatArray)=horizontal
internal fun levelOriginRotation(position:FloatArray,seat:Pose)=seat.rotation
internal fun lateralHandDelta(delta:FloatArray,sight:FloatArray)=delta

suspend fun main() {
    NativeJournal.install(1,{SystemClock.now}){Native.lines.add(it)}
    val session=Session();val desk=Entity("desk")
    val renderer=GrabGuideRenderer.create(session)
    check(GltfModel.loads==1)
    var gate=true
    val surfaces:(NativeTag,String,()->Unit)->Boolean={_,_,create->if(gate)create();gate}
    fun square(size:Float,collapsed:Boolean=false):GrabGuide {
        val corners=listOf(floatArrayOf(-size,size,-1f),floatArrayOf(size,size,-1f),floatArrayOf(size,-size,-1f),floatArrayOf(-size,-size,-1f))
        // Two neighbouring corners in one place give edges without a length.
        val shown=if(collapsed) listOf(corners[0],corners[0],corners[2],corners[3]) else corners
        val hands=listOf(floatArrayOf(-.1f,0f,-.4f),floatArrayOf(.1f,0f,-.4f))
        return GrabGuide(corners,shown.take(2),hands,1f,floatArrayOf(0f,0f,0f),shown)
    }
    fun frame(vararg guides:GrabGuide) {
        SystemClock.now+=100
        renderer.update(desk,guides.toList(),2f,surfaces,surfaces)
        renderer.updateRays(desk,mapOf("LEFT" to (floatArrayOf(-.1f,0f,0f) to floatArrayOf(-.1f,.1f,-1f))),1f,false,surfaces)
    }
    gate=false
    repeat(5){frame(square(.4f))}
    check(GltfModelEntity.all.isEmpty() && SurfaceEntity.all.isEmpty()) // A closed gate creates nothing.
    gate=true
    frame(square(.4f))
    val outline=GltfModelEntity.all.single()
    check(!outline.enabled && outline.parent===desk) // The whole outline is one native object, hidden until it has settled.
    repeat(2){frame(square(.4f))}
    check(!outline.enabled)
    frame(square(.4f))
    check(outline.enabled)
    repeat(10){frame(square(.4f))}
    check(GltfModelEntity.all.size==1 && SurfaceEntity.all.size==2)
    fun long(part:Int)=outline.nodes[part].localScale.x
    check((0 until 24).all{kotlin.math.abs(long(it)-.8f/6)<1e-4f}) // Six parts for each side of .8 units.
    check((24 until 26).all{long(it)==.004f} && (26 until 28).all{long(it)==.006f})
    check(outline.nodes[0].localPose.translation.let{kotlin.math.abs(it.x+.4f-.4f/6)<1e-4f && it.y==.4f && it.z==-1f})
    check(outline.nodes[24].localPose.translation.x<0f && outline.nodes[25].localPose.translation.x>0f) // Left hand, right hand.
    var calls=Native.calls.size
    frame(square(.4f))
    check(Native.calls.drop(calls).none{it.startsWith("enabled") || it.startsWith("parent") || it.startsWith("create") || it.startsWith("node")})

    // An edge without a length is too small to be seen, and comes back when it has one again.
    frame(square(.4f,collapsed=true))
    check((0 until 24).count{long(it)<1e-5f}==6)
    frame(square(.4f))
    check((0 until 24).none{long(it)<1e-5f}){"An edge stays hidden after the outline recovered"}
    frame()
    check(!outline.enabled)

    // A second outline at the same time waits for a model of its own, without touching the first.
    val loaded=kotlinx.coroutines.CompletableDeferred<Unit>();GltfModel.waiting=loaded
    repeat(5){frame(square(.4f),square(.3f))}
    check(GltfModel.loads==2 && GltfModelEntity.all.size==1 && outline.enabled)
    loaded.complete(Unit);GltfModel.waiting=null
    repeat(5){frame(square(.4f),square(.3f))}
    check(GltfModelEntity.all.size==2 && GltfModelEntity.all.all{it.enabled} && GltfModel.loads==2)
    frame(square(.4f))
    check(outline.enabled && !GltfModelEntity.all[1].enabled)
    frame()

    val viewer=Pose(floatArrayOf(0f,0f,0f));val origin=Pose(floatArrayOf(0f,0f,-1f))
    val guide=layoutOriginGuide(origin,viewer,.6f,1.2f,true)!!
    repeat(8){SystemClock.now+=400;renderer.updateLayoutOrigin(desk,guide,1f,2f,surfaces){}}
    check(SurfaceEntity.all.size==7) // Two beams, the marker, its collider, two axes and their connector.
    val markers=SurfaceEntity.all.drop(2).take(2)
    check(markers.all{it.enabled && it.parent===desk})
    renderer.updateLayoutOrigin(desk,null,1f,2f,surfaces){}
    check(markers.none{it.enabled})
    renderer.updateLayoutOrigin(desk,guide,1f,2f,surfaces){}

    renderer.close();renderer.close()
    check(markers.none{it.isDisposed || it.enabled || it.parent!=null}) // SceneCore may still hold their material.
    check(GltfModelEntity.all.all{it.isDisposed} && GltfModel.closed.size==2 && Native.calls.last().startsWith("release"))

    // A model that arrives after the renderer was closed is released. The journal does not repeat
    // that a second renderer hides its outline, because the first one ended hidden too.
    Native.strict=false
    val late=GrabGuideRenderer.create(session);GltfModel.closed.clear()
    val gateOpen=kotlinx.coroutines.CompletableDeferred<Unit>()
    val two=listOf(square(.4f),square(.3f))
    GltfModel.waiting=gateOpen;late.update(desk,two,2f,surfaces,surfaces)
    late.close();check(GltfModel.closed.size==1)
    gateOpen.complete(Unit);check(GltfModel.closed.size==2)
    println("Passed: an outline is one gated instance of its own model, hidden edges recover, layout markers are retained, and every native lifetime call has its own journal line")
}
"""
run_check(
    "GuideRendererCheck",
    platform + sources + checks,
    libraries=("kotlinx-coroutines-core-jvm",),
)

# The app addresses the parts by their place in the model: 24 edges, two pinches, two held places.
asset = Path(__file__).parents[1] / "app/src/main/assets/grab-guides/grab-outline.glb"
data = asset.read_bytes()
model = json.loads(data[20 : 20 + struct.unpack("<I", data[12:16])[0]])
assert model["scenes"][0]["nodes"] == list(range(28))
assert [node["mesh"] for node in model["nodes"]] == [0] * 24 + [1, 2, 1, 2]
