#!/usr/bin/env python3
"""Check that every touch layer has a model of its own, and that closed panes hand theirs on."""

from kotlin_harness import production, run_check

platform = """
import kotlinx.coroutines.*
internal class Session {val lifecycleOwner=LifecycleOwner()}
internal class LifecycleOwner {val lifecycle=Lifecycle();val lifecycleScope=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined+kotlinx.coroutines.SupervisorJob())}
internal fun interface LifecycleEventObserver {fun changed(owner:Any?,event:Lifecycle.Event)}
internal class Lifecycle {
 enum class Event {ON_DESTROY}
 private val observers=mutableListOf<LifecycleEventObserver>()
 fun addObserver(observer:LifecycleEventObserver){observers.add(observer)}
 fun destroy(){observers.forEach{it.changed(null,Event.ON_DESTROY)}}
}
internal fun postAfterDestroy(block:()->Unit){block()}
internal class MonitorMesh(val width:Float=1f,val height:Float=1f)
internal class Vector3(val x:Float,val y:Float,val z:Float)
internal class Quaternion(val x:Float,val y:Float,val z:Float,val w:Float)
internal class Pose(val position:Vector3,val rotation:Quaternion)
internal data class InteractionPatch(val center:FloatArray=floatArrayOf(0f,0f,0f),val rotation:FloatArray=floatArrayOf(0f,0f,0f,1f),val scale:FloatArray=floatArrayOf(1f,1f),val childRotation:FloatArray=floatArrayOf(0f,0f,0f,1f))
internal fun interactionPatches(width:Float,height:Float,mesh:MonitorMesh?,columns:Int=12,rows:Int=8)=List(columns*rows*2){InteractionPatch()}
internal fun interactionAreaPatches(areas:List<FloatArray>,mesh:MonitorMesh,count:Int)=List(count){InteractionPatch()}
internal fun interactionGridGlb(pixel:ByteArray,columns:Int=12,rows:Int=8)=ByteArray(columns*rows*4) // One byte for each node.
internal class InputEvent
internal interface Component
internal class InteractableComponent:Component
internal enum class SpatialPointerIcon { NONE }
internal class SpatialPointerComponent:Component {
 var spatialPointerIcon=SpatialPointerIcon.NONE
 companion object {fun create(s:Session)=SpatialPointerComponent()}
}
internal object NativeMonitorInput {fun create(s:Session,l:(InputEvent)->Unit)=InteractableComponent()}
internal fun frozenFrameGlb(pixel:ByteArray,mesh:MonitorMesh,interactionOnly:Boolean)=pixel
internal open class Entity {
 var parent:Entity?=null
 var disposed=false
 var shown=true
 val isDisposed get()=disposed
 val components=mutableListOf<Any>()
 fun setEnabled(value:Boolean){check(!disposed);shown=value}
 open fun dispose(){check(!disposed);disposed=true}
}
internal class GltfModel(val nodes:Int) {
 var instances=0
 fun close(){error("The renderer may still use the material")}
 companion object {
  val all=mutableListOf<GltfModel>()
  var loading:kotlinx.coroutines.CompletableDeferred<Unit>?=null
  var attempts=0
  suspend fun create(s:Session,data:ByteArray,key:String):GltfModel {attempts++;loading?.await();return GltfModel(data.size).also{all.add(it)}}
 }
}
internal class GltfModelEntity(val model:GltfModel):Entity() {
 class Node {var localScale=Vector3(1f,1f,1f);var localPose=Pose(Vector3(0f,0f,0f),Quaternion(0f,0f,0f,1f))}
 val nodes=List(model.nodes){Node()}
 init {check(++model.instances==1) {"A second instance copies the material"}}
 fun removeComponent(c:Any){check(components.remove(c))}
 fun addComponent(c:Any):Boolean {
  val operation=if(c is SpatialPointerComponent) "pointer-attach" else "collider-attach"
  check(NativeJournal.recent().last().contains("op=$operation target=collider")) {"Attached without its journal line"}
  val fails=operation==failing
  if(!fails) components.add(c)
  return !fails
 }
 companion object {
  var failing=""
  val all=mutableListOf<GltfModelEntity>()
  fun create(s:Session,m:GltfModel,parent:Entity?=null)=GltfModelEntity(m).also {it.parent=parent;all.add(it)}
 }
}
"""
sources = production(
    "NativeJournal.kt",
    "TouchLayerPool.kt",
    "CurvedMonitorInput.kt",
)
for qualified, substitute in {
    "androidx.lifecycle.LifecycleEventObserver": "LifecycleEventObserver",
    "androidx.lifecycle.Lifecycle.Event": "Lifecycle.Event",
    "android.os.Handler(android.os.Looper.getMainLooper()).post": "postAfterDestroy",
}.items():
    sources = sources.replace(qualified, substitute)
