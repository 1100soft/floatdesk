#!/usr/bin/env python3
"""Compile the production native video surface state machine whole and check its enforced order."""
from pathlib import Path
import subprocess
import sys
import tempfile
from production_sources import ROOT, kotlin_body

sources = [ROOT / f"{name}.kt" for name in (
    "NativeJournal", "NativeVideoSurface", "VideoSurfaceTransactions", "NativeMeshBudget", "NativeSurfaceSubmission", "PaneTextureInitialization",
)]
axes=(ROOT/"WorldLayoutAxes.kt").read_text()
guides=(ROOT/"GrabGuideRenderer.kt").read_text()
assert 'submitSurface(NativeTag("axes",curved=guide.spherical)' in axes, "layout axis allocations must use the shared native surface transaction gate"
assert 'submitSurface(NativeTag("axes",curved=guide.spherical),"connector")' in axes, "layout connector allocation must use the shared native surface transaction gate"
assert 'submitSurface(NativeTag("guides"),"origin-sphere"' in guides, "origin visual allocation must use the shared native surface transaction gate"
assert 'submitSurface(NativeTag("guides"),"origin-collider"' in guides, "origin input allocation must use the shared native surface transaction gate"
main='''package dev.floatdesk.client

import kotlin.coroutines.*

internal open class Entity {
    fun setEnabled(value:Boolean) {}
}
internal data class IntSize2d(val width:Int,val height:Int)
internal class SurfaceEntity:Entity() {
    class Shape
    var parent:Entity?=Entity()
    val isDisposed=false
    val sizes=mutableListOf<IntSize2d>()
    fun setSurfacePixelDimensions(size:IntSize2d){sizes.add(size)}

    fun removeComponent(component:InteractableComponent) {}
}
internal class InputEvent
internal class InteractableComponent
internal class MonitorMesh
internal class MagnifiedWindow
internal class VideoCompositor {
    fun mirrors(mirrors:List<Unit>) {}
    fun flushOutputs() {}
}
internal class WindowCapturePool {
    class Lease(private val onClose:()->Unit) { fun close()=onClose() }
}
internal class CurvedMonitorInput(private val onDetach:()->Unit) {
    val entity=Entity()
    val updates=mutableListOf<Triple<MonitorMesh,Float,Float>>()
    fun updateGeometry(mesh:MonitorMesh,width:Float,height:Float){updates.add(Triple(mesh,width,height))}
    fun detach()=onDetach()
}
internal class TwoHandState { val busy=false;fun cancel() {} }
internal class TwoHandManipulation { val busy=false;fun cancel() {} }
internal class RetainedPaneFrame
internal class PaneCornerResize { fun cancel() {};fun close() {} }
internal class MagnifierRayDrag { fun clear() {} }
internal class RetainedSurfaceShapes(maxEntries:Int,maxBytes:Long) { fun retain(shape:SurfaceEntity.Shape) {} }
''' + kotlin_body("MagnifierResources.kt").replace('@android.annotation.SuppressLint("RestrictedApi")','').replace('@OptIn(ExperimentalSurfaceEntityPixelDimensionsApi::class)','') + '''

class Port(val calls:MutableList<String>):NativeVideoPort{
    override fun detachProducer(){calls.add("producer")}
    override fun detachInput(){calls.add("input")}
    override fun releaseGeometry(){calls.add("geometry")}
}
fun main(){
    val lines=mutableListOf<String>()
    NativeJournal.install(1,{0L}){lines.add(it)}
    val allocator=NativeSurfaceLifecycle{NativeTag("pane:allocate",generation=1)}
    val failure=IllegalStateException("native create failed")
    check(runCatching{allocator.allocate{throw failure}}.exceptionOrNull()===failure)
    check(allocator.state==NativeSurfaceState.Released)
    val canvas=Any()
    check(allocator.allocate{
        check(allocator.state==NativeSurfaceState.Allocating)
        canvas
    }===canvas)
    check(allocator.state==NativeSurfaceState.TextureInit)
    var duplicateRan=false
    check(runCatching{allocator.allocate{duplicateRan=true}}.isFailure && !duplicateRan)
    lines.clear()
    val order=mutableListOf<String>()
    var retirement:(()->Unit)?=null
    val resources=MagnifierResources(true){_,unparent->order.add("queued");retirement=unparent}
    val surface=resources.lifecycle.allocate{SurfaceEntity()}
    resources.entity=surface
    check(resources.inputEntity===surface)
    check(runCatching{resources.attachCapture{error("Early producer ran")}}.exceptionOrNull()?.message==
        "Producer attached before texture initialization")
    check(runCatching{resources.attachFlatInput{error("Early collider ran")}}.exceptionOrNull()?.message==
        "Input attached before texture initialization")
    var attempts=0
    var completed=false
    val waits=mutableListOf<Long>()
    val initialize:suspend ()->Unit={
        resources.initializeTexture(true,1280 to 720,{waits.add(it)}){submit->
            if(++attempts==1)false else submit()
        }
    }
    initialize.startCoroutine(object:Continuation<Unit>{
        override val context=EmptyCoroutineContext
        override fun resumeWith(result:Result<Unit>){result.getOrThrow();completed=true}
    })
    check(completed && waits==listOf(32L,32L,32L))
    check(surface.sizes==listOf(IntSize2d(1280,720)))

    resources.attachCapture{WindowCapturePool.Lease{order.add("producer")}}
    val collider=CurvedMonitorInput{order.add("input")}
    val attach:suspend ()->CurvedMonitorInput={resources.attachCurvedInput{collider}}
    var attached:CurvedMonitorInput?=null
    attach.startCoroutine(object:Continuation<CurvedMonitorInput>{
        override val context=EmptyCoroutineContext
        override fun resumeWith(result:Result<CurvedMonitorInput>){attached=result.getOrThrow()}
    })
    check(attached===collider && resources.curvedInput===collider)
    check(resources.inputEntity===collider.entity)
    val mesh=MonitorMesh()
    resources.updateRetainedCollider(false,mesh,.5f,.8f)
    check(collider.updates.isEmpty())
    resources.updateRetainedCollider(true,mesh,.5f,.8f)
    check(collider.updates==listOf(Triple(mesh,.5f,.8f)) && resources.inputEntity===collider.entity)

    resources.countRetired={retained->check(retained);order.add("geometry")}
    resources.detachSurface(queueGeometry=true)
    check(order==listOf("producer","input","queued") && surface.parent!=null)
    check(resources.entity==null && resources.curvedInput==null && resources.stream==null)
    check(resources.lifecycle.state==NativeSurfaceState.Released)
    checkNotNull(retirement).invoke()
    check(order==listOf("producer","input","queued","geometry") && surface.parent==null)
    lines.clear()
    val s=NativeSurfaceLifecycle{NativeTag("pane:1",generation=1)}
    check(!s.attachProducer() && !s.attachInput() && !s.present() && !s.retire(Port(mutableListOf())))
    check(s.refusals==4 && lines.count{it.contains("op=refused")}==4) // Refusals are logged.
    check(s.allocate() && !s.allocate()) // A second allocation before retirement is refused.
    check(!s.textureSettled()) // Texture initialization begins only once creation returns.
    check(s.allocated() && s.state==NativeSurfaceState.TextureInit)
    check(!s.attachProducer() && !s.attachInput()) // No producer or collider while the texture initializes.
    check(s.textureSettled() && s.attachInput() && s.attachProducer() && s.present())
    repeat(20){s.hide();check(s.state==NativeSurfaceState.Hidden);check(s.present())} // Hide and show reuse one surface.
    s.producerDetached()
    check(!s.present()) // A detached producer cannot reveal a stale canvas.
    check(s.attachProducer() && s.present())
    val calls=mutableListOf<String>()
    check(s.retire(Port(calls)) && calls==listOf("producer","input","geometry") && s.state==NativeSurfaceState.Released)
    check(!s.retire(Port(mutableListOf()))) // Released twice is refused.
    val partial=mutableListOf<String>()
    check(s.allocate() && s.allocated() && s.retire(Port(partial)) && partial==listOf("geometry")) // Retire during texture init.
    check(s.allocate() && s.allocationFailed() && s.state==NativeSurfaceState.Released && s.allocate())
    check(lines.any{it.contains("op=retire")})
    check(VideoSurfaceTransactions.needsPresentationTicket(replaceCanvas=true,hasPresented=true))
    check(VideoSurfaceTransactions.needsPresentationTicket(replaceCanvas=false,hasPresented=false))
    check(!VideoSurfaceTransactions.needsPresentationTicket(replaceCanvas=false,hasPresented=true))
    val queue=VideoSurfaceTransactions()
    check(queue.isIdle(0L))
    val rejected=checkNotNull(queue.acquire(0L))
    check(!queue.isIdle(0L))
    queue.cancelBeforeSubmission(rejected)
    val first=checkNotNull(queue.acquire(0L))
    queue.cancelBeforeSubmission(rejected)
    check(queue.acquire(200L)==null)
    queue.release(first+1L,200L)
    check(queue.acquire(200L)==null)
    queue.release(first,200L)
    val settled=200L+VideoSurfaceTransactions.SettleMs
    check(!queue.isIdle(settled-1L))
    check(queue.acquire(settled-1L)==null)
    check(queue.isIdle(settled))
    val second=checkNotNull(queue.acquire(settled))
    queue.release(first,settled)
    check(queue.acquire(settled+VideoSurfaceTransactions.PresentationTimeoutMs)==null)
    queue.release(second,settled+VideoSurfaceTransactions.PresentationTimeoutMs)
    check(queue.acquire(settled+VideoSurfaceTransactions.PresentationTimeoutMs+VideoSurfaceTransactions.SettleMs)!=null)
    val retiring=VideoSurfaceTransactions()
    val allocation=checkNotNull(retiring.acquire(0L))
    val retired=mutableListOf<Long>()
    repeat(2){retiring.enqueueRetirement { ticket->retired+=ticket }}
    check(retiring.pumpRetirements(100L) && retired.isEmpty())
    retiring.release(allocation,100L)
    val firstRetirement=100L+VideoSurfaceTransactions.SettleMs
    check(retiring.acquire(firstRetirement)==null)
    check(retiring.pumpRetirements(firstRetirement-1L) && retired.isEmpty())
    check(retiring.pumpRetirements(firstRetirement) && retired.size==1)
    check(retiring.pumpRetirements(firstRetirement+1L) && retired.size==1)
    val secondRetirement=firstRetirement+VideoSurfaceTransactions.SettleMs
    check(!retiring.pumpRetirements(secondRetirement) && retired.size==2)
    check(retiring.acquire(secondRetirement+VideoSurfaceTransactions.SettleMs-1L)==null)
    check(retiring.acquire(secondRetirement+VideoSurfaceTransactions.SettleMs)!=null)
    val gate=NativeMeshBudget()
    val limit=NativeMeshBudget.MaxUploadBytes
    check(!gate.trySubmit(0L,32L,limit+1){error("Over-budget upload ran")})
    check(!gate.trySubmit(0L,32L,limit){false})
    check(gate.trySubmit(0L,32L,limit){true})
    check(!gate.trySubmit(31L,32L,0L){error("Second command ran in the pacing interval")})
    gate.deferUntil(64L)
    check(!gate.trySubmit(63L,32L,1L){error("Deferred command ran early")})
    check(gate.trySubmit(64L,32L,1L){true})
    var submissionNow=1000L
    val submissionQueue=VideoSurfaceTransactions()
    val submissionBudget=NativeMeshBudget()
    val submission=NativeSurfaceSubmission(submissionQueue,{operation->
        submissionBudget.trySubmit(submissionNow,32L,0L,operation)
    },{submissionNow})
    val created=mutableListOf<String>()
    check(submission.trySubmit(NativeTag("axes"),"near",{created+="near"}))
    check(!submission.trySubmit(NativeTag("guides"),"origin",{created+="origin"}))
    check(created==listOf("near"))
    submissionNow+=VideoSurfaceTransactions.SettleMs
    check(submission.trySubmit(NativeTag("guides"),"origin",{created+="origin"}))
    check(created==listOf("near","origin"))
    val retryQueue=VideoSurfaceTransactions()
    val retry=NativeSurfaceSubmission(retryQueue,{false},{2000L})
    check(!retry.trySubmit(NativeTag("guides"),"collider",{error("Rejected native update ran")}))
    check(retryQueue.isIdle(2000L))
    println("Passed: native surface lifecycle refuses out-of-order allocation, attachment, presentation and retirement, and retires producer and input before geometry")
    println("Passed: auxiliary layout surfaces share the native mesh gate and 300 ms transaction settle interval")
}
'''
lib=Path(sys.argv[1]);stdlib=next(lib.glob('kotlin-stdlib-*.jar'))
with tempfile.TemporaryDirectory(prefix='floatdesk-surface-') as temp:
    code=Path(temp)/'SurfaceLifecycleCheck.kt';code.write_text(main)
    subprocess.run(['java','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(stdlib),'-d',temp,str(code),*map(str,sources)],check=True)
    subprocess.run(['java','-cp',temp+':'+str(stdlib),'dev.floatdesk.client.SurfaceLifecycleCheckKt'],check=True)
