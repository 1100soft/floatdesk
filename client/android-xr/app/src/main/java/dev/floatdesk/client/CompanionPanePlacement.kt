package dev.floatdesk.client

import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.farFrom
import dev.floatdesk.client.workspace.Pose

internal data class CompanionPanePlacement(val pane:MagnifiedWindow,val far:Boolean)

internal fun companionPanePlacement(
    ownerKey:String,
    owner:SubmittedPane?,
    parent:SubmittedPane?,
    popup:DesktopWindow,
    siblingIndex:Int,
    viewer:Pose,
    viewHalfAngles:FloatArray,
    desktopRadius:Float?,
):CompanionPanePlacement? {
    val submitted=parent ?: return null
    val bounds=submitted.source ?: return null
    val parentPane=submitted.geometry
    val parentId=popup.transientFor ?: parentPane.id
    val source=DesktopWindow(parentId,bounds.left.toInt(),bounds.top.toInt(),
        (bounds.right-bounds.left).toInt(),(bounds.bottom-bounds.top).toInt())
    val far=!ownerKey.startsWith("system:") && (popup.detached || popup.farFrom(source))
    val sticky=stickyMagnifier(parentPane,source,popup,viewer,siblingIndex,
        viewHalfAngles=viewHalfAngles.takeIf{far},center=owner?.geometry?.takeIf{far})
    return CompanionPanePlacement(foregroundMagnifierPopup(parentPane,sticky,viewer,desktopRadius),far)
}