checks = """
internal fun waiting(layer:GltfModelEntity)=!layer.disposed && !layer.shown && layer.parent==null && layer.components.isEmpty()
suspend fun main() {
 val session=Session();val parent=Entity()
 // One pane after the other uses the same layer.
 val first=CurvedMonitorInput.create(session,parent,MonitorMesh()) {}
 first.close();first.close();first.detach()
 check(waiting(first.entity))
 repeat(1000) {
  val next=CurvedMonitorInput.create(session,parent,MonitorMesh()) {}
  check(next.entity===first.entity && next.entity.parent===parent && next.entity.components.size==2)
  if(it%2==0) next.close() else next.detach()
  first.close() // The former owner can no longer take it away.
 }
 check(GltfModel.all.size==1 && GltfModelEntity.all.size==1)
 // Panes at the same time have a model each, and another grid is another kind of layer.
 val both=List(3){CurvedMonitorInput.create(session,parent,MonitorMesh()) {}}
 val small=CurvedMonitorInput.create(session,parent,MonitorMesh(),6,4) {}
 check(GltfModel.all.size==4 && GltfModel.all.all{it.instances==1})
 check((both+small).map{it.entity}.toSet().size==4)
 small.close()
 val fourth=CurvedMonitorInput.create(session,parent,MonitorMesh()) {}
 check(fourth.entity!==small.entity && GltfModel.all.size==5)
 both.forEach{it.close()};fourth.close()
 val flat=CurvedMonitorInput.create(session,parent,null,width=2f,height=1f) {}
 val original=flat.entity
 repeat(20){
  flat.updateGeometry(MonitorMesh(2f,1f),2f,1f)
  flat.updateGeometry(null,3f,2f)
  check(flat.entity===original && flat.mesh==null)
 }
 flat.close();check(GltfModel.all.size==5)
 // A layer whose setup fails is clean for the next pane.
 for(step in listOf("collider-attach","pointer-attach")) {
  GltfModelEntity.failing=step
  check(runCatching {CurvedMonitorInput.create(session,parent,MonitorMesh()) {}}.isFailure)
  GltfModelEntity.failing=""
  check(GltfModelEntity.all.all(::waiting))
 }
 check(GltfModel.all.size==5)
 // The session can dispose the layers first, also those that wait.
 val dead=Session()
 val tornDown=CurvedMonitorInput.create(dead,parent,MonitorMesh()) {}
 val kept=CurvedMonitorInput.create(dead,parent,MonitorMesh()) {};kept.close()
 tornDown.entity.dispose();kept.entity.dispose()
 tornDown.close();tornDown.close()
 val replacement=CurvedMonitorInput.create(dead,parent,MonitorMesh()) {}
 check(!replacement.entity.disposed && GltfModel.all.size==8)
 dead.lifecycleOwner.lifecycle.destroy();replacement.close()
 // A pane that closes while its model loads leaves the model to the next one.
 kotlinx.coroutines.coroutineScope {
  val other=Session();val aParent=Entity();val bParent=Entity()
  val gate=kotlinx.coroutines.CompletableDeferred<Unit>();GltfModel.loading=gate
  val attempts=GltfModel.attempts;val layers=GltfModelEntity.all.size
  val a=launch{CurvedMonitorInput.create(other,aParent,MonitorMesh()) {}}
  kotlinx.coroutines.yield()
  a.cancelAndJoin();aParent.dispose();gate.complete(Unit);GltfModel.loading=null
  val b=CurvedMonitorInput.create(other,bParent,MonitorMesh()) {}
  check(GltfModel.attempts==attempts+1 && GltfModelEntity.all.size==layers+1 && b.entity.parent===bParent)
 }
 parent.dispose()
 check(runCatching{CurvedMonitorInput.create(session,parent,MonitorMesh()) {}}.isFailure)
}
"""
run_check(
    "GltfLifecycleCheck",
    platform + sources + checks,
    libraries=("kotlinx-coroutines-core-jvm",),
)
print(
    "Passed: one instance per model, 1000 panes on one layer, separate grids, failed setup, "
    "session-first teardown and a pane closed while loading"
)
