#!/usr/bin/env python3
"""Check how the still image of a two-hand grab is made, shown and destroyed.

The production class runs against stand-ins that fail where the renderer would abort: a second
instance of a model, a model that is closed while its instance exists, and a cancelled load.
"""

from kotlin_harness import production, run_check

platform = """
import kotlinx.coroutines.*
internal val events=mutableListOf<String>()
internal object SystemClock {fun uptimeMillis()=0L}
internal object Looper {fun getMainLooper()=this}
internal class Handler(looper:Looper)
internal class Bitmap(val width:Int,val height:Int) {
 enum class Config {ARGB_8888}
 enum class CompressFormat {PNG}
 var recycled=false
 fun recycle(){check(!recycled);recycled=true}
 fun compress(f:CompressFormat,q:Int,out:java.io.OutputStream):Boolean {check(!recycled);out.write(1);return true}
 companion object {val all=mutableListOf<Bitmap>();fun createBitmap(w:Int,h:Int,c:Config)=Bitmap(w,h).also{all+=it}}
}
internal object PixelCopy {
 const val SUCCESS=0
 var result=SUCCESS
 fun request(s:Surface,b:Bitmap,done:(Int)->Unit,h:Handler)=done(result)
}
internal class Surface
internal class Vector3(val x:Float,val y:Float,val z:Float)
internal class Quaternion(val x:Float,val y:Float,val z:Float,val w:Float)
internal class Pose(val position:Vector3,val rotation:Quaternion)
internal class PlacedPose(val position:FloatArray=FloatArray(3),val rotation:FloatArray=floatArrayOf(0f,0f,0f,1f))
internal class MonitorPlacement(val pose:PlacedPose=PlacedPose(),val physicalWidthM:Float=2f,val physicalHeightM:Float=1f)
internal class MonitorMesh
internal class Scene(val entities:List<Entity>) {fun <T> getEntitiesOfType(type:Class<T>)=entities.filterIsInstance(type)}
internal class Session(entities:List<Entity>) {val scene=Scene(entities)}
internal open class Entity {
 var parent:Entity?=null
 var shown=true
 var isDisposed=false
 fun isEnabled(includeParents:Boolean)=shown
 fun setEnabled(value:Boolean){check(!isDisposed);shown=value}
 fun setPose(p:Pose){check(!isDisposed)}
 fun setScale(s:Float){check(!isDisposed)}
 open fun dispose(){check(!isDisposed);isDisposed=true;events+="dispose"}
}
internal class SurfaceEntity(private val target:Surface):Entity() {fun getSurface()=target}
internal class GltfModel {
 var instance:GltfModelEntity?=null
 var closed=false
 fun close(){check(!closed && instance?.isDisposed!=false){"The material is still in use"};closed=true;events+="close"}
 companion object {
  val all=mutableListOf<GltfModel>()
  var loading:CompletableDeferred<Unit>?=null
  suspend fun create(s:Session,data:ByteArray,key:String):GltfModel {
   try {loading?.await()} catch(e:CancellationException) {error("A load was cancelled half way")}
   return GltfModel().also{all+=it;events+="load"}
  }
 }
}
internal class GltfModelEntity(val model:GltfModel):Entity() {
 class Node {var localScale=Vector3(1f,1f,1f)}
 val nodes=List(1){Node()}
 companion object {fun create(s:Session,m:GltfModel):GltfModelEntity {check(m.instance==null);return GltfModelEntity(m).also{m.instance=it;events+="instance"}}}
}
internal var patches=0
internal fun updateMeshPatches(e:GltfModelEntity,m:MonitorMesh,columns:Int,rows:Int){patches++}
internal fun snapshotGridGlb(png:ByteArray)=png
internal fun frozenFrameGlb(png:ByteArray,mesh:MonitorMesh?,transparent:Boolean)=png
"""
checks = """
private class Desk {
 val surface=Surface();val live=SurfaceEntity(surface).also{it.parent=Entity()};val session=Session(listOf(live))
 val queue=ArrayDeque<()->Unit>()
 var refusals=0
 var turns=0
 suspend fun freeze(mesh:MonitorMesh?=MonitorMesh(),dynamic:Boolean=true)=FrozenMonitor.create(session,surface,3840,2160,mesh,dynamic,
  submitModel={tag,target,submit->turns++;if(refusals-- > 0) false else {submit();true}},
  retire={tag,step->queue.addLast(step)})
 fun retireOne()=queue.removeFirst()()
}
private fun clear(){events.clear();GltfModel.all.clear();GltfModel.loading=null}
private fun ok(what:String,value:Boolean)=check(value){"$what: $events"}

fun main()=runBlocking {
 // An ordinary grab: the image takes the place of the video, and both steps of its end are apart.
 val desk=Desk();desk.refusals=3
 val frozen=desk.freeze();val image=GltfModel.all.single().instance!!
 ok("gate",desk.turns==4 && events==listOf("load","instance") && desk.live.shown)
 val mesh=MonitorMesh();frozen.update(MonitorPlacement(),mesh);frozen.update(MonitorPlacement(),mesh)
 ok("shown",!desk.live.shown && image.shown && image.parent===desk.live.parent && patches==1)
 ok("size",Bitmap.all.single().let{it.width==1920 && it.height==1080 && it.recycled})
 frozen.close();frozen.close()
 ok("released",desk.live.shown && !image.shown && !image.isDisposed && desk.queue.size==2)
 desk.retireOne();ok("first the image",image.isDisposed && !GltfModel.all.single().closed)
 desk.retireOne();ok("then the model",GltfModel.all.single().closed)
 frozen.update(MonitorPlacement(),mesh);ok("closed",desk.live.shown)

 // A grab that ends while the model loads never shows it, and leaves nothing behind.
 clear();val short=Desk();GltfModel.loading=CompletableDeferred()
 val job=launch(Dispatchers.Unconfined){short.freeze();error("The image came too late")}
 while(job.isActive && events.isEmpty() && Bitmap.all.size<2) yield()
 delay(50);job.cancel();delay(20);ok("waits",events.isEmpty())
 GltfModel.loading!!.complete(Unit);job.join()
 ok("no instance",events==listOf("load") && short.turns==0 && short.live.shown && short.queue.size==1)
 short.retireOne();ok("closed unused",events==listOf("load","close"))

 // One that ends while the gate is busy.
 clear();val busy=Desk();busy.refusals=Int.MAX_VALUE
 val waiting=launch{busy.freeze()}
 while(busy.turns<3) delay(5)
 waiting.cancelAndJoin();ok("refused",events==listOf("load") && busy.queue.size==1)
 busy.retireOne();ok("closed refused",GltfModel.all.single().closed)

 // The end of the session disposes the instance, and then the model is not ours any more.
 clear();val ended=Desk();val last=ended.freeze();last.update(MonitorPlacement(),MonitorMesh())
 val gone=GltfModel.all.single().instance!!;last.close();gone.isDisposed=true
 ended.retireOne();ended.retireOne();ok("session",events==listOf("load","instance"))
 clear();val first=ended.freeze();GltfModel.all.single().instance!!.isDisposed=true;ended.live.isDisposed=true
 first.close();ended.retireOne();ended.retireOne();ok("disposed before",events==listOf("load","instance"))

 // Without a picture nothing is loaded.
 clear();PixelCopy.result=1
 ok("no picture",runCatching{Desk().freeze()}.isFailure && events.isEmpty() && Bitmap.all.all{it.recycled})
 println("PASS still image: gate, ended loads, image before model, end of the session")
}
"""
sources = production("NativeJournal.kt", "OwnedGltf.kt", "FrozenMonitor.kt")
run_check(
    "FrozenMonitorCheck",
    platform + sources + checks,
    libraries=("kotlinx-coroutines-core-jvm",),
)
