package dev.floatdesk.client

import androidx.xr.scenecore.InputEvent
import androidx.xr.scenecore.PixelDensity
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import dev.floatdesk.client.workspace.MonitorPlacement

/** The geometry adapter supplies the same local contact and placed frame for every grabbable surface. */
internal data class TwoHandTargetFrame(val key:String,val placement:MonitorPlacement,val mesh:MonitorMesh?)
internal data class TwoHandContact(val targetKey:String,val side:String,val local:FloatArray)
internal data class TwoHandUpdate(
    val wasBusy:Boolean,
    val busy:Boolean,
    val wasEngaged:Boolean,
    val engaged:Boolean,
    val placement:MonitorPlacement?,
)

/** The panel renderer and desktop store consume the same canonical pose and physical extent. */
internal fun committedTwoHandPlacement(placement:MonitorPlacement)=placement.copy(freePose=true)

internal fun applyTwoHandPlacement(source:MagnifiedWindow,placement:MonitorPlacement):MagnifiedWindow {
    val committed=committedTwoHandPlacement(placement)
    return source.copy(pose=committed.pose,width=committed.physicalWidthM,height=committed.physicalHeightM,freePose=committed.freePose,mesh=null)
}

/** Shared acquisition, tracking and rigid placement controller; renderers only adapt the returned pose. */
internal class TwoHandManipulation {
    private val state=TwoHandState()
    private var targetKey:String?=null

    val engaged get()=state.engaged
    val busy get()=state.busy
    val blocksNative get()=state.blocksNative
    val guide get()=state.guide
    val frozenMesh get()=state.frozenMesh

    fun traceAcquisition(monitor:Int,now:Long,state:String,details:String)=this.state.traceAcquisition(monitor,now,state,details)

    fun cancel(reason:String="external") {
        state.cancel(reason)
        targetKey=null
    }

    /** Both targets pass a pair of local contacts through this one eligibility and acquisition path. */
    fun acquire(frame:TwoHandTargetFrame,contacts:Collection<TwoHandContact>,tracking:GrabTracking):TwoHandUpdate? {
        val sides=contacts.filter{it.targetKey==frame.key && it.side in setOf("LEFT","RIGHT")}.associateBy{it.side}
        val left=sides["LEFT"] ?: return null
        val right=sides["RIGHT"] ?: return null
        if(listOf("LEFT","RIGHT").any{it !in tracking.pinched || it !in tracking.points})return null
        if(targetKey!=null && targetKey!=frame.key && state.busy){
            state.cancel("target-changed")
            targetKey=null
            return null
        }
        val wasBusy=state.busy
        val wasEngaged=state.engaged
        targetKey=frame.key
        state.acquire("LEFT",left.local,frame.placement,tracking,frame.mesh)
        state.acquire("RIGHT",right.local,frame.placement,tracking,frame.mesh)
        clearOwnerIfIdle()
        return TwoHandUpdate(wasBusy,state.busy,wasEngaged,state.engaged,null)
    }

    fun onEvent(frame:TwoHandTargetFrame,event:SpatialInputEvent,density:PixelDensity,tracking:GrabTracking,
                planarInput:Boolean=false,selectedHit:FloatArray?=null):TwoHandUpdate {
        if(targetKey!=null && targetKey!=frame.key && state.busy){
            state.cancel("target-changed")
            targetKey=null
            return TwoHandUpdate(true,false,false,false,null)
        }
        val wasBusy=state.busy
        val wasEngaged=state.engaged
        val placement=state.onEvent(event,frame.placement,density,tracking,frame.mesh,planarInput,selectedHit)
        if(state.busy)targetKey=frame.key else targetKey=null
        return TwoHandUpdate(wasBusy,state.busy,wasEngaged,state.engaged,placement)
    }

    fun advance(frame:TwoHandTargetFrame,tracking:GrabTracking,smoothingMs:Float=0f):TwoHandUpdate {
        if(targetKey!=null && targetKey!=frame.key && state.busy){
            state.cancel("target-changed")
            targetKey=null
            return TwoHandUpdate(true,false,false,false,null)
        }
        val wasBusy=state.busy
        val wasEngaged=state.engaged
        if(state.busy && targetKey==null)targetKey=frame.key
        val advanced=state.advance(tracking,frame.placement,smoothingMs)
        clearOwnerIfIdle()
        val released=wasEngaged && !state.engaged
        return TwoHandUpdate(wasBusy,state.busy,wasEngaged,state.engaged,
            advanced ?: state.lastPlacement().takeIf{released})
    }

    fun displayGuide(frame:TwoHandTargetFrame):GrabGuide?=state.displayGuide(frame.placement,frame.mesh)

    private fun clearOwnerIfIdle(){if(!state.busy)targetKey=null}
}
