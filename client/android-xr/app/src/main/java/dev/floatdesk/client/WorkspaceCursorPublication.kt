package dev.floatdesk.client

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.floatdesk.client.net.DeskConnection
import dev.floatdesk.client.workspace.Pose
import dev.floatdesk.client.workspace.ViewLayers
import dev.floatdesk.client.workspace.WorkspaceFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun PublishWorkspaceCursorTopology(
    connection: DeskConnection,
    submittedSurfaces: SubmittedSurfaces,
    workspace: () -> WorkspaceFile,
    sceneActive: () -> Boolean,
    displaysOpen: () -> Boolean,
    originPending: () -> Boolean,
    viewer: () -> Pose?,
    unitsPerMeter: () -> Float,
    includePane: (String, WorkspaceFile) -> Boolean,
) {
    LaunchedEffect(connection,sceneActive(),workspace().cursorRemap,workspace().layoutModeActive,displaysOpen()){
        if(!RenderPolicy.CursorTopology){connection.publishCursorMap(CursorTopology());return@LaunchedEffect}
        while(isActive){
            val head=viewer()
            val file=workspace()
            val desktop=submittedSurfaces.desktop(0)
            val mapping=connection.presentedDesktopMapping(0)
            val regions=mapping?.sourceRegions().orEmpty()
            val sourceBounds=mapping?.sourceBounds
            val patches=mutableListOf<CursorPatch>()
            var mapViewer=file.cursorMapReference ?: (file.layoutOrigin ?: desktop?.pose)?.let{
                Pose(transformPoint(it,floatArrayOf(0f,0f,ViewLayers.DesktopDistanceM*unitsPerMeter())),it.rotation)
            }
            val topologyEnabled=sceneActive() && !originPending() &&
                (file.cursorRemap || file.layoutModeActive) && !displaysOpen()
            // Keep the existing host lease during a brief output handoff.
            // Publishing an empty map here would drop physical cursor ownership.
            if(topologyEnabled && file.cursorRemap && (desktop==null || regions.isEmpty())){
                delay(200)
                continue
            }
            if(topologyEnabled && head!=null && desktop!=null && sourceBounds!=null && regions.isNotEmpty()){
                fun desktopPatch(view:Pose):CursorPatch? =
                    cursorPatches("desktop",desktop.pose,desktop.width,desktop.height,desktop.mesh,sourceBounds,
                        view,divisions=1,projectBounds=true).firstOrNull()?.takeIf{it.valid()}
                val base=desktopPatch(mapViewer ?: head) ?: run{
                    mapViewer=head
                    desktopPatch(head)
                }
                val cursorView=mapViewer ?: head
                if(base!=null)patches+=base.copy(depth=ViewLayers.DesktopDistanceM).desktopScreens(regions.map{it.first})
                val containedProjection=if(base!=null && desktop.mesh!=null)
                    containedCursorProjection(desktop.pose,desktop.mesh,cursorView,base.viewBounds,mapping::extendedDesktopPoint)
                    else null
                for(submission in submittedSurfaces.visiblePanes()){
                    val key=submission.key
                    val pane=submission.geometry
                    if(!includePane(key,file))continue
                    val source=if(key=="reference")mapping?.sourceBounds else submission.source
                    if(source==null)continue
                    patches+=cursorPatches(key,pane.pose,pane.width,pane.height,pane.mesh,source,cursorView,
                        region=magnifierContentRect(pane),front=true,projectBounds=true,
                        containedProjection=containedProjection).map{it.copy(depth=pane.layerDistanceM)}
                }
            }
            val topology=CursorTopology(patches).logicalPixels()
            connection.layoutMapDebug=if(file.layoutModeActive)topology.debugSegments() else floatArrayOf()
            connection.publishCursorMap(if(file.cursorRemap)topology else CursorTopology())
            delay(200)
        }
    }
}
