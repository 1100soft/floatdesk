package dev.floatdesk.client

import dev.floatdesk.client.workspace.WorkspaceFile
import dev.floatdesk.client.workspace.WorkspaceStore
import dev.floatdesk.client.workspace.monitorPlaced

internal fun advanceDesktopGrabs(enabled:Boolean,grabs:Map<Int,TwoHandState>,tracking:GrabTracking,
                                 store:WorkspaceStore,workspace:()->WorkspaceFile,onWorkspace:(WorkspaceFile)->Unit,
                                 onManipulate:(Boolean)->Unit) {
    if(!enabled)return
    for((index,grab) in grabs){
        val wasBusy=grab.busy
        val file=workspace()
        val placement=file.monitorAt(index) ?: continue
        grab.advance(tracking,placement)?.let{
            onWorkspace(file.monitorPlaced(index,it.copy(freePose=true),store,false))
        }
        if(wasBusy && !grab.busy){
            onManipulate(false)
            store.save(workspace())
        }
    }
}

/** Preview and acquisition use current validated native UV contacts. */
internal fun acquireDesktopGrab(enabled:Boolean,workspace:WorkspaceFile,grabs:Map<Int,TwoHandState>,
                                tracking:GrabTracking,meshes:Map<Int,MonitorMesh?>,
                                hoverHands:Map<String,PointerTarget>,magnifierHands:MagnifierContacts,
                                onManipulate:(Boolean)->Unit) {
    if(!enabled || listOf("LEFT","RIGHT").any{it in magnifierHands || it !in tracking.pinched})return
    val left=hoverHands["LEFT"] ?: return
    val right=hoverHands["RIGHT"] ?: return
    if(left.monitor!=right.monitor)return
    val placement=workspace.monitorAt(left.monitor) ?: return
    val grab=grabs[left.monitor] ?: return
    if(grab.engaged)return
    val wasBusy=grab.busy
    val mesh=meshes[left.monitor]
    for((side,hit) in listOf("LEFT" to left,"RIGHT" to right))
        grab.acquire(side,pointerSurfacePoint(hit,placement.physicalWidthM,placement.physicalHeightM,mesh),placement,tracking,mesh)
    if(wasBusy!=grab.busy)onManipulate(grab.busy)
}

internal fun desktopGrabPreviews(enabled:Boolean,workspace:WorkspaceFile,hoverHands:Map<String,PointerTarget>,
                                 magnifierHands:MagnifierContacts,desktops:Map<Int,SubmittedDesktop>,
                                 tracking:GrabTracking):Map<Int,GrabGuide> {
    if(!enabled || hoverHands.keys.any{it in magnifierHands})return emptyMap()
    return hoverHands.values.groupBy{it.monitor}.mapNotNull{(index,points)->
        val left=hoverHands["LEFT"]?.takeIf{it.monitor==index}
        val right=hoverHands["RIGHT"]?.takeIf{it.monitor==index}
        val desktop=desktops[index]
        val placement=workspace.monitorAt(index)
        if(points.size!=2 || left==null || right==null || placement==null || desktop==null)null else
            previewGrabGuide(placement,desktop,left,right,tracking)?.let{index to it}
    }.toMap()
}
