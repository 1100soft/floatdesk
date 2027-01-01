#!/usr/bin/env python3
"""Run actual gaze filtering and mouse gesture state machines without Android."""

from kotlin_harness import production, run_check


code = (
    production(
        "MonitorMesh.kt",
        "MeshBlocks.kt",
        "VectorMath.kt",
        "ViewProjection.kt",
        "PointerControl.kt",
        "GazeStabilizer.kt",
        "PinchPolicy.kt",
        "MouseGestures.kt",
        "PinchFrameBuffer.kt",
        "MouseDragBeam.kt",
    )
    + """
fun main() {
    val beam=MouseDragBeam()
    val aim=PointerTarget(0,.5f,.5f,FloatArray(3))
    val held=floatArrayOf(1f,2f,3f)
    val idle=floatArrayOf(4f,5f,6f)
    beam.beginFrame()
    check(beam.sample(MouseGestureOutput(aim,dragging=true),aim,held))
    check(beam.endpoint(idle)===held)
    check(beam.sample(MouseGestureOutput(null),aim,idle))
    check(beam.releasedThisFrame && beam.endpoint(idle)===held)
    beam.beginFrame()
    check(!beam.releasedThisFrame && beam.endpoint(idle)===idle)
    check(beam.sample(MouseGestureOutput(aim.copy(),dragging=true),aim,idle))
    check(beam.endpoint(idle)==null)

    val target=PointerTarget(0,.5f,.5f,floatArrayOf(0f,0f,0f))
    check(lockedMouseContact(target,target.copy(u=.7f))?.u==.7f)
    check(lockedMouseContact(target,target.copy(spaceKey="shell:panel"))==null)
    check(lockedMouseContact(target,target.copy(monitor=1))==null)
    val paneContact=target.copy(spaceKey="shell:panel",sourcePoint=.87f to .21f)
    check(paneContact.hostPoint{_,_,_->null}==(.87f to .21f))
    check(target.hostPoint{_,_,_->null}==null)
    val open=FingerPinch(.07f,.07f); val index=FingerPinch(.009f,.07f); val middle=FingerPinch(.07f,.011f)
    val gestures=MouseGestures()
    fun frame(t: Long,sample: FingerPinch,point: PointerTarget?=target,enabled: Boolean=true,blocked: Boolean=false)=
        gestures.update(t,enabled,blocked,mapOf("RIGHT" to sample),point)
    frame(0,open)
    for(t in 1L..30L) {
        val relaxed=frame(t*20,FingerPinch(.021f,.021f,position=floatArrayOf(t*.001f,0f,0f)))
        check(!relaxed.dragging && relaxed.click==null && relaxed.scroll==null)
    }
    frame(0,open)
    check(frame(20,index).click == null)
    val first=frame(100,open).click!!
    check(first.button==1 && first.target.u==.5f)
    // Another pinch presses at once, at the same point. However long it lasts, it ends as a click.
    val again=frame(170,index,target.copy(u=.505f))
    check(again.dragging && again.target!!.u==.5f)
    val second=frame(180,open,null)
    check(!second.dragging && second.click==null && second.target!!.u==.5f && second.clicked!!.u==.5f)
    frame(700,index)
    val down=frame(860,index,target.copy(u=.6f))
    check(down.dragging && down.target!!.u==.5f) // Button goes down at the original target.
    check(frame(880,index,target.copy(u=.7f)).target!!.u==.7f)
    check(!frame(920,open,target.copy(u=.7f)).dragging)
    val replay=MouseGestures()
    val heldSample=mapOf("RIGHT" to index)
    val releasedSample=mapOf("RIGHT" to open)
    val lastDragPoint=target.copy(u=.7f)
    val releasePose=target.copy(u=.1f)
    replay.update(0,true,false,releasedSample,target)
    replay.update(20,true,false,heldSample,target)
    check(replay.update(40,true,false,heldSample,lastDragPoint).dragging)
    check(replay.update(60,true,false,heldSample,lastDragPoint).target===lastDragPoint)
    check(replay.update(70,true,false,heldSample,releasePose,releasedSample).target===lastDragPoint)
    val buttonUp=replay.update(80,true,false,releasedSample,releasePose,releasedSample)
    check(!buttonUp.dragging && buttonUp.target===lastDragPoint && buttonUp.click==null)
    frame(1000,middle)
    check(frame(1100,open).click!!.button==3)
    frame(1200,index)
    check(frame(1600,index).dragging)
    check(!frame(1620,index,enabled=false).dragging)
    check(frame(1800,index).click == null) // Held gesture cannot rearm on enable.
    frame(1820,open)
    frame(1840,index)
    val blocked=frame(1900,open,blocked=true)
    check(blocked.click == null && !blocked.dragging && blocked.target==null)
    check(frame(1901,open,enabled=false).target==null)
    frame(2000,open)
    frame(2020,index)
    check(frame(2400,index).dragging)
    val lost=gestures.update(2420,true,false,emptyMap(),target.copy(u=.9f))
    check(!lost.dragging && lost.click==null && lost.target!!.u==.5f)
    // Clicking hand is RIGHT; target can come from the other hand (or gaze).
    val cross=MouseGestures()
    cross.update(0,true,false,mapOf("RIGHT" to open),target.copy(u=.2f))
    cross.update(20,true,false,mapOf("RIGHT" to index),target.copy(u=.2f))
    check(cross.update(100,true,false,mapOf("RIGHT" to open),target.copy(u=.8f)).click!!.target.u==.2f)

    val buffered=PinchFrameBuffer()
    buffered.push(0,mapOf("RIGHT" to open))
    buffered.push(5,mapOf("RIGHT" to index))
    buffered.push(10,mapOf("RIGHT" to open))
    val burst=MouseGestures()
    check(buffered.drain(15).map { burst.update(it.at,true,false,it.samples,target) }.count { it.click!=null }==1)
    check(buffered.drain(16).isEmpty())
    buffered.push(20,mapOf("RIGHT" to index))
    check(buffered.drain(200).single().samples.isEmpty())
    val stalled=PinchFrameBuffer()
    stalled.push(0,mapOf("RIGHT" to index)) // Stale prefix must cancel, not poison the fresh suffix.
    stalled.push(180,mapOf("RIGHT" to open));stalled.push(185,mapOf("RIGHT" to index));stalled.push(190,mapOf("RIGHT" to open))
    val resumed=MouseGestures()
    check(stalled.drain(200).map{resumed.update(it.at,true,false,it.samples,target)}.count{it.click!=null}==1)
    val traced=PinchFrameBuffer()
    traced.offerHand("LEFT",open,10,"sdk")
    traced.offerHand("LEFT",index,11,"poll")
    val traceBatch=traced.drainWithStats(12)
    check(traceBatch.overwritten==0 && traceBatch.stale==0)
    check(traceBatch.frames.last().sources["LEFT"]=="poll" && traceBatch.frames.last().samples["LEFT"]==index)
    val bounded=PinchFrameBuffer()
    repeat(66) { bounded.push(it.toLong(),mapOf("LEFT" to open)) }
    val boundedBatch=bounded.drainWithStats(66)
    check(boundedBatch.overwritten==2 && boundedBatch.frames.size==64)
    val aged=PinchFrameBuffer()
    aged.push(0,mapOf("LEFT" to index));aged.push(200,mapOf("LEFT" to open))
    val agedBatch=aged.drainWithStats(210)
    check(agedBatch.stale==1 && agedBatch.frames.first().samples.isEmpty() && agedBatch.frames.last().samples["LEFT"]==open)
    val gated=MouseGestures()
    gated.update(0,true,true,mapOf("RIGHT" to open),target)
    gated.update(1,true,false,mapOf("RIGHT" to index),target)
    check(gated.update(2,true,false,mapOf("RIGHT" to open),target).click?.button==1)
    // Losing the other hand must not reset an active clicking hand.
    val isolated=MouseGestures()
    isolated.update(0,true,false,mapOf("LEFT" to open,"RIGHT" to open),target)
    isolated.update(10,true,false,mapOf("RIGHT" to index),target)
    check(isolated.update(20,true,false,mapOf("RIGHT" to open),target).click!!.button==1)
    val leftContact=MouseGestures()
    leftContact.update(0,true,false,mapOf("LEFT" to open),target)
    leftContact.update(10,true,false,mapOf("LEFT" to FingerPinch(.015f,.07f)),target)
    check(leftContact.update(20,true,false,mapOf("LEFT" to open),target).click!!.button==1)
    for((side,threshold) in listOf("RIGHT" to .0125f,"LEFT" to .0155f)) {
        val binary=MouseGestures()
        val apart=FingerPinch(threshold+.0001f,.07f)
        val touching=FingerPinch(threshold,.07f)
        binary.update(0,true,false,mapOf(side to apart),target)
        binary.update(10,true,false,mapOf(side to touching),target)
        check(binary.update(20,true,false,mapOf(side to apart),target).click!!.button==1)
        binary.update(30,true,false,mapOf(side to touching),target)
        check(binary.update(40,true,false,mapOf(side to apart),target).clicked!=null)
    }
    val narrowRelease=MouseGestures()
    narrowRelease.update(0,true,false,mapOf("RIGHT" to open),target)
    narrowRelease.update(10,true,false,mapOf("RIGHT" to index),target)
    check(narrowRelease.update(400,true,false,mapOf("RIGHT" to index),target).dragging)
    check(!narrowRelease.update(410,true,false,mapOf("RIGHT" to FingerPinch(.0151f,.07f)),target).dragging)
    // A relaxed index does not have to be held 45 mm away from the thumb.
    for(side in listOf("LEFT","RIGHT")) {
        val relaxedIndex=MouseGestures()
        val apart=FingerPinch(.033f,.025f)
        val touching=FingerPinch(.033f,.01f,position=floatArrayOf(0f,0f,0f))
        relaxedIndex.update(0,true,false,mapOf(side to apart),target)
        relaxedIndex.update(10,true,false,mapOf(side to touching),target)
        check(relaxedIndex.update(100,true,false,mapOf(side to apart),target).click!!.button==3)
        relaxedIndex.update(110,true,false,mapOf(side to touching),target)
        check(relaxedIndex.update(1000,true,false,mapOf(side to apart),target).click!!.button==3)
        relaxedIndex.update(1010,true,false,mapOf(side to touching),target)
        check(relaxedIndex.update(1020,true,false,mapOf(side to touching.copy(position=floatArrayOf(.02f,0f,0f))),target).scroll!!.fingers==2)
        val released=relaxedIndex.update(1030,true,false,mapOf(side to apart),target)
        check(released.scroll!!.fingers==0 && released.click==null)
        relaxedIndex.update(1040,true,false,mapOf(side to touching),target)
        check(relaxedIndex.update(1050,true,false,mapOf(side to apart),target).click!!.button==3)
    }
    for(side in listOf("LEFT","RIGHT")) {
        val repeats=MouseGestures()
        val threshold=PinchThresholds.Default.middleMetres(side)
        val apart=FingerPinch(.033f,threshold+.0001f)
        val touching=apart.copy(middleMetres=threshold)
        repeats.update(0,true,false,mapOf(side to apart),target)
        for(n in 0L..9L) {
            repeats.update(n*20+1,true,false,mapOf(side to touching),target)
            check(repeats.update(n*20+10,true,false,mapOf(side to apart),target).click!!.button==3)
        }
    }
    // Repeated combined pinches need only release ONE participating finger.
    for(side in listOf("LEFT","RIGHT")) for(releaseIndex in listOf(false,true)) {
        val independent=MouseGestures()
        val i=PinchThresholds.Default.indexMetres(side);val m=PinchThresholds.Default.middleMetres(side)
        val both=FingerPinch(i-.0001f,m-.0001f)
        val partial=if(releaseIndex) both.copy(indexMetres=i+.0001f) else both.copy(middleMetres=m+.0001f)
        independent.update(0,true,false,mapOf(side to open),target)
        for(n in 0L..9L) {
            independent.update(n*20+1,true,false,mapOf(side to both),target)
            check(independent.update(n*20+10,true,false,mapOf(side to partial),target).click!!.button==2)
        }
    }
    for(side in listOf("LEFT","RIGHT")) {
        val instant=MouseGestures()
        val up=FingerPinch(.05f,PinchThresholds.Default.middleMetres(side)+.0001f,position=floatArrayOf(0f,0f,0f))
        val down=up.copy(middleMetres=PinchThresholds.Default.middleMetres(side)-.0001f)
        instant.update(0,true,false,mapOf(side to up),target)
        instant.update(1,true,false,mapOf(side to down),target)
        check(instant.update(2,true,false,mapOf(side to up),target).click!!.button==3)
        // Finger separation changes while the palm remains stationary cannot scroll.
        instant.update(3,true,false,mapOf(side to down),target)
        for(t in 4L..20L) check(instant.update(t,true,false,mapOf(side to down.copy(middleMetres=.005f)),target).scroll==null)
        check(instant.update(21,true,false,mapOf(side to up),target).click!!.button==3)
    }
    for(side in listOf("LEFT","RIGHT")) for(button in listOf(1,3)) {
        val events=PinchFrameBuffer()
        val repeated=MouseGestures()
        val touching=if(button==1) FingerPinch(PinchThresholds.Default.indexMetres(side),.07f)
            else FingerPinch(.07f,PinchThresholds.Default.middleMetres(side))
        events.offerHand(side,open,0)
        for(n in 0L..2L) {
            events.offerHand(side,touching,n*10+1)
            events.offerHand(side,open,n*10+2)
        }
        val steps=events.drain(30).map { repeated.update(it.at,true,false,it.samples,target) }
        val clicks=steps.mapNotNull { it.click }
        // Only the first left click is sent as one. The next ones press and release by themselves.
        check(clicks.size==(if(button==1)1 else 3) && clicks.all { it.button==button && it.target.u==target.u })
        if(button==1) check(steps.map { it.dragging }==listOf(false,false,false,true,false,true,false) &&
            steps.mapNotNull { it.clicked }.size==3)
    }
    val quick=MouseGestures()
    quick.update(0,true,false,mapOf("RIGHT" to open),target)
    quick.update(10,true,false,mapOf("RIGHT" to index),target)
    check(quick.update(20,true,false,mapOf("RIGHT" to open),target).click!!.button==1)
    check(quick.update(30,true,false,mapOf("RIGHT" to index),target).dragging)
    check(quick.update(390,true,false,mapOf("RIGHT" to index),target).dragging)
    check(!quick.update(400,true,false,mapOf("RIGHT" to open),null).dragging)
    // A slow second pinch is still part of the double click, and a third one follows the second.
    val slow=MouseGestures()
    fun slowly(t:Long,sample:FingerPinch,point:PointerTarget=target,mayStart:Boolean=true)=
        slow.update(t,true,false,mapOf("RIGHT" to sample),point){mayStart}
    slowly(0,open);slowly(10,index);slowly(100,open)
    check(slowly(500,index,mayStart=false).dragging) // The gaze was checked by the first pinch.
    check(slowly(1100,index).dragging && slowly(1200,open).clicked!=null)
    check(slowly(1600,index).dragging)
    // Once it moves it is a drag, and no click follows it.
    check(slowly(1700,index,target.copy(u=.6f)).target!!.u==.6f)
    check(slowly(1800,open,target.copy(u=.6f)).run{!dragging && clicked==null && this.target!!.u==.6f})
    check(!slowly(1900,index).dragging && slowly(1950,open).click!=null)
    // Too late, or elsewhere, a pinch is a click of its own.
    check(!slowly(2360,index).dragging && slowly(2400,open).click!=null)
    check(!slowly(2500,index,target.copy(u=.52f)).dragging)
    check(slowly(2550,open,target.copy(u=.52f)).click!!.target.u==.52f)
    // A right click has no such pause.
    val right=MouseGestures()
    right.update(0,true,false,mapOf("RIGHT" to open),target)
    right.update(10,true,false,mapOf("RIGHT" to middle),target)
    check(right.update(50,true,false,mapOf("RIGHT" to open),target).run{click!!.button==3 && clicked==null})
    val chord=MouseGestures()
    chord.update(0,true,false,mapOf("RIGHT" to open),target)
    chord.update(20,true,false,mapOf("RIGHT" to index),target)
    chord.update(60,true,false,mapOf("RIGHT" to FingerPinch(.009f,.011f)),target)
    check(chord.update(120,true,false,mapOf("RIGHT" to open),target).click!!.button==2)
    chord.update(200,true,false,mapOf("RIGHT" to FingerPinch(.009f,.011f)),target)
    check(!chord.update(600,true,false,mapOf("RIGHT" to FingerPinch(.009f,.011f)),target).dragging)
    check(chord.update(650,true,false,mapOf("RIGHT" to open),target).click!!.button==2)
    val scroll=MouseGestures()
    fun sf(t:Long,pinch:FingerPinch,blocked:Boolean=false)=scroll.update(t,true,blocked,mapOf("LEFT" to pinch),target.copy(u=.8f))
    sf(0,open)
    sf(20,middle.copy(position=floatArrayOf(0f,0f,0f)))
    check(sf(30,middle.copy(position=floatArrayOf(.003f,0f,0f))).scroll==null)
    val moved=sf(40,middle.copy(position=floatArrayOf(.025f,.015f,0f)))
    check(moved.scroll!!.fingers==2 && moved.target!!.u==.8f) // Starts after 20 ms, with no hold delay.
    // The time filter and deadband hold the first sample short of the raw 0.6, 0.4 mapping.
    check(moved.scroll.x in .528f.. .536f && moved.scroll.y in .468f.. .476f)
    val settled=sf(60,middle.copy(position=floatArrayOf(.025f,.015f,.05f)))
    check(settled.scroll!!.x>moved.scroll.x && settled.scroll.x<.6f && settled.scroll.y<moved.scroll.y && settled.scroll.y>.4f)
    val end=sf(80,open)
    check(end.scroll!!.fingers==0 && end.click==null && !end.dragging)
    sf(100,middle.copy(position=floatArrayOf(0f,0f,0f)))
    check(sf(180,open).click!!.button==3) // Still short pinch remains right-click.
    sf(200,middle.copy(position=floatArrayOf(0f,0f,0f)))
    check(sf(600,middle.copy(position=floatArrayOf(0f,0f,0f))).scroll==null)
    check(sf(620,open).click!!.button==3) // Duration alone never discards a stationary right-click.
    sf(700,middle.copy(position=floatArrayOf(0f,0f,0f)))
    sf(720,middle.copy(position=floatArrayOf(.02f,0f,0f)))
    val cancelled=sf(740,middle.copy(position=floatArrayOf(.02f,0f,0f)),true)
    check(cancelled.scroll!!.fingers==0 && cancelled.click==null)
    check(sf(800,middle.copy(position=floatArrayOf(.02f,0f,0f))).scroll==null)
    sf(820,open)
    sf(840,middle.copy(position=floatArrayOf(0f,0f,0f)))
    sf(860,middle.copy(position=floatArrayOf(.02f,0f,0f)))
    check(sf(880,middle.copy(position=floatArrayOf(.3f,0f,0f))).scroll!!.fingers==0)
    check(sf(900,open).click==null)
    // A pinch that aims away from the gaze stays without effect until it opens. A held one goes on.
    val gazed=MouseGestures()
    var allowed=false
    var asked=0
    fun gazeStep(t:Long,sample:FingerPinch)=
        gazed.update(t,true,false,mapOf("RIGHT" to sample),target){asked++;allowed}
    gazeStep(0,open)
    for(t in 1L..30L)check(!gazeStep(t*20,index).dragging && !gazed.engaged)
    allowed=true
    check(!gazeStep(620,index).dragging && asked==1)
    check(gazeStep(640,open).click==null)
    gazeStep(660,index)
    allowed=false
    check(gazeStep(1100,index).dragging && gazeStep(1120,index).dragging && asked==2)
    check(!gazeStep(1140,open).dragging)
    for(sample in listOf(FingerPinch(.016f,.07f),FingerPinch(.07f,.0195f))) {
        val contact=MouseGestures()
        contact.update(0,true,false,mapOf("LEFT" to open),target)
        for(t in 1L..30L) {
            val output=contact.update(t*20,true,false,mapOf("LEFT" to sample.copy(position=floatArrayOf(t*.002f,0f,0f))),target)
            check(output.click==null && !output.dragging && output.scroll==null)
        }
        check(contact.update(650,true,false,mapOf("LEFT" to open),target).click==null)
    }
    val filter=GazeStabilizer()
    filter.update(target,0)
    var maximum=0f
    for(i in 1..100) {
        val raw=target.copy(u=.5f+if(i%2==0) .006f else -.006f)
        val shown=filter.update(raw,i*20L)!!
        maximum=maxOf(maximum,kotlin.math.abs(shown.u-.5f))
    }
    check(maximum<.002f) // Stationary jitter is reduced, not merely delayed.
    val before=filter.update(target,2020)!!
    val jump=filter.update(target.copy(u=.9f),2040)!!
    check(jump.u==before.u) // Reject one isolated large outlier.
    val shifted=filter.update(target.copy(u=.9f),2060)!!
    check(shifted.u>.8f) // A deliberate sustained gaze shift remains responsive.
    check(filter.update(null,2200)==null)
    check(filter.update(target.copy(monitor=1,u=.1f),2220)!!.u==.1f)
    println("Passed: gaze jitter reduction/outlier rejection/fast shifts/reset, click/double pinch/right-click/drag, cross-hand target, disabled/preview/tracking-loss cancellation")
}
"""
)
run_check("MouseGesturesCheck", code)
