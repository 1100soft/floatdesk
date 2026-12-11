package dev.floatdesk.client

import dev.floatdesk.client.net.DesktopOutput
import dev.floatdesk.client.net.DesktopWindow
import dev.floatdesk.client.net.WorkspaceInfo

internal fun panelOutput(source:DesktopWindow,info:WorkspaceInfo?) =
    info?.screens?.firstOrNull{source.x+source.width/2 in it.x until it.x+it.width &&
        source.y+source.height/2 in it.y until it.y+it.height}

internal fun panelPlacementKey(source:DesktopWindow,output:DesktopOutput?):String {
    val edge=if(source.height>source.width){
        if(output!=null && source.x<output.x+output.width/2)"left" else "right"
    }else if(output!=null && source.y<output.y+output.height/2)"top" else "bottom"
    return "panel:${output?.name ?: "desktop"}:$edge"
}
