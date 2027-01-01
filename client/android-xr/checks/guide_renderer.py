#!/usr/bin/env python3
"""Run the production grab guides and layout axes against recording SceneCore substitutes."""

from kotlin_harness import production, run_check

platform = """
internal object Native {
    val lines=mutableListOf<String>()
    val calls=mutableListOf<String>()
    private var used=0
    /** A native call. Unless it only moves something, a journal line of its own must precede it. */
    fun call(what:String,operation:String?=null) {
        calls.add(what)
        if(operation==null)return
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
internal class LifecycleOwner { val lifecycle=Lifecycle() }
internal class Session { val lifecycleOwner=LifecycleOwner() }
internal class InputEvent
internal class InteractableComponent
internal object NativeMonitorInput { fun create(session:Session,listener:(InputEvent)->Unit)=InteractableComponent() }
internal object SurfaceInput { var works=true;fun disableCollider(surface:SurfaceEntity):Boolean{Native.call("collider-disable","collider-disable");return works} }
internal open class Entity(val name:String="") {
    var isDisposed=false
    @JvmField var enabled=true
    /** Parts of a guide are shown together with their root, whose line stands for all of them. */
    open val journaled get()=true
    var parent:Entity?=null
        set(value){check(!isDisposed);Native.call("parent $name ${value!=null}",if(journaled)"parent" else null);field=value}
    fun setEnabled(value:Boolean){check(!isDisposed);Native.call("enabled $name $value",if(journaled)"enabled" else null);enabled=value}
    fun setPose(value:ScenePose){Native.call("pose $name $value")}
    fun setScale(value:Float){Native.call("scale $name $value")}
    fun setScale(value:Vector3){Native.call("scale $name $value")}
    fun setAlpha(value:Float){Native.call("alpha $name $value")}
    fun addComponent(value:InteractableComponent):Boolean{Native.call("collider $name","collider-attach");return true}
    fun dispose(){check(!isDisposed);Native.call("dispose $name","dispose");isDisposed=true}
    companion object { fun create(session:Session,name:String):Entity{Native.call("create $name","create");return Entity(name)} }
}
internal class GltfModel(val asset:String) {
    fun close(){Native.call("release $asset");closed.add(asset)}
    companion object {
        val closed=mutableListOf<String>()
        var failAt=""
        suspend fun create(session:Session,path:java.nio.file.Path):GltfModel{Native.call("load $path","gltf-load");check(failAt.isEmpty() || failAt !in path.toString());return GltfModel(path.toString())}
    }
}
internal class GltfModelEntity(name:String):Entity(name) {
    class Node { var localScale=Vector3(1f,1f,1f) }
    val nodes=listOf(Node())
    override val journaled get()=false
    companion object { val all=mutableListOf<GltfModelEntity>();fun create(session:Session,model:GltfModel,parent:Entity):GltfModelEntity{Native.call("create part","create");return GltfModelEntity("part${all.size}").also{all.add(it)}} }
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
):
    guides = guides.replace(namespace, "")
# These files use SceneCore's Pose; the others use the workspace's.
guides = guides.replace("Pose(", "ScenePose(").replace("Pose?", "ScenePose?")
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
    check(GltfModel.closed.isEmpty())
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
    check(GltfModelEntity.all.size==1) // One model per frame, so each material can settle.
    repeat(40){frame(square(.4f))}
    val parts=GltfModelEntity.all
    check(parts.size==28 && parts.all{it.enabled} && SurfaceEntity.all.size==2)
    val calls=Native.calls.size
    frame(square(.4f))
    check(Native.calls.drop(calls).none{it.startsWith("enabled") || it.startsWith("parent") || it.startsWith("create")})

    // An edge without a length is hidden, and comes back when it has one again.
    frame(square(.4f,collapsed=true))
    check(parts.take(24).count{!it.enabled}==6){parts.map{it.enabled}}
    frame(square(.4f))
    check(parts.all{it.enabled}){"An edge stays hidden after the outline recovered"}
    frame()
    check(parts.first().let{part->Native.calls.last{it.startsWith("enabled Floatdesk")}.endsWith("false")})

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
    check(GltfModel.closed.size==4 && Native.calls.last().startsWith("release"))

    // A guide model that fails to load releases the ones before it.
    GltfModel.closed.clear();GltfModel.failAt="cyan-point"
    check(runCatching{GrabGuideRenderer.create(session)}.isFailure && GltfModel.closed.size==2)
    check(Native.lines.last().contains("op=gltf-release"))
    println("Passed: guides allocate one gated part at a time, hidden edges recover, layout markers are retained, and every native lifetime call has its own journal line")
}
"""
run_check("GuideRendererCheck", platform + sources + checks)
