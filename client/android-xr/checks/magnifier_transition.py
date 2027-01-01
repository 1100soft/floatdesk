#!/usr/bin/env python3
"""Verify the magnifier's immutable native-mesh reuse policy."""

from kotlin_harness import production, run_check

platform = """
import kotlin.coroutines.*
internal class ScreenPresentation
internal class Pose
internal class MonitorMesh
internal data class MagnifiedWindow(val width:Float,val height:Float,val spherical:Boolean,val sourceWidth:Int=960,val sourceHeight:Int=540)
"""
sources = production(
    "NativeJournal.kt",
    "NativeVideoSurface.kt",
    "PaneTextureInitialization.kt",
    "PaneFirstFrame.kt",
    "SubmittedDesktop.kt",
    "FocusRect.kt",
    "SubmittedSurfaces.kt",
    "NativePaneReuse.kt",
)
checks = """
fun main() {
    for (curved in listOf(false, true)) {
        val events = mutableListOf<String>()
        var attempts = 0
        val lifecycle = NativeSurfaceLifecycle { NativeTag("pane") }
        check(lifecycle.allocate() && lifecycle.allocated())
        val initialize: suspend () -> Unit = {
            initializePaneTexture(curved, lifecycle, {
                check(lifecycle.state == NativeSurfaceState.TextureInit)
                events += "wait $it"
            }) {
                events += "size"
                ++attempts == 2
            }
        }
        var completed = false
        initialize.startCoroutine(object : Continuation<Unit> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<Unit>) {
                result.getOrThrow()
                completed = true
            }
        })
        check(completed)
        check(lifecycle.attachProducer() && lifecycle.attachInput())
        val expected = listOf("size", "wait 32", "size", "wait 32")
        check(events == if (curved) listOf("wait 32") + expected else expected)
    }
    for (regionId in listOf(null, 42L)) {
        for (accepted in listOf(false, true)) {
            val events = mutableListOf<String>()
            revealPaneFirstFrame(regionId, false, { events += "present"; accepted }, { events += "defer" }) {
                events += "reveal"
            }
            val expected = when {
                !accepted -> listOf("present")
                regionId == null -> listOf("present", "reveal")
                else -> listOf("present", "defer", "reveal")
            }
            check(events == expected)
        }
    }
    val detachedEvents=mutableListOf<String>()
    revealPaneFirstFrame(null,true,{detachedEvents+="present";true},{detachedEvents+="defer"}) {
        detachedEvents+="reveal"
    }
    check(detachedEvents==listOf("present","defer","reveal"))
    val (width,height)=companionApertureSize(.4f,.8f,.5f)
    check(width==.8f && height==1.6f)
    check(width*.5f==.4f && height*.5f==.8f)
    check(width<=1f && height>1f) // A narrow but tall aperture requires a larger canvas.
    for(curved in listOf(false,true)){
        val pane=MagnifiedWindow(1.2f,.8f,curved)
        check(sameNativePaneExtent(pane,pane.copy()))
        check(sameNativePaneExtent(pane,pane.copy(width=1.201f)))
        check(!sameNativePaneExtent(pane,pane.copy(width=1.5f)))
        check(!sameNativePaneExtent(pane,pane.copy(height=.9f)))
        check(!sameNativePaneExtent(pane,pane.copy(spherical=!curved)))
        check(!sameNativePaneExtent(null,pane))
    }
    val pane = MagnifiedWindow(1.2f, .8f, true)
    val fitCanvas=pane.copy(width=2.4f,height=3.2f)
    check(paneCaptureAperture(pane,fitCanvas,true,true)==PaneCaptureAperture(true,.5f to .25f))
    check(paneCaptureAperture(pane,fitCanvas,true,false)==PaneCaptureAperture(true,null))
    check(paneCaptureAperture(pane,null,false,false)==PaneCaptureAperture(false,null))

    val smaller = pane.copy(width = .8f)
    val saved = 1200 to 800
    val resized = 800 to 800
    check(!canReuseNativePane(false, pane, pane, true, saved, saved) { error("no surface") })
    check(canReuseNativePane(true, pane, smaller, true, saved, saved, null))
    check(!canReuseNativePane(true, pane, pane, true, saved, resized, null))
    check(!canReuseNativePane(true, pane, smaller, false, saved, saved, null))
    check(canReuseNativePane(true, pane, pane, false, saved, resized, null))
    check(canReuseNativePane(true, pane, smaller, true, saved, resized) { true })
    check(!canReuseNativePane(true, pane, pane, true, saved, saved) { false })
    check(transientPaneDelayMs(false, null, null, pane) == 0L)
    check(transientPaneDelayMs(false, 42L, null, pane) == 0L)
    check(transientPaneDelayMs(true, null, pane, pane) == 80L)
    check(transientPaneDelayMs(true, 42L, null, pane) == 320L)
    check(transientPaneDelayMs(true, 42L, pane, pane.copy(sourceWidth = 1280)) == 320L)
    check(transientPaneDelayMs(true, 42L, pane, pane.copy(sourceHeight = 720)) == 320L)
    check(transientPaneDelayMs(true, 42L, pane, smaller) == 0L)
    check(usesRetainedPaneAperture(true, true, true, true))
    check(!usesRetainedPaneAperture(false, true, true, true))
    check(!usesRetainedPaneAperture(true, false, true, true))
    check(!usesRetainedPaneAperture(true, true, false, true))
    check(!usesRetainedPaneAperture(true, true, true, false))
    check(abs(retainedPaneCanvasExtent(.4f, .8f, 1f, false) - .81f) < .00001f)
    check(retainedPaneCanvasExtent(.4f, .8f, 1f, true) == 1.25f)
    check(retainedPaneCanvasExtent(.4f, 2f, 1f, true) == 3f)
    val radius=2.73f
    val safe=UnfocusedCanvasAngularSpan*radius/kotlin.math.sqrt(2f)
    val smallCanvas=retainedResizablePaneCanvasExtent(2.225f,1.39f,.56f,radius)
    val largeCanvas=retainedResizablePaneCanvasExtent(9.43f,5.86f,.56f,radius)
    check(smallCanvas<=safe+1e-4f && largeCanvas<=safe+1e-4f)
    check(largeCanvas==smallCanvas || largeCanvas==safe)
    check(retainedResizablePaneCanvasExtent(2.225f,1.39f,.56f)==maxOf(2.225f*2f,.56f*1.25f))
    var revisions=0
    val registry=SubmittedSurfaces { revisions++ }
    val desktopOwner=Any()
    val replacementOwner=Any()
    val desktop=SubmittedDesktop(Pose(),1f,.8f,null)
    check(registry.desktop(0)==null)
    registry.publishDesktop(0,desktopOwner,desktop)
    val mapping=ScreenPresentation()
    registry.publishDesktop(0,replacementOwner,desktop.copy(mesh=MonitorMesh(),sourceMapping=mapping))
    registry.withdrawDesktop(0,desktopOwner)
    check(registry.desktop(0)?.mesh!=null && registry.desktop(0)?.sourceMapping===mapping)
    registry.withdrawDesktop(0,replacementOwner)
    check(registry.desktop(0)==null)
    val owner=Any()
    val geometry=MagnifiedWindow(1f,.8f,true)
    val submitted=SubmittedPane("menu:42:slot",41L,42L,1,geometry)
    registry.update(owner,submitted,opaqueContentPresented=false)
    check(registry.cutoutGeometry().isEmpty())
    registry.update(Any(),null,opaqueContentPresented=true)
    check(registry.cutoutGeometry().isEmpty())
    registry.update(owner,submitted,opaqueContentPresented=true)
    check(registry.cutoutGeometry()==listOf(geometry))
    val second=Any()
    val duplicateChild=submitted.copy(key="menu:42:another-slot")
    registry.update(second,duplicateChild,opaqueContentPresented=true)
    check(registry.visiblePanes()==listOf(submitted,duplicateChild))
    registry.withdraw(second)
    check(registry.visiblePanes()==listOf(submitted))
    val withSource=submitted.copy(source=FocusRect(10f,20f,40f,50f),framePts=123L,sourceMapping=mapping)
    registry.update(owner,withSource,opaqueContentPresented=true)
    check(registry.pane(submitted.key)==withSource && registry.pane(submitted.key)?.sourceMapping===mapping)
    val beforeFrame=revisions
    registry.update(owner,withSource.copy(framePts=124L),opaqueContentPresented=true)
    check(revisions==beforeFrame && registry.pane(submitted.key)?.framePts==124L)
    registry.update(owner,withSource.copy(source=FocusRect(20f,20f,50f,50f)),opaqueContentPresented=true)
    check(revisions==beforeFrame+1)
    // A stream that stops while its last picture stays visible must not take the pane from the mouse.
    registry.producerEnded(owner,pictureStays=true)
    val stopped=registry.pane(submitted.key)!!
    check(stopped.source==FocusRect(20f,20f,50f,50f) && revisions==beforeFrame+1)
    val moved=MagnifiedWindow(1.1f,.9f,true)
    registry.movePicture(owner,moved,null)
    check(registry.pane(submitted.key)==stopped.copy(geometry=moved))
    registry.producerEnded(owner,pictureStays=false)
    registry.movePicture(owner,moved,null)
    check(registry.cutoutGeometry().isEmpty())
    val original=retainedChildSlots(emptyList(),listOf(41L,42L))
    check(original==listOf(41L,42L))
    check(retainedChildSlots(original,listOf(42L,41L))==original)
    check(retainedChildSlots(original,listOf(42L))==listOf(null,42L))
    check(retainedChildSlots(original,listOf(42L,43L))==listOf(43L,42L))
    println("PASS immutable magnifier meshes, reusable extent, and flat/curved separation")
}
"""
run_check("MagnifierTransitionCheck", platform + sources + checks)
